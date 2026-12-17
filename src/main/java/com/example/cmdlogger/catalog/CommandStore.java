package com.example.cmdlogger.catalog;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * One in-process owner for catalog state, duplicate checks, usage updates,
 * recency numbering, and SQLite writes.
 */
public final class CommandStore {
    private static final CommandStore INSTANCE = new CommandStore();

    private final ObservableList<CommandEntry> entries = FXCollections.observableArrayList();
    private CommandEntryRepository repository;
    private long accessSequence;
    private long additionSequence;

    private CommandStore() {
    }

    public static CommandStore getInstance() {
        return INSTANCE;
    }

    public void initialize(CommandEntryRepository repository) {
        this.repository = repository;
        List<CommandEntry> loaded = repository.findAll();
        entries.setAll(loaded);
        accessSequence = 0;
        additionSequence = 0;
        for (CommandEntry entry : loaded) {
            accessSequence = Math.max(accessSequence, entry.getLastAccessedSeq());
            additionSequence = Math.max(additionSequence, entry.getAdditionSequence());
        }
    }

    public ObservableList<CommandEntry> getEntries() {
        return FXCollections.unmodifiableObservableList(entries);
    }

    public CommandEntry findDuplicate(String commandText) {
        String key = CommandFactory.makeNormalizedKey(commandText);
        for (CommandEntry entry : entries) {
            if (entry.getNormalizedKey().equals(key)) {
                return entry;
            }
        }
        return null;
    }

    public void add(CommandEntry entry) {
        ensureInitialized();
        if (findDuplicate(entry.getCommandText()) != null) {
            throw new IllegalArgumentException("That command already exists in the catalog.");
        }
        entry.setAdditionSequence(++additionSequence);
        entry.setLastAccessedSeq(++accessSequence);
        repository.save(entry);
        entries.add(0, entry);
    }

    /**
     * Adds one occurrence from imported history or increments the existing
     * entry's occurrence count when the normalized command is already saved.
     */
    public boolean addHistoryOccurrence(CommandEntry importedEntry) {
        ensureInitialized();
        CommandEntry existing = findDuplicate(importedEntry.getCommandText());
        if (existing != null) {
            int previousHistoryCount = existing.getHistoryCount();
            String previousDescription = existing.getDescription();
            String previousFlagDetails = existing.getFlagDetails();
            existing.setHistoryCount(existing.getHistoryCount() + 1);
            if (existing.getDescription().isBlank() && !importedEntry.getDescription().isBlank()) {
                existing.setDescription(importedEntry.getDescription());
            }
            if (existing.getFlagDetails().isBlank() && !importedEntry.getFlagDetails().isBlank()) {
                existing.setFlagDetails(importedEntry.getFlagDetails());
            }
            try {
                repository.save(existing);
            } catch (RuntimeException exception) {
                existing.setHistoryCount(previousHistoryCount);
                existing.setDescription(previousDescription);
                existing.setFlagDetails(previousFlagDetails);
                throw exception;
            }
            int index = entries.indexOf(existing);
            if (index >= 0) {
                entries.set(index, existing);
            }
            return false;
        }
        importedEntry.setHistoryCount(1);
        add(importedEntry);
        return true;
    }

