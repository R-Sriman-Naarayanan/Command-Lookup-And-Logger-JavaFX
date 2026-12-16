package com.example.cmdlogger.db;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;

public class CommandRecord {
    private final long id;
    private final String commandText;
    private final String executedAt;
    private final String logDate;
    private final String workingDir;

    public CommandRecord(long id, String commandText, String executedAt, String logDate, String workingDir) {
        this.id = id;
        this.commandText = commandText;
        this.executedAt = executedAt;
        this.logDate = logDate;
        this.workingDir = workingDir;
    }

    public long getId() {
        return id;
    }

    public String getCommandText() {
        return commandText;
    }

    public String getExecutedAt() {
        return executedAt;
    }

    public String getLogDate() {
        return logDate;
    }

    public String getWorkingDir() {
        return workingDir;
    }

    public String getTimeOfDayFormatted() {
        try {
            OffsetDateTime odt = OffsetDateTime.parse(executedAt);
            return odt.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
        } catch (Exception ignored) {
            int tIdx = executedAt.indexOf('T');
            if (tIdx >= 0 && executedAt.length() >= tIdx + 9) {
                return executedAt.substring(tIdx + 1, tIdx + 9);
            }
            return executedAt;
        }
    }

    public String getDayPeriod() {
        try {
            int hour = OffsetDateTime.parse(executedAt).getHour();
            if (hour < 12) return "Morning";
            if (hour < 17) return "Afternoon";
            if (hour < 21) return "Evening";
            return "Night";
        } catch (Exception ignored) {
            return "Local";
        }
    }

    public LocalDate getLocalDate() {
        return LocalDate.parse(logDate);
    }
}
