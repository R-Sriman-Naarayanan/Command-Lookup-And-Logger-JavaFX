package com.example.cmdlogger.catalog;

import java.util.Locale;

/**
 * Creates catalog entries in one place so type defaults and command keys are
 * consistent for forms, imports, and database loading.
 */
public final class CommandFactory {
    private CommandFactory() {
    }

    public static CommandEntry create(String type, String title, String commandText,
                                      String subcategory, String description,
                                      String flagDetails, String notes) {
        return create(type, title, commandText, subcategory, description, flagDetails,
                notes, 0, 0, 0, 0, 0, null, null);
    }

    static CommandEntry restore(long id, String type, String title, String commandText,
                                String normalizedKey, String subcategory, String baseCommand,
                                String description, String flagDetails, String notes,
                                int historyCount, int appUsageCount, long lastAccessedSeq,
                                long additionSequence) {
        return create(type, title, commandText, subcategory, description, flagDetails,
                notes, id, historyCount, appUsageCount, lastAccessedSeq, additionSequence,
                normalizedKey, baseCommand);
    }

    static CommandEntry createImported(String commandText, String description, String flagDetails) {
        String normalized = normalizeCommand(commandText);
        String base = BashHistoryAdapter.findBaseCommand(normalized);
        String type = isGitCommand(normalized) ? "GIT" : "BASH";
        String title = base.isBlank() ? "Command" : base;
        String category = type.equals("GIT") ? inferGitWorkflow(normalized) : "Shell";
        return create(type, title, normalized, category, description, flagDetails, "",
                0, 1, 0, 0, 0, null, base);
    }

    private static CommandEntry create(String type, String title, String commandText,
                                       String subcategory, String description,
                                       String flagDetails, String notes, long id,
                                       int historyCount, int appUsageCount,
                                       long lastAccessedSeq, long additionSequence,
                                       String normalizedKey, String baseCommand) {
        String normalizedCommand = normalizeCommand(commandText);
        if (normalizedCommand.isEmpty()) {
            throw new IllegalArgumentException("Command text cannot be blank.");
        }

        String resolvedType = resolveType(type, normalizedCommand);
        String resolvedTitle = emptyDefault(title, BashHistoryAdapter.findBaseCommand(normalizedCommand));
        String resolvedCategory = emptyDefault(subcategory,
                resolvedType.equals("GIT") ? inferGitWorkflow(normalizedCommand) : "Shell");
        String key = normalizedKey == null ? makeNormalizedKey(normalizedCommand) : normalizedKey;
        String descriptionValue = description == null ? "" : description.trim();
        String flagValue = flagDetails == null ? "" : flagDetails.trim();
        String notesValue = notes == null ? "" : notes.trim();

        if (resolvedType.equals("GIT")) {
            return new GitEntry(id, resolvedTitle, normalizedCommand, key, descriptionValue,
                    flagValue, notesValue, historyCount, appUsageCount, lastAccessedSeq,
                    additionSequence, resolvedCategory);
        }
        String resolvedBase = emptyDefault(baseCommand, BashHistoryAdapter.findBaseCommand(normalizedCommand));
        return new BashEntry(id, resolvedTitle, normalizedCommand, key, descriptionValue,
                flagValue, notesValue, historyCount, appUsageCount, lastAccessedSeq,
                additionSequence, resolvedCategory, resolvedBase);
    }

    public static String normalizeCommand(String commandText) {
        if (commandText == null) {
            return "";
        }
        return commandText.trim().replaceAll("\\s+", " ");
    }

    public static String makeNormalizedKey(String commandText) {
        return normalizeCommand(commandText);
    }

    private static String resolveType(String type, String commandText) {
        if (type == null || type.isBlank()) {
            return isGitCommand(commandText) ? "GIT" : "BASH";
        }
        String normalizedType = type.trim().toUpperCase(Locale.ROOT);
        if (!normalizedType.equals("GIT") && !normalizedType.equals("BASH")) {
            throw new IllegalArgumentException("Entry type must be GIT or BASH.");
        }
        if (normalizedType.equals("GIT") && !isGitCommand(commandText)) {
            throw new IllegalArgumentException("A GIT entry must start with the git command.");
        }
        if (normalizedType.equals("BASH") && isGitCommand(commandText)) {
            throw new IllegalArgumentException("A git command must use the GIT entry type.");
        }
        return normalizedType;
    }

    private static boolean isGitCommand(String commandText) {
        String base = BashHistoryAdapter.findBaseCommand(commandText);
        return base.equals("git");
    }

    private static String inferGitWorkflow(String commandText) {
        String[] parts = commandText.split(" ");
        int commandIndex = 0;
        while (commandIndex < parts.length
                && (parts[commandIndex].equals("sudo") || parts[commandIndex].equals("env")
                || parts[commandIndex].equals("command"))) {
            commandIndex++;
        }
        int subcommandIndex = commandIndex + 1;
        if (subcommandIndex < parts.length) {
            return switch (parts[subcommandIndex].toLowerCase(Locale.ROOT)) {
                case "commit" -> "Commit";
                case "branch", "checkout", "switch", "merge", "rebase" -> "Branching";
                case "push", "pull", "fetch", "clone", "remote" -> "Remote";
                case "status", "diff", "log", "show" -> "Inspection";
                case "add", "reset", "restore", "stash" -> "Working tree";
                default -> "General";
            };
        }
        return "General";
    }

    private static String emptyDefault(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }
}