    /**
     * Adds an execution-log occurrence once, retaining its date/time/directory
     * as a note while keeping repeat imports idempotent.
     */
    public boolean addExecutionOccurrence(long recordId, CommandEntry importedEntry,
                                          String executionNote) {
        ensureInitialized();
        CommandEntry existing = findDuplicate(importedEntry.getCommandText());
        CommandEntry target = existing == null ? importedEntry : existing;
        int previousHistoryCount = target.getHistoryCount();
        long previousId = target.getId();
        long previousAdditionSequence = target.getAdditionSequence();
        long previousAccessSequence = target.getLastAccessedSeq();
        String previousNotes = target.getNotes();
        String previousDescription = target.getDescription();
        String previousFlagDetails = target.getFlagDetails();

        target.setHistoryCount(existing == null ? 1 : previousHistoryCount + 1);
        target.setNotes(appendExecutionNote(previousNotes, executionNote));
        if (target.getDescription().isBlank() && !importedEntry.getDescription().isBlank()) {
            target.setDescription(importedEntry.getDescription());
        }
        if (target.getFlagDetails().isBlank() && !importedEntry.getFlagDetails().isBlank()) {
            target.setFlagDetails(importedEntry.getFlagDetails());
        }
        if (existing == null) {
            target.setAdditionSequence(++additionSequence);
            target.setLastAccessedSeq(++accessSequence);
        }

        try {
            if (!repository.saveExecutionOccurrence(target, recordId)) {
                restoreExecutionEntry(target, previousHistoryCount, previousId,
                        previousAdditionSequence, previousAccessSequence, previousNotes,
                        previousDescription, previousFlagDetails);
                return false;
            }
        } catch (RuntimeException exception) {
            restoreExecutionEntry(target, previousHistoryCount, previousId,
                    previousAdditionSequence, previousAccessSequence, previousNotes,
                    previousDescription, previousFlagDetails);
            throw exception;
        }

        if (existing == null) {
            entries.add(0, target);
        } else {
            int index = entries.indexOf(existing);
            if (index >= 0) {
                entries.set(index, existing);
            }
        }
        return true;
    }

    public Set<Long> getImportedExecutionRecordIds() {
        ensureInitialized();
        return repository.findImportedExecutionRecordIds();
    }

    public void saveChanges(CommandEntry entry) {
        ensureInitialized();
        entry.setCommandText(CommandFactory.normalizeCommand(entry.getCommandText()));
        entry.setNormalizedKey(CommandFactory.makeNormalizedKey(entry.getCommandText()));
        CommandEntry duplicate = findDuplicate(entry.getCommandText());
        if (duplicate != null && duplicate.getId() != entry.getId()) {
            throw new IllegalArgumentException("Another entry already has this command.");
        }
        repository.save(entry);
        int index = entries.indexOf(entry);
        if (index >= 0) {
            entries.set(index, entry);
        }
    }

    public void delete(CommandEntry entry) {
        ensureInitialized();
        repository.delete(entry);
        entries.remove(entry);
    }

    public void recordAccess(CommandEntry entry) {
        ensureInitialized();
        int previousUsageCount = entry.getAppUsageCount();
        long previousAccessSequence = entry.getLastAccessedSeq();
        entry.setAppUsageCount(entry.getAppUsageCount() + 1);
        entry.setLastAccessedSeq(++accessSequence);
        try {
            repository.save(entry);
        } catch (RuntimeException exception) {
            entry.setAppUsageCount(previousUsageCount);
            entry.setLastAccessedSeq(previousAccessSequence);
            throw exception;
        }
    }

    public List<CommandEntry> getRecencyOrderedEntries() {
        return entries.stream()
                .sorted(Comparator.comparingLong(CommandEntry::getAdditionSequence).reversed()
                        .thenComparing(Comparator.comparingLong(CommandEntry::getLastAccessedSeq).reversed()))
                .toList();
    }

    private String appendExecutionNote(String notes, String executionNote) {
        if (notes == null || notes.isBlank()) {
            return executionNote;
        }
        return notes + System.lineSeparator() + executionNote;
    }

    private void restoreExecutionEntry(CommandEntry entry, int historyCount, long id,
                                       long additionSeq, long accessSeq, String notes,
                                       String description, String flagDetails) {
        entry.setHistoryCount(historyCount);
        entry.setId(id);
        entry.setAdditionSequence(additionSeq);
        entry.setLastAccessedSeq(accessSeq);
        entry.setNotes(notes);
        entry.setDescription(description);
        entry.setFlagDetails(flagDetails);
    }

    private void ensureInitialized() {
        if (repository == null) {
            throw new IllegalStateException("CommandStore must be initialized before it is used.");
        }
    }
}
