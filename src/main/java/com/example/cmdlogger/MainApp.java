package com.example.cmdlogger;

import java.nio.file.Path;

import com.example.cmdlogger.cli.LogIngestorCli;
import com.example.cmdlogger.db.CommandRepository;
import com.example.cmdlogger.log.CommandLogSyncService;
import com.example.cmdlogger.ui.MainController;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.stage.Stage;
import javafx.util.Duration;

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

        MainController controller = new MainController(repository, syncService, logPath, dbPath);
        Scene scene = new Scene(controller.createRoot(), 1160, 760);

        var cssUrl = MainApp.class.getResource("/com/example/cmdlogger/styles.css");
        if (cssUrl != null) {
            scene.getStylesheets().add(cssUrl.toExternalForm());
        }

        stage.setTitle("Linux Command History Logger — SQLite Viewer");
        stage.setMinWidth(900);
        stage.setMinHeight(600);
        stage.setScene(scene);
        stage.show();

        Timeline liveRefresh = new Timeline(new KeyFrame(Duration.seconds(1), event -> controller.refreshSelectedDate()));
        liveRefresh.setCycleCount(Timeline.INDEFINITE);
        liveRefresh.play();
        stage.setOnCloseRequest(event -> liveRefresh.stop());
    }

    public static void main(String[] args) {
        if (LogIngestorCli.handleCliArgs(args, defaultLogPath(), defaultDbPath())) {
            return;
        }
        launch(args);
    }
}
