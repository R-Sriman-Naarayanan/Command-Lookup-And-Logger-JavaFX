package com.example.cmdlogger.catalog;

public class BashEntry extends CommandEntry {
    private String environment;
    private String baseCommand;

    BashEntry(long id, String title, String commandText, String normalizedKey,
              String description, String flagDetails, String notes,
              int historyCount, int appUsageCount, long lastAccessedSeq,
              long additionSequence, String environment, String baseCommand) {
        super(id, title, commandText, normalizedKey, description, flagDetails, notes,
                historyCount, appUsageCount, lastAccessedSeq, additionSequence);
        this.environment = environment;
        this.baseCommand = baseCommand;
    }

    @Override
    public String getEntryType() {
        return "BASH";
    }

    @Override
    public String getSubcategory() {
        return environment;
    }

    @Override
    public void setSubcategory(String subcategory) {
        environment = subcategory;
    }

    @Override
    public String getBaseCommand() {
        return baseCommand;
    }

    @Override
    public void setBaseCommand(String baseCommand) {
        this.baseCommand = baseCommand;
    }

    @Override
    public String formatHeaderSummary() {
        return "Bash command: " + baseCommand + " — " + getTitle();
    }

    @Override
    public String formatDetailBreakdown() {
        return "Environment: " + environment + "\nBase command: " + baseCommand
                + "\n" + getFlagDetails();
    }
}
