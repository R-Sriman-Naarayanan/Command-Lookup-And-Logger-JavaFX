package com.example.cmdlogger;

import java.nio.file.Path;

import com.example.cmdlogger.cli.LogIngestorCli;
import com.example.cmdlogger.catalog.BashHistoryAdapter;
import com.example.cmdlogger.catalog.CommandEntryRepository;
import com.example.cmdlogger.catalog.CommandStore;
import com.example.cmdlogger.db.CommandRepository;
import com.example.cmdlogger.log.CommandLogSyncService;
import com.example.cmdlogger.ui.MainController;

import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.stage.Stage;

public class MainApp extends Application {

    public static Path defaultDataDir() {
        String home = System.getProperty("user.home");
        return Path.of(home, ".local", "share", "cmdlogger");
    }

    public static Path defaultLogPath() {
        return defaultDataDir().resolve("commands.log");
    }

    public static Path defaultDbPath() {
        return defaultDataDir().resolve("commands.db");
    }

    @Override
    public void start(Stage stage) {
        Path logPath = Path.of(System.getProperty("cmdlogger.log", defaultLogPath().toString()));
        Path dbPath = Path.of(System.getProperty("cmdlogger.db", defaultDbPath().toString()));

        CommandRepository repository = new CommandRepository(dbPath);
        CommandLogSyncService syncService = new CommandLogSyncService(repository);

        // Sync existing log lines into SQLite on startup
        syncService.syncLogFile(logPath);

        CommandStore store = CommandStore.getInstance();
        store.initialize(new CommandEntryRepository(dbPath));
        Path historyPath = Path.of(System.getProperty("user.home"), ".bash_history");
        MainController controller = new MainController(store, new BashHistoryAdapter(), historyPath,
                repository, syncService, logPath);
        Scene scene = new Scene(controller.createRoot(), 1160, 760);
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.R, KeyCombination.CONTROL_DOWN),
                controller::syncAll);

        var cssUrl = MainApp.class.getResource("/com/example/cmdlogger/styles.css");
        if (cssUrl != null) {
            scene.getStylesheets().add(cssUrl.toExternalForm());
        }

        stage.setTitle("Command & Workflow Lookup");
        stage.setMinWidth(800);
        stage.setMinHeight(600);
        stage.setScene(scene);
        stage.show();
    }

    public static void main(String[] args) {
        if (LogIngestorCli.handleCliArgs(args, defaultLogPath(), defaultDbPath())) {
            return;
        }
        launch(args);
    }
}
