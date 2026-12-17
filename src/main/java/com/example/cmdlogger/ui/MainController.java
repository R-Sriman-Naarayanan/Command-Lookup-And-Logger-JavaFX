package com.example.cmdlogger.ui;

import com.example.cmdlogger.catalog.BashHistoryAdapter;
import com.example.cmdlogger.catalog.CommandEntry;
import com.example.cmdlogger.catalog.CommandFactory;
import com.example.cmdlogger.catalog.CommandStore;
import com.example.cmdlogger.db.CommandRecord;
import com.example.cmdlogger.db.CommandRepository;
import com.example.cmdlogger.log.CommandLogSyncService;
import javafx.concurrent.Task;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.Cursor;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Locale;
import java.util.Set;

/**
 * Builds the three catalog pages, shared details, and execution-log browser.
 */
public class MainController {
    private final CommandStore store;
    private final BashHistoryAdapter historyAdapter;
    private final Path historyPath;
    private final CommandRepository executionRepository;
    private final CommandLogSyncService syncService;
    private final Path logPath;
    private final BorderPane root = new BorderPane();
    private final ListView<CommandEntry> searchResults = new ListView<>();
    private final SortedList<CommandEntry> sortedEntries;
    private final FilteredList<CommandEntry> filteredEntries;
    private final Map<String, CommandEntry> treeEntriesByLabel = new HashMap<>();
    private final Map<String, TreeItem<String>> allTypeItems = new HashMap<>();
    private final Map<String, Map<String, TreeItem<String>>> allCategoryItems = new HashMap<>();
    private final Map<Long, TreeItem<String>> allEntryItems = new HashMap<>();
    private final Map<Long, String> allEntryCategoryKeys = new HashMap<>();
    private final Deque<PageState> pageHistory = new ArrayDeque<>();
    private Label statusLabel;
    private Label currentUsageLabel;
    private TextArea currentDetailDescription;
    private TextArea currentDetailFlags;
    private TextArea currentDetailNotes;
    private Button backButton;
    private Button syncButton;
    private String currentSearchQuery = "";
    private String currentPage = "";
    private boolean syncRunning;
    private boolean detailEditing;
    private CommandEntry currentDetailEntry;
    private Parent searchPage;
    private Parent createPage;
    private VBox allCommandsPage;
    private TreeView<String> allCommandsTree;
    private TreeItem<String> allCommandsRoot;
    private Parent executionLogView;
    private final ExecutionLogPage executionLogPage;

    private record ImportedExecution(CommandRecord record, CommandEntry entry) {
    }

    private record PageState(String page, CommandEntry detailEntry) {
    }

    private record SyncResult(CommandLogSyncService.SyncSummary summary,
                              List<ImportedExecution> imports) {
    }

    public MainController(CommandStore store, BashHistoryAdapter historyAdapter, Path historyPath,
                          CommandRepository executionRepository,
                          CommandLogSyncService syncService, Path logPath) {
        this.store = store;
        this.historyAdapter = historyAdapter;
        this.historyPath = historyPath;
        this.executionRepository = executionRepository;
        this.syncService = syncService;
        this.logPath = logPath;
        sortedEntries = new SortedList<>(store.getEntries());
        sortedEntries.setComparator(Comparator
                .comparingLong(CommandEntry::getAdditionSequence).reversed()
                .thenComparing(Comparator.comparingLong(CommandEntry::getLastAccessedSeq).reversed()));
        filteredEntries = new FilteredList<>(sortedEntries, entry -> true);
        executionLogPage = new ExecutionLogPage(executionRepository, historyAdapter,
                store, this::updateStatus, this::syncAll);
    }

