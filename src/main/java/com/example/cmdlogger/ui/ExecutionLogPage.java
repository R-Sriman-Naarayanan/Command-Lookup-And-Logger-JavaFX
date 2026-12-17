package com.example.cmdlogger.ui;

import com.example.cmdlogger.catalog.BashHistoryAdapter;
import com.example.cmdlogger.catalog.CommandEntry;
import com.example.cmdlogger.catalog.CommandStore;
import com.example.cmdlogger.db.CommandRecord;
import com.example.cmdlogger.db.CommandRepository;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.DatePicker;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.control.Tooltip;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Date-based browser for shell execution records, kept separate from the
 * reusable command catalog.
 */
public class ExecutionLogPage {
    private final CommandRepository repository;
    private final BashHistoryAdapter historyAdapter;
    private final CommandStore store;
    private final Consumer<String> statusUpdater;
    private final Runnable syncAction;
    private final ObservableList<CommandRecord> displayedRows = FXCollections.observableArrayList();
    private final List<Button> loadButtons = new ArrayList<>();

    private VBox view;
    private DatePicker datePicker;
    private TableView<CommandRecord> table;
    private Label countLabel;
    private Label idValue;
    private Label timestampValue;
    private Label periodValue;
    private Label directoryValue;
    private TextArea commandArea;
    private Button syncButton;
    private LocalDate displayedDate;
    private boolean loading;
    private boolean syncDisabled;
    private boolean refreshPending;
    private String statusAfterRefresh;

    private record EnrichedRecord(CommandRecord record, CommandEntry entry, String executionNote) {
    }

    public ExecutionLogPage(CommandRepository repository,
                            BashHistoryAdapter historyAdapter,
                            CommandStore store,
                            Consumer<String> statusUpdater,
                            Runnable syncAction) {
        this.repository = repository;
        this.historyAdapter = historyAdapter;
        this.store = store;
        this.statusUpdater = statusUpdater;
        this.syncAction = syncAction;
    }

    public Parent getView() {
        if (view == null) {
            buildView();
            reload(datePicker.getValue());
        }
        return view;
    }

    public void refresh() {
        if (view == null) {
            getView();
        } else if (loading) {
            refreshPending = true;
        } else {
            reload(datePicker.getValue());
        }
    }

    public void refreshAfterSync(String finalStatus) {
        statusAfterRefresh = finalStatus;
        refresh();
    }

    public void setSyncDisabled(boolean disabled) {
        syncDisabled = disabled;
        if (syncButton != null) {
            syncButton.setDisable(disabled || loading);
        }
    }

    private void buildView() {
        view = new VBox(10);
        view.setPadding(new Insets(18));

        Label heading = new Label("Execution log");
        heading.getStyleClass().add("section-heading");

        datePicker = new DatePicker(LocalDate.now());
        datePicker.setPrefWidth(150);
        datePicker.valueProperty().addListener((observable, oldDate, newDate) -> {
            if (newDate != null && !newDate.equals(displayedDate)) {
                reload(newDate);
            }
        });

        Button previousDay = new Button("<");
        previousDay.setTooltip(new Tooltip("Previous day"));
        previousDay.setOnAction(event -> datePicker.setValue(datePicker.getValue().minusDays(1)));
        Button nextDay = new Button(">");
        nextDay.setTooltip(new Tooltip("Next day"));
        nextDay.setOnAction(event -> datePicker.setValue(datePicker.getValue().plusDays(1)));
        Button today = new Button("Today");
        today.setOnAction(event -> datePicker.setValue(LocalDate.now()));
        syncButton = new Button("Sync Log Now");
        syncButton.getStyleClass().add("primary-btn");
        syncButton.setOnAction(event -> syncAction.run());
        loadButtons.addAll(List.of(previousDay, nextDay, today, syncButton));

        HBox toolbar = new HBox(9,
                new Label("Execution date"), previousDay, datePicker, nextDay, today, syncButton);
        toolbar.setAlignment(Pos.CENTER_LEFT);

        countLabel = new Label("0 commands");
        countLabel.getStyleClass().add("muted-caption");
        table = buildTable();
        VBox tablePane = new VBox(7, countLabel, table);
        VBox.setVgrow(table, Priority.ALWAYS);

        VBox inspector = buildInspector();
        SplitPane center = new SplitPane(tablePane, inspector);
        center.setOrientation(Orientation.HORIZONTAL);
        center.setDividerPositions(0.66);
        VBox.setVgrow(center, Priority.ALWAYS);

        view.getChildren().addAll(heading, toolbar, center);
    }

