package com.example.cmdlogger.cli;

import com.example.cmdlogger.db.CommandRepository;
import com.example.cmdlogger.log.CommandLogSyncService;

import java.nio.file.Path;

public final class LogIngestorCli {
    private LogIngestorCli() {}

    public static boolean handleCliArgs(String[] args, Path logPath, Path dbPath) {
        if (args == null || args.length == 0) {
            return false;
        }

        CommandRepository repo = new CommandRepository(dbPath);
        CommandLogSyncService syncService = new CommandLogSyncService(repo);

        if ("--sync".equals(args[0])) {
            CommandLogSyncService.SyncSummary summary = syncService.syncLogFile(logPath);
            System.out.printf("Synced %s -> inserted=%d, skipped/dup=%d (lines=%d)%n",
                    logPath, summary.newlyInserted(), summary.skippedOrDuplicate(), summary.totalLinesRead());
            return true;
        }

        if ("--ingest-line".equals(args[0]) && args.length >= 2) {
            boolean inserted = syncService.ingestEncodedLine(args[1]);
            System.out.println(inserted ? "INSERTED" : "SKIPPED");
            return true;
        }

        return false;
    }
}
