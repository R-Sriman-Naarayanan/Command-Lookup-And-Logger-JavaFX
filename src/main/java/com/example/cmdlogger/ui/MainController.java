package com.example.cmdlogger.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;

import com.example.cmdlogger.db.CommandRecord;
import com.example.cmdlogger.db.CommandRepository;
import com.example.cmdlogger.log.CommandLogSyncService;

import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

public class MainController {
    private final CommandRepository repository;
    private final CommandLogSyncService syncService;
    private final Path logPath;
    private final Path dbPath;

    private final ObservableList<CommandRecord> masterCommands = FXCollections.observableArrayList();
    private final FilteredList<CommandRecord> filteredCommands = new FilteredList<>(masterCommands, p -> true);

    private DatePicker datePicker;
    private TextField searchField;
    private TableView<CommandRecord> commandTable;
    private Label statusCountLabel;
    private Label statusSourceLabel;

    // Inspector pane controls
    private Label inspectorIdBadge;
    private Label inspectorTimestampValue;
    private Label inspectorCwdValue;
    private Label inspectorDatePeriodValue;
    private TextArea inspectorCommandArea;
    private TextField inspectorRawLogField;
    private Label copyFeedbackLabel;

    public MainController(CommandRepository repository,
                          CommandLogSyncService syncService,
                          Path logPath,
                          Path dbPath) {
        this.repository = repository;
        this.syncService = syncService;
        this.logPath = logPath;
        this.dbPath = dbPath;
    }

    public Parent createRoot() {
        BorderPane root = new BorderPane();
        root.getStyleClass().add("app-root");

        VBox topSection = new VBox(8);
        topSection.setPadding(new Insets(12, 16, 10, 16));
        topSection.getStyleClass().add("top-bar");
        topSection.getChildren().addAll(buildHeaderBar(), buildFilterToolbar());
        root.setTop(topSection);

        SplitPane centerSplit = new SplitPane();
        centerSplit.setOrientation(Orientation.VERTICAL);
        centerSplit.setDividerPositions(0.62);
        centerSplit.getItems().addAll(buildTablePane(), buildInspectorPane());
        root.setCenter(centerSplit);

        root.setBottom(buildStatusBar());

        loadCommandsForDate(datePicker.getValue());
        return root;
    }

    private HBox buildHeaderBar() {
        HBox header = new HBox(10);
        header.setAlignment(Pos.CENTER_LEFT);

        Label title = new Label("Linux Command History Logger");
        title.getStyleClass().add("app-title");

        Label badge = new Label("Exit Status 0 Only · Morning → Night");
        badge.getStyleClass().add("exit-badge");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Label pathHint = new Label("DB: " + dbPath.getFileName());
        pathHint.getStyleClass().add("muted-caption");

        header.getChildren().addAll(title, badge, spacer, pathHint);
        return header;
    }

    private HBox buildFilterToolbar() {
        HBox bar = new HBox(10);
        bar.setAlignment(Pos.CENTER_LEFT);

        Label dateLabel = new Label("EXECUTION DATE");
        dateLabel.getStyleClass().add("field-label");

        Button prevDayBtn = new Button("<");
        prevDayBtn.setTooltip(new javafx.scene.control.Tooltip("Previous day"));
        prevDayBtn.setOnAction(e -> datePicker.setValue(datePicker.getValue().minusDays(1)));

        datePicker = new DatePicker(LocalDate.now());
        datePicker.setPrefWidth(150);
        datePicker.valueProperty().addListener((obs, oldDate, newDate) -> {
            if (newDate != null) {
                loadCommandsForDate(newDate);
            }
        });

        Button nextDayBtn = new Button(">");
        nextDayBtn.setTooltip(new javafx.scene.control.Tooltip("Next day"));
        nextDayBtn.setOnAction(e -> datePicker.setValue(datePicker.getValue().plusDays(1)));

        Button todayBtn = new Button("Today");
        todayBtn.setOnAction(e -> datePicker.setValue(LocalDate.now()));

        Label orderHint = new Label("↓ Morning → Night (ASC)");
        orderHint.getStyleClass().add("muted-caption");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        searchField = new TextField();
        searchField.setPromptText("Filter commands or working directory...");
        searchField.setPrefWidth(270);
        searchField.textProperty().addListener((obs, oldVal, newVal) -> applySearchFilter(newVal));

        Button syncBtn = new Button("Sync Log File");
        syncBtn.getStyleClass().add("primary-btn");
        syncBtn.setOnAction(e -> {
            CommandLogSyncService.SyncSummary summary = syncService.syncLogFile(logPath);
            loadCommandsForDate(datePicker.getValue());
            statusSourceLabel.setText(String.format(
                    "Synced %s (+%d new, %d dup/skipped)",
                    logPath.getFileName(), summary.newlyInserted(), summary.skippedOrDuplicate()
            ));
        });

        bar.getChildren().addAll(
                dateLabel, prevDayBtn, datePicker, nextDayBtn, todayBtn, orderHint,
                spacer, searchField, syncBtn
        );
        return bar;
    }

