package com.example.cmdlogger.catalog;

public class GitEntry extends CommandEntry {
    private String workflowArea;

    GitEntry(long id, String title, String commandText, String normalizedKey,
             String description, String flagDetails, String notes,
             int historyCount, int appUsageCount, long lastAccessedSeq,
             long additionSequence, String workflowArea) {
        super(id, title, commandText, normalizedKey, description, flagDetails, notes,
                historyCount, appUsageCount, lastAccessedSeq, additionSequence);
        this.workflowArea = workflowArea;
    }

    @Override
    public String getEntryType() {
        return "GIT";
    }

    @Override
    public String getSubcategory() {
        return workflowArea;
    }

    @Override
    public void setSubcategory(String subcategory) {
        workflowArea = subcategory;
    }

    @Override
    public String getBaseCommand() {
        return "git";
    }

    @Override
    public void setBaseCommand(String baseCommand) {
        // The base command is always git for this entry type.
    }

    @Override
    public String formatHeaderSummary() {
        return "Git workflow: " + workflowArea + " — " + getTitle();
    }

    @Override
    public String formatDetailBreakdown() {
        return "Git workflow area: " + workflowArea + "\n" + getFlagDetails();
    }
}
