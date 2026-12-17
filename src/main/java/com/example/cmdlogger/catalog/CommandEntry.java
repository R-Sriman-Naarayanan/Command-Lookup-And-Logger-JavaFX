package com.example.cmdlogger.catalog;

/**
 * Shared information for a saved command. GitEntry and BashEntry provide the
 * small pieces of information that are specific to their command type.
 */
public abstract class CommandEntry {
    private long id;
    private String title;
    private String commandText;
    private String normalizedKey;
    private String description;
    private String flagDetails;
    private String notes;
    private int historyCount;
    private int appUsageCount;
    private long lastAccessedSeq;
    private long additionSequence;

    protected CommandEntry(long id, String title, String commandText, String normalizedKey,
                           String description, String flagDetails, String notes,
                           int historyCount, int appUsageCount, long lastAccessedSeq,
                           long additionSequence) {
        this.id = id;
        this.title = title;
        this.commandText = commandText;
        this.normalizedKey = normalizedKey;
        this.description = description;
        this.flagDetails = flagDetails;
        this.notes = notes;
        this.historyCount = historyCount;
        this.appUsageCount = appUsageCount;
        this.lastAccessedSeq = lastAccessedSeq;
        this.additionSequence = additionSequence;
    }

    public abstract String getEntryType();

    public abstract String getSubcategory();

    public abstract String formatHeaderSummary();

    public abstract String formatDetailBreakdown();

    public abstract String getBaseCommand();

    public abstract void setSubcategory(String subcategory);

    public abstract void setBaseCommand(String baseCommand);

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getCommandText() {
        return commandText;
    }

    public void setCommandText(String commandText) {
        this.commandText = commandText;
    }

    public String getNormalizedKey() {
        return normalizedKey;
    }

    public void setNormalizedKey(String normalizedKey) {
        this.normalizedKey = normalizedKey;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getFlagDetails() {
        return flagDetails;
    }

    public void setFlagDetails(String flagDetails) {
        this.flagDetails = flagDetails;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public int getHistoryCount() {
        return historyCount;
    }

    public void setHistoryCount(int historyCount) {
        this.historyCount = historyCount;
    }

    public int getAppUsageCount() {
        return appUsageCount;
    }

    public void setAppUsageCount(int appUsageCount) {
        this.appUsageCount = appUsageCount;
    }

    public long getLastAccessedSeq() {
        return lastAccessedSeq;
    }

    public void setLastAccessedSeq(long lastAccessedSeq) {
        this.lastAccessedSeq = lastAccessedSeq;
    }

    public long getAdditionSequence() {
        return additionSequence;
    }

    public void setAdditionSequence(long additionSequence) {
        this.additionSequence = additionSequence;
    }

    public int getTotalUsageCount() {
        return historyCount + appUsageCount;
    }
}
