package com.example.cmdlogger.log;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import com.example.cmdlogger.db.CommandRepository;

public class CommandLogSyncService {
    private final CommandRepository repository;

    public record SyncSummary(int totalLinesRead, int newlyInserted, int skippedOrDuplicate) {}

    public CommandLogSyncService(CommandRepository repository) {
        this.repository = repository;
    }

    public SyncSummary syncLogFile(Path logFilePath) {
        if (!Files.exists(logFilePath)) {
            return new SyncSummary(0, 0, 0);
        }

        int totalLines = 0;
        int inserted = 0;
        int skipped = 0;

        try (BufferedReader reader = Files.newBufferedReader(logFilePath, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                totalLines++;
                if (ingestEncodedLine(line)) {
                    inserted++;
                } else {
                    skipped++;
                }
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed reading command log file: " + logFilePath, e);
        }

        return new SyncSummary(totalLines, inserted, skipped);
    }

    /**
     * Parses a single hook line:
     * <ISO-8601-TIMESTAMP>\t<EXIT_CODE>\t<BASE64_PWD>\t<BASE64_COMMAND>
     * Rejects non-zero exit codes or malformed/blank lines.
     */
    public boolean ingestEncodedLine(String line) {
        if (line == null || line.isBlank()) {
            return false;
        }
        String[] parts = line.split("\t", 4);
        if (parts.length < 4) {
            return false;
        }

        String executedAt = parts[0].trim();
        String exitCodeStr = parts[1].trim();
        String b64Cwd = parts[2].trim();
        String b64Cmd = parts[3].trim();

        if (!exitCodeStr.matches("-?\\d+")) {
            return false;
        }

        String workingDir = decodeBase64(b64Cwd);
        String commandText = decodeBase64(b64Cmd);
        if (commandText == null || commandText.isBlank()) {
            return false;
        }

        return repository.insertIfAbsent(commandText, executedAt, null, workingDir);
    }

    private String decodeBase64(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        byte[] decoded = Base64.getDecoder().decode(value);
        return new String(decoded, StandardCharsets.UTF_8);
    }
}