    private VBox buildTablePane() {
        VBox box = new VBox(6);
        box.setPadding(new Insets(10, 16, 10, 16));

        commandTable = new TableView<>(filteredCommands);
        commandTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);

        Label emptyLabel = new Label("No successfully executed (exit 0) commands recorded for this date.");
        emptyLabel.getStyleClass().add("empty-state");
        commandTable.setPlaceholder(emptyLabel);

        TableColumn<CommandRecord, String> seqCol = new TableColumn<>("#");
        seqCol.setMaxWidth(60);
        seqCol.setMinWidth(45);
        seqCol.setCellValueFactory(cell -> new SimpleStringProperty(String.valueOf(cell.getValue().getId())));

        TableColumn<CommandRecord, String> timeCol = new TableColumn<>("TIME (24H)");
        timeCol.setMaxWidth(115);
        timeCol.setMinWidth(100);
        timeCol.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().getTimeOfDayFormatted()));

        TableColumn<CommandRecord, String> periodCol = new TableColumn<>("PERIOD");
        periodCol.setMaxWidth(110);
        periodCol.setMinWidth(95);
        periodCol.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().getDayPeriod()));

        TableColumn<CommandRecord, String> cmdCol = new TableColumn<>("EXECUTED COMMAND (EXIT 0)");
        cmdCol.setMinWidth(320);
        cmdCol.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().getCommandText()));
        cmdCol.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    getStyleClass().remove("mono-cell");
                } else {
                    setText(item.replace('\n', ' '));
                    if (!getStyleClass().contains("mono-cell")) {
                        getStyleClass().add("mono-cell");
                    }
                }
            }
        });

        TableColumn<CommandRecord, String> cwdCol = new TableColumn<>("WORKING DIRECTORY");
        cwdCol.setMinWidth(200);
        cwdCol.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().getWorkingDir()));

        TableColumn<CommandRecord, Void> actionCol = new TableColumn<>("ACTION");
        actionCol.setMaxWidth(90);
        actionCol.setMinWidth(80);
        actionCol.setCellFactory(col -> new TableCell<>() {
            private final Button copyBtn = new Button("Copy");

            {
                copyBtn.setOnAction(e -> {
                    CommandRecord row = getTableView().getItems().get(getIndex());
                    copyToClipboard(row.getCommandText());
                });
            }

            @Override
            protected void updateItem(Void item, boolean empty) {
                super.updateItem(item, empty);
                setGraphic(empty ? null : copyBtn);
            }
        });

        commandTable.getColumns().addAll(seqCol, timeCol, periodCol, cmdCol, cwdCol, actionCol);
        commandTable.getSelectionModel().selectedItemProperty().addListener((obs, oldSel, newSel) -> updateInspector(newSel));

        VBox.setVgrow(commandTable, Priority.ALWAYS);
        box.getChildren().add(commandTable);
        return box;
    }

    private VBox buildInspectorPane() {
        VBox pane = new VBox(10);
        pane.setPadding(new Insets(12, 16, 12, 16));
        pane.getStyleClass().add("inspector-pane");

        HBox topRow = new HBox(10);
        topRow.setAlignment(Pos.CENTER_LEFT);

        Label title = new Label("DETAILED COMMAND INSPECTOR");
        title.getStyleClass().add("section-heading");

        inspectorIdBadge = new Label("SQLite ID: —");
        inspectorIdBadge.getStyleClass().add("meta-pill");

        Label exitPill = new Label("EXIT_CODE=0");
        exitPill.getStyleClass().add("exit-badge");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        copyFeedbackLabel = new Label("");
        copyFeedbackLabel.getStyleClass().add("copy-feedback");

        Button copySelectedBtn = new Button("Copy Command");
        copySelectedBtn.setOnAction(e -> {
            CommandRecord selected = commandTable.getSelectionModel().getSelectedItem();
            if (selected != null) {
                copyToClipboard(selected.getCommandText());
            }
        });

        topRow.getChildren().addAll(title, inspectorIdBadge, exitPill, spacer, copyFeedbackLabel, copySelectedBtn);

        GridPane metaGrid = new GridPane();
        metaGrid.setHgap(16);
        metaGrid.setVgap(4);

        Label tsHeader = new Label("ISO-8601 TIMESTAMP");
        tsHeader.getStyleClass().add("field-label");
        Label cwdHeader = new Label("WORKING DIRECTORY ($PWD)");
        cwdHeader.getStyleClass().add("field-label");
        Label dateHeader = new Label("LOG DATE & PERIOD");
        dateHeader.getStyleClass().add("field-label");

        inspectorTimestampValue = new Label("—");
        inspectorTimestampValue.getStyleClass().add("mono-label");
        inspectorCwdValue = new Label("—");
        inspectorCwdValue.getStyleClass().add("mono-label");
        inspectorDatePeriodValue = new Label("—");
        inspectorDatePeriodValue.getStyleClass().add("mono-label");

        metaGrid.add(tsHeader, 0, 0);
        metaGrid.add(cwdHeader, 1, 0);
        metaGrid.add(dateHeader, 2, 0);
        metaGrid.add(inspectorTimestampValue, 0, 1);
        metaGrid.add(inspectorCwdValue, 1, 1);
        metaGrid.add(inspectorDatePeriodValue, 2, 1);

        inspectorCommandArea = new TextArea();
        inspectorCommandArea.setEditable(false);
        inspectorCommandArea.setWrapText(true);
        inspectorCommandArea.setPrefRowCount(2);
        inspectorCommandArea.getStyleClass().add("mono-area");
        inspectorCommandArea.setPromptText("Select a command row above to inspect full details.");

        inspectorRawLogField = new TextField();
        inspectorRawLogField.setEditable(false);
        inspectorRawLogField.getStyleClass().add("mono-field");
        inspectorRawLogField.setPromptText("Raw encoded entry in commands.log");

        pane.getChildren().addAll(topRow, metaGrid, inspectorCommandArea, inspectorRawLogField);
        return pane;
    }

    private HBox buildStatusBar() {
        HBox status = new HBox(12);
        status.setPadding(new Insets(7, 16, 7, 16));
        status.setAlignment(Pos.CENTER_LEFT);
        status.getStyleClass().add("status-bar");

        statusCountLabel = new Label("0 commands");
        statusSourceLabel = new Label("Log: " + logPath + " · ORDER BY executed_at ASC, id ASC");
        statusSourceLabel.getStyleClass().add("muted-caption");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        status.getChildren().addAll(statusCountLabel, new Separator(Orientation.VERTICAL), spacer, statusSourceLabel);
        return status;
    }

    private void loadCommandsForDate(LocalDate date) {
        List<CommandRecord> rows = repository.findByDateAscending(date);
        masterCommands.setAll(rows);
        applySearchFilter(searchField.getText());

        if (!filteredCommands.isEmpty()) {
            commandTable.getSelectionModel().selectFirst();
        } else {
            updateInspector(null);
        }
        updateCountStatus(date);
    }

    private void applySearchFilter(String query) {
        String needle = (query == null) ? "" : query.trim().toLowerCase();
        if (needle.isEmpty()) {
            filteredCommands.setPredicate(item -> true);
        } else {
            filteredCommands.setPredicate(item ->
                    item.getCommandText().toLowerCase().contains(needle) ||
                    (item.getWorkingDir() != null && item.getWorkingDir().toLowerCase().contains(needle))
            );
        }
        if (datePicker != null && datePicker.getValue() != null) {
            updateCountStatus(datePicker.getValue());
        }
    }

    private void updateCountStatus(LocalDate date) {
        int shown = filteredCommands.size();
        int total = masterCommands.size();
        if (shown == total) {
            statusCountLabel.setText(String.format("Showing %d command%s on %s (Morning → Night)",
                    total, total == 1 ? "" : "s", date));
        } else {
            statusCountLabel.setText(String.format("Showing %d of %d commands on %s (filtered)",
                    shown, total, date));
        }
    }

    private void updateInspector(CommandRecord record) {
        copyFeedbackLabel.setText("");
        if (record == null) {
            inspectorIdBadge.setText("SQLite ID: —");
            inspectorTimestampValue.setText("—");
            inspectorCwdValue.setText("—");
            inspectorDatePeriodValue.setText("—");
            inspectorCommandArea.setText("");
            inspectorRawLogField.setText("");
            return;
        }

        inspectorIdBadge.setText("SQLite ID: #" + record.getId());
        inspectorTimestampValue.setText(record.getExecutedAt());
        inspectorCwdValue.setText(record.getWorkingDir() != null ? record.getWorkingDir() : "");
        inspectorDatePeriodValue.setText(record.getLogDate() + " (" + record.getDayPeriod() + ")");
        inspectorCommandArea.setText(record.getCommandText());

        String b64Cwd = Base64.getEncoder().encodeToString(
                (record.getWorkingDir() != null ? record.getWorkingDir() : "").getBytes(StandardCharsets.UTF_8)
        );
        String b64Cmd = Base64.getEncoder().encodeToString(
                record.getCommandText().getBytes(StandardCharsets.UTF_8)
        );
        inspectorRawLogField.setText(record.getExecutedAt() + "\t0\t" + b64Cwd + "\t" + b64Cmd);
    }

    private void copyToClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
        copyFeedbackLabel.setText("Copied to clipboard");
    }

    public void refreshSelectedDate() {
        if (datePicker != null && datePicker.getValue() != null) {
            syncService.syncLogFile(logPath);
            loadCommandsForDate(datePicker.getValue());
        }
    }
}
