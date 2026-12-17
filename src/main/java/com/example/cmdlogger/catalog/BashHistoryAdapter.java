package com.example.cmdlogger.catalog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Adapts plain command lines to catalog entries and enriches them from local
 * man pages and command help output.
 */
public class BashHistoryAdapter {
    private static final long LOOKUP_TIMEOUT_SECONDS = 3;
    private static final long MAX_OUTPUT_BYTES = 1_000_000;
    private static final Set<String> COMMAND_GROUPS = Set.of(
            "git", "npm", "npx", "yarn", "pnpm", "docker", "kubectl",
            "mvn", "gradle", "cargo", "go", "pip", "pip3",
            "systemctl", "service", "apt", "apt-get");

    private final Map<String, String> lookupCache = new ConcurrentHashMap<>();

    public record ImportResult(List<CommandEntry> entries, int ignoredLines) {
    }

    public ImportResult readHistory(Path historyPath) {
        List<CommandEntry> entries = new ArrayList<>();
        int ignored = 0;
        if (!Files.exists(historyPath)) {
            return new ImportResult(entries, 0);
        }

        try {
            for (String line : Files.readAllLines(historyPath, StandardCharsets.UTF_8)) {
                if (line.isBlank() || line.trim().startsWith("#")) {
                    ignored++;
                    continue;
                }
                try {
                    entries.add(buildEntryFromCommand(line));
                } catch (IllegalArgumentException exception) {
                    ignored++;
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not read bash history file: " + historyPath, e);
        }
        return new ImportResult(entries, ignored);
    }

    /**
     * Builds the same enriched entry for history imports and execution-log rows.
     */
    public CommandEntry buildEntryFromCommand(String commandText) {
        String command = CommandFactory.normalizeCommand(commandText);
        String baseCommand = findBaseCommand(command);
        if (baseCommand.isBlank()) {
            throw new IllegalArgumentException("Command text cannot be blank.");
        }

        String subcommand = findSubcommand(command, baseCommand);
        String manText = getManPageText(baseCommand);
        String subcommandText = subcommand.isBlank()
                ? "" : getSubcommandHelpText(baseCommand, subcommand);
        String helpText = getCommandHelpText(baseCommand);

        String summary = extractManSummary(subcommandText);
        if (summary.isBlank()) {
            summary = extractManSummary(manText);
        }
        if (summary.isBlank()) {
            summary = extractHelpSummary(subcommandText, subcommand);
        }
        if (summary.isBlank()) {
            summary = extractHelpSummary(helpText, subcommand);
        }
        if (summary.isBlank()) {
            summary = "No local man/help details are available for " + baseCommand + ".";
        }

        String allDocumentation = subcommandText + "\n" + manText + "\n" + helpText;
        String flagDetails = findFlagExplanations(
                baseCommand, findFlags(command), allDocumentation);
        return CommandFactory.createImported(command, summary, flagDetails);
    }

    public static String findBaseCommand(String commandText) {
        if (commandText == null || commandText.isBlank()) {
            return "";
        }
        String[] parts = commandText.trim().split("\\s+");
        int commandIndex = 0;
        while (commandIndex < parts.length
                && (parts[commandIndex].equals("sudo") || parts[commandIndex].equals("env")
                || parts[commandIndex].equals("command"))) {
            commandIndex++;
        }
        if (commandIndex >= parts.length) {
            return parts[0];
        }
        String command = parts[commandIndex];
        int slashIndex = command.lastIndexOf('/');
        if (slashIndex >= 0) {
            command = command.substring(slashIndex + 1);
        }
        return command;
    }

    private String findSubcommand(String commandText, String baseCommand) {
        if (!COMMAND_GROUPS.contains(baseCommand.toLowerCase(Locale.ROOT))) {
            return "";
        }
        String[] parts = commandText.split("\\s+");
        int index = 0;
        while (index < parts.length && !parts[index].equals(baseCommand)
                && !parts[index].endsWith("/" + baseCommand)) {
            index++;
        }
        index++;

        while (index < parts.length) {
            String part = parts[index];
            if (part.equals("--")) {
                index++;
                continue;
            }
            if (part.startsWith("-")) {
                if (baseCommand.equalsIgnoreCase("git") && needsNextArgument(part)
                        && index + 1 < parts.length) {
                    index++;
                }
                index++;
                continue;
            }
            if (part.contains("/") || part.startsWith(".")) {
                return "";
            }
            return part;
        }
        return "";
    }

    private boolean needsNextArgument(String option) {
        return option.equals("-C") || option.equals("-c")
                || option.equals("--git-dir") || option.equals("--work-tree")
                || option.equals("--namespace") || option.equals("--exec-path")
                || option.equals("--config-env");
    }

    private String getManPageText(String command) {
        List<String> arguments = List.of("man", "-P", "cat", command);
        return getCachedOutput(arguments);
    }

    private String getGitHelpText(String subcommand) {
        List<String> gitHelp = List.of("git", "-c", "help.format=man", "help", subcommand);
        String text = getCachedOutput(gitHelp);
        if (text.isBlank()) {
            text = getCachedOutput(List.of("man", "-P", "cat", "git-" + subcommand));
        }
        if (text.isBlank()) {
            text = getCachedOutput(List.of("git", "--no-pager", "help", subcommand));
        }
        return text;
    }

    private String getSubcommandHelpText(String command, String subcommand) {
        if (command.equalsIgnoreCase("git")) {
            return getGitHelpText(subcommand);
        }
        return getCachedOutput(List.of(command, subcommand, "--help"));
    }

    private String getCommandHelpText(String command) {
        return getCachedOutput(List.of(command, "--help"));
    }

    private String getCachedOutput(List<String> arguments) {
        String cacheKey = String.join("\u0000", arguments);
        return lookupCache.computeIfAbsent(cacheKey, ignored -> runLookup(arguments));
    }

    private String runLookup(List<String> arguments) {
        Path outputFile = null;
        try {
            outputFile = Files.createTempFile("cmdlogger-help-", ".txt");
            ProcessBuilder builder = new ProcessBuilder(arguments);
            builder.redirectErrorStream(true);
            builder.redirectOutput(outputFile.toFile());
            builder.environment().put("MANPAGER", "cat");
            builder.environment().put("PAGER", "cat");
            builder.environment().put("GIT_PAGER", "cat");
            builder.environment().put("GIT_TERMINAL_PROMPT", "0");
            Process process = builder.start();

            if (!process.waitFor(LOOKUP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.descendants().forEach(child -> child.destroyForcibly());
                process.destroyForcibly();
                process.waitFor(1, TimeUnit.SECONDS);
                return "";
            }
            if (Files.size(outputFile) > MAX_OUTPUT_BYTES) {
                return "";
            }
            return cleanTerminalText(Files.readString(outputFile, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        } finally {
            if (outputFile != null) {
                try {
                    Files.deleteIfExists(outputFile);
                } catch (IOException ignored) {
                    // The temporary output is no longer needed after a lookup.
                }
            }
        }
    }

    private String extractManSummary(String text) {
        if (text.isBlank()) {
            return "";
        }
        String[] lines = text.split("\\R");
        String description = extractDescriptionParagraph(lines);
        if (!description.isBlank()) {
            return description;
        }
        return extractNameDescription(lines);
    }

    private String extractDescriptionParagraph(String[] lines) {
        boolean inDescription = false;
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index];
            String trimmed = line.trim();
            String heading = trimmed.toUpperCase(Locale.ROOT);
            if (heading.equals("NAME")) {
                inDescription = false;
                continue;
            }
            if (heading.equals("DESCRIPTION")) {
                inDescription = true;
                continue;
            }
            if (inDescription && isSectionHeading(trimmed)) {
                return "";
            }

            if (inDescription && isDescriptiveLine(trimmed)) {
                return collectParagraph(lines, index, trimmed);
            }
        }
        return "";
    }

    private String extractNameDescription(String[] lines) {
        boolean inName = false;
        for (int index = 0; index < lines.length; index++) {
            String trimmed = lines[index].trim();
            if (trimmed.equalsIgnoreCase("NAME")) {
                inName = true;
                continue;
            }
            if (inName && isSectionHeading(trimmed)) {
                break;
            }
            if (!inName || trimmed.isBlank() || looksLikeFailureText(trimmed)) {
                continue;
            }
            int separator = trimmed.indexOf(" - ");
            if (separator >= 0 && separator + 3 < trimmed.length()) {
                String nameDescription = trimmed.substring(separator + 3);
                return collectParagraph(lines, index, nameDescription);
            }
        }
        return "";
    }

    private String collectParagraph(String[] lines, int startIndex, String firstLine) {
        StringBuilder paragraph = new StringBuilder(firstLine.trim());
        for (int index = startIndex + 1; index < lines.length; index++) {
            String trimmed = lines[index].trim();
            if (trimmed.isBlank() || isSectionHeading(trimmed)
                    || isOptionStart(trimmed) || looksLikeFailureText(trimmed)) {
                break;
            }
            paragraph.append(' ').append(trimmed);
        }
        return normalizeWhitespace(paragraph.toString());
    }

    private boolean isOptionStart(String line) {
        if (line.length() < 2 || line.charAt(0) != '-') {
            return false;
        }
        if (line.charAt(1) == '-') {
            return line.length() > 2 && Character.isLetterOrDigit(line.charAt(2));
        }
        return Character.isLetter(line.charAt(1));
    }

    private String normalizeWhitespace(String text) {
        StringBuilder normalized = new StringBuilder();
        boolean previousWasSpace = true;
        for (int i = 0; i < text.length(); i++) {
            char character = text.charAt(i);
            if (Character.isWhitespace(character)) {
                if (!previousWasSpace) {
                    normalized.append(' ');
                }
                previousWasSpace = true;
            } else {
                normalized.append(character);
                previousWasSpace = false;
            }
        }
        return normalized.toString().trim();
    }

    private String extractHelpSummary(String text, String subcommand) {
        if (text.isBlank()) {
            return "";
        }
        String[] lines = text.split("\\R");
        int firstDescriptionIndex = -1;
        for (int index = 0; index < lines.length; index++) {
            String trimmed = lines[index].trim();
            if (!isDescriptiveLine(trimmed)) {
                continue;
            }
            if (!subcommand.isBlank() && containsSubcommandDescription(trimmed, subcommand)) {
                return collectParagraph(lines, index, trimmed);
            }
            if (firstDescriptionIndex < 0) {
                firstDescriptionIndex = index;
            }
        }
        if (firstDescriptionIndex < 0) {
            return "";
        }
        return collectParagraph(lines, firstDescriptionIndex, lines[firstDescriptionIndex].trim());
    }

    private boolean containsSubcommandDescription(String line, String subcommand) {
        int subcommandPosition = line.indexOf(subcommand);
        if (subcommandPosition < 0) {
            return false;
        }
        int descriptionStart = subcommandPosition + subcommand.length();
        return descriptionStart < line.length()
                && !line.substring(descriptionStart).isBlank();
    }

    private boolean isDescriptiveLine(String line) {
        if (line.isBlank() || line.startsWith("-") || line.startsWith("Usage:")
                || line.startsWith("usage:") || line.startsWith("Options:")
                || line.startsWith("Commands:") || line.startsWith("Available")) {
            return false;
        }
        String lower = line.toLowerCase(Locale.ROOT);
        if (lower.contains("<command>") || lower.startsWith("try ")
                || lower.startsWith("see ") || lower.startsWith("for more information")) {
            return false;
        }
        return !isSectionHeading(line) && !looksLikeFailureText(line);
    }

    private boolean looksLikeFailureText(String line) {
        String lower = line.toLowerCase(Locale.ROOT);
        return lower.startsWith("error:") || lower.startsWith("fatal:")
                || lower.startsWith("warning:") || lower.startsWith("no manual entry")
                || lower.contains("is not a git command")
                || lower.contains("not found") || lower.contains("unknown command")
                || lower.contains("could not");
    }

    private boolean containsOption(String line, String option) {
        int searchFrom = 0;
        while (searchFrom < line.length()) {
            int start = line.indexOf(option, searchFrom);
            if (start < 0) {
                return false;
            }
            int end = start + option.length();
            boolean startsOption = start == 0 || isOptionBoundary(line.charAt(start - 1));
            boolean endsOption = end == line.length() || isOptionBoundary(line.charAt(end));
            if (startsOption && endsOption) {
                return true;
            }
            searchFrom = start + 1;
        }
        return false;
    }

    private boolean isOptionBoundary(char character) {
        return Character.isWhitespace(character) || character == ','
                || character == '[' || character == ']' || character == '('
                || character == ')' || character == '=';
    }

    private boolean isSectionHeading(String line) {
        if (line.length() < 3 || line.length() > 40) {
            return false;
        }
        boolean hasLetter = false;
        for (int i = 0; i < line.length(); i++) {
            char character = line.charAt(i);
            if (Character.isLetter(character)) {
                hasLetter = true;
                if (Character.isLowerCase(character)) {
                    return false;
                }
            } else if (character != ' ' && character != '-') {
                return false;
            }
        }
        return hasLetter;
    }

    private String findFlagExplanations(String command, List<String> flags, String documentation) {
        if (flags.isEmpty()) {
            return "No option flags were present in this command.";
        }
        List<String> explanations = new ArrayList<>();
        String[] lines = documentation.split("\\R");
        for (String flag : flags) {
            String explanation = findFlagExplanation(command, flag, lines);
            if (explanation.isBlank()) {
                explanation = "Local man/help details are unavailable for this option.";
            }
            explanations.add(flag + ": " + explanation);
        }
        return String.join("\n", explanations);
    }

    private String findFlagExplanation(String command, String flag, String[] lines) {
        for (int pass = 0; pass < 2; pass++) {
            for (int index = 0; index < lines.length; index++) {
                String trimmed = lines[index].trim();
                boolean optionLine = isOptionStart(trimmed);
                if ((pass == 0 && !optionLine) || (pass == 1 && optionLine)
                        || !containsOption(lines[index], flag) || trimmed.isBlank()
                        || trimmed.startsWith(command + " ") || isSectionHeading(trimmed)
                        || looksLikeFailureText(trimmed)
                        || trimmed.toLowerCase(Locale.ROOT).startsWith("usage")) {
                    continue;
                }
                return collectParagraph(lines, index, trimmed);
            }
        }
        return "";
    }

    private List<String> findFlags(String commandText) {
        Set<String> flags = new LinkedHashSet<>();
        for (String part : commandText.split("\\s+")) {
            if (part.startsWith("--") && part.length() > 2) {
                int equalsIndex = part.indexOf('=');
                flags.add(equalsIndex > 0 ? part.substring(0, equalsIndex) : part);
            } else if (part.startsWith("-") && !part.equals("-") && part.length() > 1) {
                for (int i = 1; i < part.length(); i++) {
                    char flag = part.charAt(i);
                    if (Character.isLetter(flag)) {
                        flags.add("-" + flag);
                    }
                }
            }
        }
        return new ArrayList<>(flags);
    }

    private String cleanTerminalText(String text) {
        StringBuilder cleaned = new StringBuilder();
        boolean escapeSequence = false;
        for (int i = 0; i < text.length(); i++) {
            char character = text.charAt(i);
            if (character == '\u001b') {
                escapeSequence = true;
            } else if (escapeSequence) {
                if (Character.isLetter(character)) {
                    escapeSequence = false;
                }
            } else if (character == '\b') {
                if (!cleaned.isEmpty()) {
                    cleaned.deleteCharAt(cleaned.length() - 1);
                }
            } else {
                cleaned.append(character);
            }
        }
        return cleaned.toString();
    }
}