    private TableView<CommandRecord> buildTable() {
        TableView<CommandRecord> commandTable = new TableView<>(displayedRows);
        commandTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        Label emptyState = new Label("No execution records for this date.");
        emptyState.getStyleClass().add("empty-state");
        commandTable.setPlaceholder(emptyState);

        TableColumn<CommandRecord, String> id = new TableColumn<>("#");
        id.setMaxWidth(65);
        id.setCellValueFactory(cell ->
                new javafx.beans.property.SimpleStringProperty(Long.toString(cell.getValue().getId())));

        TableColumn<CommandRecord, String> time = new TableColumn<>("TIME");
        time.setMaxWidth(100);
        time.setCellValueFactory(cell ->
                new javafx.beans.property.SimpleStringProperty(cell.getValue().getTimeOfDayFormatted()));

        TableColumn<CommandRecord, String> period = new TableColumn<>("PERIOD");
        period.setMaxWidth(105);
        period.setCellValueFactory(cell ->
                new javafx.beans.property.SimpleStringProperty(cell.getValue().getDayPeriod()));

        TableColumn<CommandRecord, String> command = new TableColumn<>("COMMAND");
        command.setMinWidth(250);
        command.setCellValueFactory(cell ->
                new javafx.beans.property.SimpleStringProperty(cell.getValue().getCommandText()));
        command.setCellFactory(column -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.replace('\n', ' '));
                if (!empty && item != null && !getStyleClass().contains("mono-cell")) {
                    getStyleClass().add("mono-cell");
                } else {
                    getStyleClass().remove("mono-cell");
                }
            }
        });

        TableColumn<CommandRecord, String> directory = new TableColumn<>("WORKING DIRECTORY");
        directory.setMinWidth(180);
        directory.setCellValueFactory(cell ->
                new javafx.beans.property.SimpleStringProperty(cell.getValue().getWorkingDir()));

        TableColumn<CommandRecord, Void> action = new TableColumn<>("ACTION");
        action.setMinWidth(145);
        action.setMaxWidth(155);
        action.setCellFactory(column -> new TableCell<>() {
            private final Button copyButton = new Button("Copy");
            private final Button deleteButton = new Button("Delete");
            private final HBox actions = new HBox(4, copyButton, deleteButton);

            {
                copyButton.setOnAction(event -> {
                    CommandRecord record = currentRecord();
                    if (record != null) {
                        copyCommand(record.getCommandText());
                    }
                });
                deleteButton.setOnAction(event -> {
                    CommandRecord record = currentRecord();
                    if (record != null) {
                        deleteRecord(record);
                    }
                });
            }

            private CommandRecord currentRecord() {
                int rowIndex = getIndex();
                if (rowIndex < 0 || rowIndex >= getTableView().getItems().size()) {
                    return null;
                }
                return getTableView().getItems().get(rowIndex);
            }

            @Override
            protected void updateItem(Void item, boolean empty) {
                super.updateItem(item, empty);
                setGraphic(empty ? null : actions);
            }
        });

        commandTable.getColumns().addAll(id, time, period, command, directory, action);
        commandTable.getSelectionModel().selectedItemProperty().addListener(
                (observable, oldRecord, newRecord) -> showInspector(newRecord));
        return commandTable;
    }

    private VBox buildInspector() {
        VBox inspector = new VBox(9);
        inspector.setPadding(new Insets(12));
        inspector.getStyleClass().add("inspector-pane");

        Label title = new Label("COMMAND INSPECTOR");
        title.getStyleClass().add("section-heading");
        idValue = new Label("—");
        timestampValue = new Label("—");
        periodValue = new Label("—");
        directoryValue = new Label("—");
        directoryValue.setWrapText(true);
        commandArea = new TextArea();
        commandArea.setEditable(false);
        commandArea.setWrapText(true);
        commandArea.setPrefRowCount(5);
        commandArea.getStyleClass().add("mono-area");
        Button copyButton = new Button("Copy Command");
        copyButton.setOnAction(event -> {
            CommandRecord selected = table.getSelectionModel().getSelectedItem();
            if (selected != null) {
                copyCommand(selected.getCommandText());
            }
        });

        inspector.getChildren().addAll(
                title,
                labeledValue("SQLite ID", idValue),
                labeledValue("EXECUTED AT", timestampValue),
                labeledValue("PERIOD", periodValue),
                labeledValue("WORKING DIRECTORY", directoryValue),
                labeledValue("FULL COMMAND", commandArea),
                copyButton);
        return inspector;
    }

    private VBox labeledValue(String title, javafx.scene.Node value) {
        Label label = new Label(title);
        label.getStyleClass().add("field-label");
        return new VBox(3, label, value);
    }

    private void reload(LocalDate requestedDate) {
        if (requestedDate == null || loading) {
            return;
        }
        loading = true;
        setControlsDisabled(true);
        statusUpdater.accept("Loading execution records...");
        long selectedId = selectedRecordId();

        Task<List<EnrichedRecord>> task = new Task<>() {
            @Override
            protected List<EnrichedRecord> call() {
                List<EnrichedRecord> enriched = new ArrayList<>();
                for (CommandRecord record : repository.findByDateAscending(requestedDate)) {
                    CommandEntry entry = historyAdapter.buildEntryFromCommand(record.getCommandText());
                    enriched.add(new EnrichedRecord(record, entry, formatExecutionNote(record)));
                }
                return enriched;
            }
        };
        task.setOnSucceeded(event -> finishLoad(requestedDate, selectedId, task.getValue()));
        task.setOnFailed(event -> {
            loading = false;
            setControlsDisabled(false);
            String message = task.getException() == null
                    ? "Could not load execution records." : task.getException().getMessage();
            statusUpdater.accept("Execution-log load failed.");
            showError(message);
            if (refreshPending) {
                refreshPending = false;
                reload(datePicker.getValue());
            } else if (statusAfterRefresh != null) {
                statusUpdater.accept(statusAfterRefresh);
                statusAfterRefresh = null;
            }
        });
        Thread worker = new Thread(task, "execution-log-load");
        worker.setDaemon(true);
        worker.start();
    }

    private void finishLoad(LocalDate requestedDate, long selectedId, List<EnrichedRecord> records) {
        try {
            int catalogUpdates = 0;
            for (EnrichedRecord record : records) {
                if (store.addExecutionOccurrence(
                        record.record().getId(), record.entry(), record.executionNote())) {
                    catalogUpdates++;
                }
            }

            List<CommandRecord> commandRecords = new ArrayList<>();
            for (EnrichedRecord record : records) {
                commandRecords.add(record.record());
            }
            mergeRows(requestedDate, commandRecords, selectedId);
            statusUpdater.accept("Showing " + displayedRows.size() + " record(s) for "
                    + requestedDate + "; " + catalogUpdates + " new catalog "
                    + (catalogUpdates == 1 ? "entry" : "entries") + " created.");
        } catch (RuntimeException exception) {
            showError(exception.getMessage());
            statusUpdater.accept("Some execution records could not be added to the catalog.");
        } finally {
            loading = false;
            setControlsDisabled(false);
            if (refreshPending) {
                refreshPending = false;
                reload(datePicker.getValue());
            } else if (statusAfterRefresh != null) {
                statusUpdater.accept(statusAfterRefresh);
                statusAfterRefresh = null;
            }
        }
    }

    private void mergeRows(LocalDate requestedDate, List<CommandRecord> newRows, long selectedId) {
        boolean sameDate = requestedDate.equals(displayedDate);
        if (!sameDate) {
            displayedRows.clear();
            displayedRows.addAll(newRows);
            displayedDate = requestedDate;
        } else {
            Comparator<CommandRecord> order = Comparator
                    .comparing(CommandRecord::getExecutedAt)
                    .thenComparingLong(CommandRecord::getId);
            for (CommandRecord row : newRows) {
                if (indexOfRecord(row.getId()) >= 0) {
                    continue;
                }
                int insertionIndex = Collections.binarySearch(displayedRows, row, order);
                if (insertionIndex < 0) {
                    insertionIndex = -insertionIndex - 1;
                }
                displayedRows.add(insertionIndex, row);
            }
        }

        updateCountLabel(requestedDate);
        if (selectedId >= 0) {
            int selectedIndex = indexOfRecord(selectedId);
            if (selectedIndex >= 0) {
                table.getSelectionModel().select(selectedIndex);
                table.scrollTo(selectedIndex);
            }
        }
    }

    private int indexOfRecord(long recordId) {
        for (int i = 0; i < displayedRows.size(); i++) {
            if (displayedRows.get(i).getId() == recordId) {
                return i;
            }
        }
        return -1;
    }

    private void deleteRecord(CommandRecord record) {
        Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
        confirmation.setTitle("Delete execution record");
        confirmation.setHeaderText(null);
        confirmation.setContentText("Delete execution record #" + record.getId() + "?\n\n"
                + record.getCommandText());
        if (view.getScene() != null) {
            confirmation.initOwner(view.getScene().getWindow());
        }
        if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
            return;
        }

        try {
            if (!repository.deleteById(record.getId())) {
                statusUpdater.accept("Execution record #" + record.getId() + " was not found.");
                return;
            }
        } catch (RuntimeException exception) {
            statusUpdater.accept("Could not delete execution record #" + record.getId() + ".");
            showError(exception.getMessage());
            return;
        }

        long selectedId = selectedRecordId();
        table.getSelectionModel().clearSelection();
        int rowIndex = indexOfRecord(record.getId());
        if (rowIndex >= 0) {
            displayedRows.remove(rowIndex);
        }
        updateCountLabel(datePicker.getValue());

        if (selectedId == record.getId()) {
            showInspector(null);
        } else if (selectedId >= 0) {
            int selectedIndex = indexOfRecord(selectedId);
            if (selectedIndex >= 0) {
                table.getSelectionModel().select(selectedIndex);
            }
        }
        statusUpdater.accept("Deleted execution record #" + record.getId() + ".");
    }

    private void updateCountLabel(LocalDate date) {
        countLabel.setText(displayedRows.size() + " execution record(s) on " + date);
    }

    private long selectedRecordId() {
        if (table == null) {
            return -1;
        }
        CommandRecord selected = table.getSelectionModel().getSelectedItem();
        return selected == null ? -1 : selected.getId();
    }

    private void setControlsDisabled(boolean disabled) {
        datePicker.setDisable(disabled);
        for (Button button : loadButtons) {
            button.setDisable(disabled || button == syncButton && syncDisabled);
        }
    }

    private void showInspector(CommandRecord record) {
        if (record == null) {
            idValue.setText("—");
            timestampValue.setText("—");
            periodValue.setText("—");
            directoryValue.setText("—");
            commandArea.clear();
            return;
        }
        idValue.setText("#" + record.getId());
        timestampValue.setText(record.getExecutedAt());
        periodValue.setText(record.getLogDate() + " · " + record.getDayPeriod());
        directoryValue.setText(record.getWorkingDir() == null ? "" : record.getWorkingDir());
        commandArea.setText(record.getCommandText());
    }

    private void copyCommand(String command) {
        ClipboardContent content = new ClipboardContent();
        content.putString(command);
        Clipboard.getSystemClipboard().setContent(content);
        statusUpdater.accept("Copied command to clipboard.");
    }

    public static String formatExecutionNote(CommandRecord record) {
        String note = "Execution: " + record.getLogDate() + " " + record.getTimeOfDayFormatted()
                + " · " + record.getDayPeriod();
        if (record.getWorkingDir() != null && !record.getWorkingDir().isBlank()) {
            note += " · Working directory: " + record.getWorkingDir();
        }
        return note;
    }

    private void showError(String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle("Execution log");
        alert.setHeaderText(null);
        alert.setContentText(message == null ? "An error occurred while loading the log." : message);
        if (view.getScene() != null) {
            alert.initOwner(view.getScene().getWindow());
        }
        alert.showAndWait();
    }
}