    public Parent createRoot() {
        root.getStyleClass().add("app-root");
        root.setTop(buildNavigation());
        statusLabel = new Label("Ready");
        statusLabel.getStyleClass().add("muted-caption");
        BorderPane.setMargin(statusLabel, new Insets(8, 16, 8, 16));
        root.setBottom(statusLabel);
        showExecutionLogPage();
        store.getEntries().addListener((javafx.collections.ListChangeListener<CommandEntry>) change -> {
            if (currentPage.equals("all")) {
                refreshAllCommandsTree();
            }
        });
        importExecutionRecordsAtStartup();
        return root;
    }

    private void importExecutionRecordsAtStartup() {
        statusLabel.setText("Loading execution-log commands into the catalog...");
        Task<List<ImportedExecution>> task = new Task<>() {
            @Override
            protected List<ImportedExecution> call() {
                return findUnimportedExecutionRecords();
            }
        };
        task.setOnSucceeded(event -> {
            try {
                int imported = 0;
                for (ImportedExecution item : task.getValue()) {
                    if (store.addExecutionOccurrence(item.record().getId(), item.entry(),
                            ExecutionLogPage.formatExecutionNote(item.record()))) {
                        imported++;
                    }
                }
                statusLabel.setText(imported == 0
                        ? "Ready"
                        : "Created " + imported + " new catalog "
                        + (imported == 1 ? "entry" : "entries") + " from execution history.");
            } catch (RuntimeException exception) {
                showAlert(Alert.AlertType.ERROR, "Execution-log catalog import failed",
                        exception.getMessage());
                statusLabel.setText("Execution-log catalog import failed.");
            }
        });
        task.setOnFailed(event -> {
            showAlert(Alert.AlertType.ERROR, "Execution-log catalog import failed",
                    task.getException() == null ? "An unknown error occurred."
                            : task.getException().getMessage());
            statusLabel.setText("Execution-log catalog import failed.");
        });
        Thread worker = new Thread(task, "execution-catalog-import");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Synchronizes the shell log and enriches every newly stored record once.
     * The same action is used by the header button, log-page button, and Ctrl+R.
     */
    public void syncAll() {
        if (syncRunning) {
            return;
        }
        syncRunning = true;
        syncButton.setDisable(true);
        executionLogPage.setSyncDisabled(true);
        updateStatus("Syncing commands.log and enriching catalog entries...");

        Task<SyncResult> task = new Task<>() {
            @Override
            protected SyncResult call() {
                CommandLogSyncService.SyncSummary summary = syncService.syncLogFile(logPath);
                return new SyncResult(summary, findUnimportedExecutionRecords());
            }
        };
        task.setOnSucceeded(event -> finishGlobalSync(task.getValue(), null));
        task.setOnFailed(event -> finishGlobalSync(null, task.getException()));
        Thread worker = new Thread(task, "global-command-sync");
        worker.setDaemon(true);
        worker.start();
    }

    private List<ImportedExecution> findUnimportedExecutionRecords() {
        Set<Long> importedIds = store.getImportedExecutionRecordIds();
        List<ImportedExecution> pending = new ArrayList<>();
        for (CommandRecord record : executionRepository.findAllAscending()) {
            if (!importedIds.contains(record.getId())) {
                pending.add(new ImportedExecution(record,
                        historyAdapter.buildEntryFromCommand(record.getCommandText())));
            }
        }
        return pending;
    }

    private void finishGlobalSync(SyncResult result, Throwable failure) {
        int catalogUpdates = 0;
        int importedRecords = 0;
        String message;
        try {
            if (failure != null) {
                message = "Command sync failed: " + failure.getMessage();
            } else {
                for (ImportedExecution item : result.imports()) {
                    if (store.addExecutionOccurrence(item.record().getId(), item.entry(),
                            ExecutionLogPage.formatExecutionNote(item.record()))) {
                        catalogUpdates++;
                    }
                    importedRecords++;
                }
                message = "Synced " + logPath.getFileName() + " ("
                        + result.summary().newlyInserted() + " new log rows); "
                        + importedRecords + " execution record(s) imported; "
                        + catalogUpdates + " new catalog "
                        + (catalogUpdates == 1 ? "entry" : "entries") + " created.";
            }
        } catch (RuntimeException exception) {
            failure = exception;
            message = "Command sync completed with a catalog error: " + exception.getMessage();
        } finally {
            syncRunning = false;
            syncButton.setDisable(false);
            executionLogPage.setSyncDisabled(false);
        }

        if (failure != null) {
            showAlert(Alert.AlertType.ERROR, "Command sync failed", failure.getMessage());
        }
        refreshCurrentDetail();
        if (currentPage.equals("execution")) {
            executionLogPage.refreshAfterSync(message);
        } else {
            updateStatus(message);
        }
    }

    private void refreshCurrentDetail() {
        if (!currentPage.equals("detail") || currentDetailEntry == null || currentUsageLabel == null) {
            return;
        }
        currentUsageLabel.setText(currentDetailEntry.getEntryType() + " · "
                + currentDetailEntry.getSubcategory()
                + " · History occurrences: " + currentDetailEntry.getHistoryCount()
                + " · App uses: " + currentDetailEntry.getAppUsageCount());
        if (!detailEditing) {
            if (currentDetailDescription != null) {
                currentDetailDescription.setText(currentDetailEntry.getDescription());
            }
            if (currentDetailFlags != null) {
                currentDetailFlags.setText(currentDetailEntry.getFlagDetails());
            }
            if (currentDetailNotes != null) {
                currentDetailNotes.setText(currentDetailEntry.getNotes());
            }
        }
    }

    private HBox buildNavigation() {
        HBox navigation = new HBox(10);
        navigation.setAlignment(Pos.CENTER_LEFT);
        navigation.setPadding(new Insets(14, 18, 14, 18));
        navigation.getStyleClass().add("top-bar");

        Label title = new Label("Command & Workflow Lookup");
        title.getStyleClass().add("app-title");
        backButton = new Button("Back");
        backButton.setDisable(true);
        Button searchButton = new Button("Search & Recency");
        Button createButton = new Button("Create Entry");
        Button allButton = new Button("All Commands");
        Button logButton = new Button("Execution Log");
        syncButton = new Button("Sync");
        syncButton.setTooltip(new javafx.scene.control.Tooltip("Sync command log and update the catalog (Ctrl+R)"));
        syncButton.getStyleClass().add("primary-btn");
        backButton.setOnAction(event -> goBack());
        searchButton.setOnAction(event -> navigateTo("search"));
        createButton.setOnAction(event -> navigateTo("create"));
        allButton.setOnAction(event -> navigateTo("all"));
        logButton.setOnAction(event -> navigateTo("execution"));
        syncButton.setOnAction(event -> syncAll());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        navigation.getChildren().addAll(title, backButton, logButton, searchButton,
                createButton, allButton, spacer, syncButton);
        return navigation;
    }

    private void navigateTo(String page) {
        if (page.equals(currentPage)) {
            return;
        }
        pageHistory.push(currentState());
        displayPage(page, null);
    }

    private void goBack() {
        if (pageHistory.isEmpty()) {
            return;
        }
        PageState previous = pageHistory.pop();
        displayPage(previous.page(), previous.detailEntry());
    }

    private PageState currentState() {
        return new PageState(currentPage,
                currentPage.equals("detail") ? currentDetailEntry : null);
    }

    private void displayPage(String page, CommandEntry detailEntry) {
        switch (page) {
            case "execution" -> showExecutionLogPage();
            case "search" -> showSearchPage();
            case "create" -> showCreatePage();
            case "all" -> showAllCommandsPage();
            case "detail" -> {
                if (detailEntry != null) {
                    showDetails(detailEntry, false);
                }
            }
            default -> throw new IllegalArgumentException("Unknown page: " + page);
        }
        updateBackButton();
    }

    private void updateBackButton() {
        if (backButton != null) {
            backButton.setDisable(pageHistory.isEmpty());
        }
    }

    private void showSearchPage() {
        currentPage = "search";
        if (searchPage == null) {
            searchPage = buildSearchPage();
        }
        root.setCenter(searchPage);
        refreshSearchResults();
    }

    private Parent buildSearchPage() {
        VBox page = new VBox(12);
        page.setPadding(new Insets(20));
        Label heading = new Label("Search commands");
        heading.getStyleClass().add("section-heading");
        TextField searchField = new TextField();
        searchResults.setItems(filteredEntries);
        searchField.setPromptText("Search by command, title, type, or workflow...");
        searchField.setText(currentSearchQuery);
        searchField.textProperty().addListener((observable, oldValue, newValue) -> updateSearchResults(newValue));
        searchField.setOnAction(event -> {
            CommandEntry first = searchResults.getItems().isEmpty() ? null : searchResults.getItems().get(0);
            if (first != null) {
                openDetails(first);
            }
        });

        searchResults.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(CommandEntry entry, boolean empty) {
                super.updateItem(entry, empty);
                if (empty || entry == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }

                VBox details = new VBox(4);
                Label command = new Label(entry.getCommandText());
                command.setWrapText(true);
                command.getStyleClass().add("mono-label");
                command.setCursor(Cursor.HAND);
                command.setOnMouseClicked(event -> openDetails(entry));
                Label description = new Label(formatSearchMetadata(entry));
                description.getStyleClass().add("muted-caption");
                description.setWrapText(true);
                details.getChildren().addAll(command, description);
                HBox.setHgrow(details, Priority.ALWAYS);

                Button copyButton = new Button("Copy");
                Button openButton = new Button("Details");
                copyButton.setOnAction(event -> copyCommand(entry));
                openButton.setOnAction(event -> openDetails(entry));
                HBox row = new HBox(12, details, copyButton, openButton);
                row.setAlignment(Pos.CENTER_LEFT);
                row.setPadding(new Insets(7, 4, 7, 4));
                setGraphic(row);
            }
        });
        VBox.setVgrow(searchResults, Priority.ALWAYS);
        page.getChildren().addAll(heading, searchField, new Separator(), searchResults);
        return page;
    }

    private void updateSearchResults(String query) {
        currentSearchQuery = query == null ? "" : query.trim();
        String needle = currentSearchQuery.toLowerCase(Locale.ROOT);
        filteredEntries.setPredicate(entry -> {
            String searchable = (entry.getTitle() + " " + entry.getCommandText() + " "
                    + entry.getEntryType() + " " + entry.getSubcategory() + " "
                    + entry.getDescription()).toLowerCase(Locale.ROOT);
            return needle.isEmpty() || searchable.contains(needle);
        });
    }

    private void refreshSearchResults() {
        searchResults.refresh();
    }

    private String formatSearchMetadata(CommandEntry entry) {
        String metadata = entry.getEntryType() + " · " + entry.getSubcategory();
        String latestExecution = latestExecutionNote(entry.getNotes());
        if (!latestExecution.isBlank()) {
            metadata += " · " + latestExecution;
        }
        return metadata + " · History " + entry.getHistoryCount()
                + " · App uses " + entry.getAppUsageCount()
                + " · Total " + entry.getTotalUsageCount();
    }

    private String latestExecutionNote(String notes) {
        if (notes == null || notes.isBlank()) {
            return "";
        }
        String latest = "";
        for (String line : notes.split("\\R")) {
            if (line.startsWith("Execution: ")) {
                latest = line;
            }
        }
        return latest;
    }

    private void showCreatePage() {
        currentPage = "create";
        if (createPage != null) {
            root.setCenter(createPage);
            return;
        }
        VBox form = new VBox(10);
        form.setPadding(new Insets(20));
        Label heading = new Label("Create a command entry");
        heading.getStyleClass().add("section-heading");

        ComboBox<String> type = new ComboBox<>();
        type.getItems().addAll("BASH", "GIT");
        type.setValue("BASH");
        TextField title = new TextField();
        title.setPromptText("Title");
        TextArea command = new TextArea();
        command.setPromptText("Full command string");
        command.setPrefRowCount(2);
        TextField subcategory = new TextField();
        subcategory.setPromptText("Subcategory or workflow area");
        TextArea description = new TextArea();
        description.setPromptText("Brief description (optional)");
        description.setPrefRowCount(2);
        TextArea flags = new TextArea();
        flags.setPromptText("Flag and parameter explanations (optional)");
        flags.setPrefRowCount(3);
        TextArea notes = new TextArea();
        notes.setPromptText("Notes (optional)");
        notes.setPrefRowCount(2);

        Button save = new Button("Save command");
        save.getStyleClass().add("primary-btn");
        save.setOnAction(event -> {
            CommandEntry duplicate = store.findDuplicate(command.getText());
            if (duplicate != null) {
                showAlert(Alert.AlertType.WARNING, "Duplicate command",
                        "This command is already saved as \"" + duplicate.getTitle() + "\".");
                return;
            }
            try {
                CommandEntry entry = CommandFactory.create(type.getValue(), title.getText(),
                        command.getText(), subcategory.getText(), description.getText(),
                        flags.getText(), notes.getText());
                store.add(entry);
                statusLabel.setText("Saved " + entry.getTitle() + " to SQLite.");
                pageHistory.push(currentState());
                currentDetailEntry = entry;
                showDetails(entry, false);
                updateBackButton();
            } catch (IllegalArgumentException exception) {
                showAlert(Alert.AlertType.WARNING, "Could not save entry", exception.getMessage());
            } catch (RuntimeException exception) {
                showAlert(Alert.AlertType.ERROR, "Could not save entry", exception.getMessage());
            }
        });

        Button importHistory = new Button("Import ~/.bash_history");
        importHistory.setOnAction(event -> importBashHistory(importHistory));
        Label localOnly = new Label("History is read locally. Lines beginning with # are skipped; timestamps are not used.");
        localOnly.getStyleClass().add("muted-caption");

        VBox fields = new VBox(8,
                labeled("Type", type),
                labeled("Title", title),
                labeled("Command", command),
                labeled("Subcategory / workflow", subcategory),
                labeled("Description", description),
                labeled("Flag details", flags),
                labeled("Notes", notes));
        ScrollPane scrollPane = new ScrollPane(fields);
        scrollPane.setFitToWidth(true);
        VBox.setVgrow(scrollPane, Priority.ALWAYS);
        HBox actions = new HBox(10, save, importHistory);
        actions.setAlignment(Pos.CENTER_LEFT);
        form.getChildren().addAll(heading, scrollPane, actions, localOnly);
        createPage = form;
        root.setCenter(createPage);
    }

    private VBox labeled(String label, javafx.scene.Node input) {
        Label fieldLabel = new Label(label);
        fieldLabel.getStyleClass().add("field-label");
        VBox box = new VBox(4, fieldLabel, input);
        if (input instanceof TextArea) {
            ((TextArea) input).setWrapText(true);
        }
        return box;
    }

    private void importBashHistory(Button importButton) {
        importButton.setDisable(true);
        statusLabel.setText("Reading local bash history and looking up local man pages...");
        Task<BashHistoryAdapter.ImportResult> task = new Task<>() {
            @Override
            protected BashHistoryAdapter.ImportResult call() {
                return historyAdapter.readHistory(historyPath);
            }
        };
        task.setOnSucceeded(event -> {
            try {
                int inserted = 0;
                for (CommandEntry entry : task.getValue().entries()) {
                    if (store.addHistoryOccurrence(entry)) {
                        inserted++;
                    }
                }
                statusLabel.setText("Imported " + inserted + " new command(s); "
                        + (task.getValue().entries().size() - inserted)
                        + " existing occurrence(s) updated; "
                        + task.getValue().ignoredLines() + " line(s) ignored.");
            } catch (RuntimeException exception) {
                showAlert(Alert.AlertType.ERROR, "History import failed", exception.getMessage());
                statusLabel.setText("History import failed.");
            } finally {
                importButton.setDisable(false);
            }
        });
        task.setOnFailed(event -> {
            importButton.setDisable(false);
            showAlert(Alert.AlertType.ERROR, "History import failed",
                    task.getException() == null ? "An unknown error occurred."
                            : task.getException().getMessage());
            statusLabel.setText("History import failed.");
        });
        Thread importThread = new Thread(task, "bash-history-import");
        importThread.setDaemon(true);
        importThread.start();
    }

    private void showAllCommandsPage() {
        currentPage = "all";
        if (allCommandsPage == null) {
            allCommandsRoot = new TreeItem<>("Commands");
            allCommandsRoot.setExpanded(true);
            addTypeBranch("BASH");
            addTypeBranch("GIT");

            allCommandsTree = new TreeView<>(allCommandsRoot);
            allCommandsTree.setShowRoot(false);
            allCommandsTree.getSelectionModel().selectedItemProperty().addListener(
                    (observable, oldItem, newItem) -> {
                        if (newItem != null) {
                            CommandEntry entry = treeEntriesByLabel.get(newItem.getValue());
                            if (entry != null) {
                                openDetails(entry);
                            }
                        }
                    });
            Label heading = new Label("All saved commands");
            heading.getStyleClass().add("section-heading");
            VBox.setVgrow(allCommandsTree, Priority.ALWAYS);
            allCommandsPage = new VBox(12, heading, allCommandsTree);
            allCommandsPage.setPadding(new Insets(20));
        }
        refreshAllCommandsTree();
        root.setCenter(allCommandsPage);
    }

    private void addTypeBranch(String type) {
        TreeItem<String> typeItem = new TreeItem<>(type);
        typeItem.setExpanded(true);
        allTypeItems.put(type, typeItem);
        allCommandsRoot.getChildren().add(typeItem);
        allCategoryItems.put(type, new TreeMap<>());
    }

    /**
     * Adds, moves, or removes only affected tree rows so expansion and scroll
     * state survive catalog changes.
     */
    private void refreshAllCommandsTree() {
        if (allCommandsTree == null) {
            return;
        }
        Map<Long, CommandEntry> currentEntries = new HashMap<>();
        for (CommandEntry entry : store.getEntries()) {
            currentEntries.put(entry.getId(), entry);
        }

        List<Long> removedIds = new ArrayList<>();
        for (Long id : allEntryItems.keySet()) {
            if (!currentEntries.containsKey(id)) {
                removedIds.add(id);
            }
        }
        for (Long id : removedIds) {
            TreeItem<String> item = allEntryItems.remove(id);
            String oldLabel = item.getValue();
            treeEntriesByLabel.remove(oldLabel);
            item.getParent().getChildren().remove(item);
            allEntryCategoryKeys.remove(id);
        }

        for (CommandEntry entry : store.getRecencyOrderedEntries()) {
            String categoryKey = entry.getEntryType() + "\u0000" + entry.getSubcategory();
            TreeItem<String> category = findOrCreateCategory(entry);
            String label = "#" + entry.getId() + " · " + entry.getTitle()
                    + " — " + entry.getCommandText();
            TreeItem<String> item = allEntryItems.get(entry.getId());
            if (item == null) {
                item = new TreeItem<>(label);
                category.getChildren().add(item);
                allEntryItems.put(entry.getId(), item);
                allEntryCategoryKeys.put(entry.getId(), categoryKey);
            } else {
                String oldLabel = item.getValue();
                if (!oldLabel.equals(label)) {
                    treeEntriesByLabel.remove(oldLabel);
                    item.setValue(label);
                }
                if (!categoryKey.equals(allEntryCategoryKeys.get(entry.getId()))) {
                    item.getParent().getChildren().remove(item);
                    category.getChildren().add(item);
                    allEntryCategoryKeys.put(entry.getId(), categoryKey);
                }
            }
            treeEntriesByLabel.put(label, entry);
        }
    }

    private TreeItem<String> findOrCreateCategory(CommandEntry entry) {
        Map<String, TreeItem<String>> categories = allCategoryItems.get(entry.getEntryType());
        TreeItem<String> category = categories.get(entry.getSubcategory());
        if (category == null) {
            category = new TreeItem<>(entry.getSubcategory());
            category.setExpanded(true);
            categories.put(entry.getSubcategory(), category);
            allTypeItems.get(entry.getEntryType()).getChildren().add(category);
        }
        return category;
    }

    private void showExecutionLogPage() {
        currentPage = "execution";
        if (executionLogView == null) {
            executionLogView = executionLogPage.getView();
        } else {
            executionLogPage.refresh();
        }
        root.setCenter(executionLogView);
    }

    private void openDetails(CommandEntry entry) {
        pageHistory.push(currentState());
        store.recordAccess(entry);
        currentDetailEntry = entry;
        showDetails(entry, false);
        updateBackButton();
    }

    private void showDetails(CommandEntry entry, boolean editing) {
        currentPage = "detail";
        currentDetailEntry = entry;
        detailEditing = editing;
        VBox page = new VBox(12);
        page.setPadding(new Insets(20));

        Label heading = new Label(entry.formatHeaderSummary());
        heading.getStyleClass().add("section-heading");
        TextField title = new TextField(entry.getTitle());
        title.setEditable(editing);
        TextArea command = new TextArea(entry.getCommandText());
        command.setWrapText(true);
        command.setEditable(editing);
        command.setPrefRowCount(2);

        Button copy = new Button("Copy");
        copy.setOnAction(event -> copyCommand(entry));
        Button edit = new Button(editing ? "Save" : "Edit");
        edit.getStyleClass().add("primary-btn");
        Button delete = new Button("Delete");
        delete.setOnAction(event -> deleteEntry(entry));

        TextArea description = new TextArea(entry.getDescription());
        description.setPromptText("Brief 1–2 line command summary");
        description.setWrapText(true);
        description.setEditable(editing);
        description.setPrefRowCount(3);
        TextArea flagDetails = new TextArea(entry.getFlagDetails());
        flagDetails.setPromptText("Flag and parameter explanations");
        flagDetails.setWrapText(true);
        flagDetails.setEditable(editing);
        flagDetails.setPrefRowCount(5);
        TextField subcategory = new TextField(entry.getSubcategory());
        subcategory.setEditable(editing);
        TextArea notes = new TextArea(entry.getNotes());
        notes.setWrapText(true);
        notes.setEditable(editing);
        notes.setPrefRowCount(3);

        Label typeAndUsage = new Label(entry.getEntryType() + " · " + entry.getSubcategory()
                + " · History occurrences: " + entry.getHistoryCount()
                + " · App uses: " + entry.getAppUsageCount());
        typeAndUsage.getStyleClass().add("muted-caption");
        currentUsageLabel = typeAndUsage;
        currentDetailDescription = description;
        currentDetailFlags = flagDetails;
        currentDetailNotes = notes;

        edit.setOnAction(event -> {
            if (!editing) {
                showDetails(entry, true);
                return;
            }
            String updatedCommand = CommandFactory.normalizeCommand(command.getText());
            if (updatedCommand.isBlank()) {
                showAlert(Alert.AlertType.WARNING, "Command is required",
                        "Enter a command before saving.");
                return;
            }
            CommandEntry validated;
            try {
                validated = CommandFactory.create(entry.getEntryType(), title.getText(),
                        updatedCommand, subcategory.getText(), description.getText(),
                        flagDetails.getText(), notes.getText());
            } catch (IllegalArgumentException exception) {
                showAlert(Alert.AlertType.WARNING, "Could not save changes", exception.getMessage());
                return;
            }
            String oldCommand = entry.getCommandText();
            String oldKey = entry.getNormalizedKey();
            String oldTitle = entry.getTitle();
            String oldSubcategory = entry.getSubcategory();
            String oldBase = entry.getBaseCommand();
            String oldDescription = entry.getDescription();
            String oldFlags = entry.getFlagDetails();
            String oldNotes = entry.getNotes();
            entry.setCommandText(updatedCommand);
            entry.setNormalizedKey(CommandFactory.makeNormalizedKey(updatedCommand));
            entry.setTitle(validated.getTitle());
            entry.setSubcategory(validated.getSubcategory());
            entry.setBaseCommand(validated.getBaseCommand());
            entry.setDescription(description.getText());
            entry.setFlagDetails(flagDetails.getText());
            entry.setNotes(notes.getText());
            try {
                store.saveChanges(entry);
                statusLabel.setText("Changes saved to SQLite.");
                showDetails(entry, false);
                detailEditing = false;
            } catch (RuntimeException exception) {
                entry.setCommandText(oldCommand);
                entry.setNormalizedKey(oldKey);
                entry.setTitle(oldTitle);
                entry.setSubcategory(oldSubcategory);
                entry.setBaseCommand(oldBase);
                entry.setDescription(oldDescription);
                entry.setFlagDetails(oldFlags);
                entry.setNotes(oldNotes);
                showAlert(Alert.AlertType.WARNING, "Could not save changes", exception.getMessage());
            }
        });

        HBox commandHeader = new HBox(10, new Label("Full command"), copy, edit, delete);
        commandHeader.setAlignment(Pos.CENTER_LEFT);
        VBox content = new VBox(8,
                commandHeader, command,
                typeAndUsage,
                labeled("Title", title),
                labeled("Summary", description),
                labeled("Flags and parameters", flagDetails),
                labeled("Subcategory / workflow area", subcategory),
                labeled("Notes", notes));
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        VBox.setVgrow(scrollPane, Priority.ALWAYS);
        page.getChildren().addAll(heading, scrollPane);
        root.setCenter(page);
    }

    private void copyCommand(CommandEntry entry) {
        ClipboardContent content = new ClipboardContent();
        content.putString(entry.getCommandText());
        Clipboard.getSystemClipboard().setContent(content);
        store.recordAccess(entry);
        if (currentPage.equals("search")) {
            searchResults.refresh();
        } else if (currentPage.equals("detail")) {
            currentUsageLabel.setText(entry.getEntryType() + " · " + entry.getSubcategory()
                    + " · History occurrences: " + entry.getHistoryCount()
                    + " · App uses: " + entry.getAppUsageCount());
        }
        statusLabel.setText("Copied command to clipboard.");
    }

    private void deleteEntry(CommandEntry entry) {
        Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
        confirmation.setTitle("Delete command");
        confirmation.setHeaderText(null);
        confirmation.setContentText("Delete \"" + entry.getTitle() + "\" from the catalog?");
        if (root.getScene() != null) {
            confirmation.initOwner(root.getScene().getWindow());
        }
        if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
            return;
        }
        try {
            store.delete(entry);
            statusLabel.setText("Deleted " + entry.getTitle() + " from SQLite.");
            if (pageHistory.isEmpty()) {
                displayPage("search", null);
            } else {
                goBack();
            }
        } catch (RuntimeException exception) {
            showAlert(Alert.AlertType.ERROR, "Could not delete command", exception.getMessage());
        }
    }

    private void showAlert(Alert.AlertType type, String title, String message) {
        Alert alert = new Alert(type);
        Window owner = root.getScene() == null ? null : root.getScene().getWindow();
        if (owner != null) {
            alert.initOwner(owner);
        }
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message == null ? "An error occurred." : message);
        alert.showAndWait();
    }

    private void updateStatus(String message) {
        if (statusLabel != null) {
            statusLabel.setText(message);
        }
    }
}
