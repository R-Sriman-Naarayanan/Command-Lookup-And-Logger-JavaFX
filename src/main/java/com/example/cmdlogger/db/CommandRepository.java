package com.example.cmdlogger.db;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

public class CommandRepository {
    private final String jdbcUrl;

    public CommandRepository(Path dbPath) {
        try {
            Path parent = dbPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (java.io.IOException | SecurityException e) {
            throw new RuntimeException("Failed to create SQLite directory: " + dbPath, e);
        }
        this.jdbcUrl = "jdbc:sqlite:" + dbPath.toAbsolutePath();
        initializeSchema();
    }

    private Connection getConnection() throws SQLException {
        Connection conn = DriverManager.getConnection(jdbcUrl);
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL;");
            st.execute("PRAGMA synchronous=NORMAL;");
            st.execute("PRAGMA busy_timeout=5000;");
        }
        return conn;
    }

    private void initializeSchema() {
        String createTableSql = """
                CREATE TABLE IF NOT EXISTS commands (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    command_text TEXT NOT NULL,
                    executed_at TEXT NOT NULL,
                    log_date TEXT NOT NULL,
                    working_dir TEXT,
                    UNIQUE(command_text, executed_at)
                );
                """;
        String createDateIndexSql = """
                CREATE INDEX IF NOT EXISTS idx_commands_log_date_time
                ON commands (log_date, executed_at ASC, id ASC);
                """;

        try (Connection conn = getConnection(); Statement st = conn.createStatement()) {
            st.execute(createTableSql);
            st.execute(createDateIndexSql);
        } catch (SQLException e) {
            throw new RuntimeException("Failed to initialize SQLite schema", e);
        }
    }

    /**
     * Inserts a single successfully executed command if not already present.
     * Derives local log_date from the command's local timestamp offset so midnight/timezone
     * boundaries match the user's local calendar day.
     */
    public boolean insertIfAbsent(String commandText, String executedAt, String explicitLogDate, String workingDir) {
        if (commandText == null || commandText.isBlank() || executedAt == null || executedAt.isBlank()) {
            return false;
        }

        String resolvedLogDate = resolveLocalDate(executedAt, explicitLogDate);
        String sql = """
                INSERT OR IGNORE INTO commands (command_text, executed_at, log_date, working_dir)
                VALUES (?, ?, ?, ?);
                """;

        try (Connection conn = getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, commandText);
            ps.setString(2, executedAt);
            ps.setString(3, resolvedLogDate);
            ps.setString(4, workingDir);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to insert command into SQLite", e);
        }
    }

    /**
     * Returns all commands for the selected date ordered strictly ascending from morning to night.
     */
    public List<CommandRecord> findByDateAscending(LocalDate date) {
        String dateStr = date.toString(); // YYYY-MM-DD
        String sql = """
                SELECT id, command_text, executed_at, log_date, working_dir
                FROM commands
                WHERE log_date = ?
                ORDER BY executed_at ASC, id ASC;
                """;

        List<CommandRecord> results = new ArrayList<>();
        try (Connection conn = getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, dateStr);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(new CommandRecord(
                            rs.getLong("id"),
                            rs.getString("command_text"),
                            rs.getString("executed_at"),
                            rs.getString("log_date"),
                            rs.getString("working_dir")
                    ));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to query commands for date " + dateStr, e);
        }
        return results;
    }

    public List<CommandRecord> findAllAscending() {
        String sql = """
                SELECT id, command_text, executed_at, log_date, working_dir
                FROM commands
                ORDER BY executed_at ASC, id ASC;
                """;
        List<CommandRecord> results = new ArrayList<>();
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                results.add(new CommandRecord(
                        rs.getLong("id"),
                        rs.getString("command_text"),
                        rs.getString("executed_at"),
                        rs.getString("log_date"),
                        rs.getString("working_dir")
                ));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to query all command history records", e);
        }
        return results;
    }

    public boolean deleteById(long id) {
        String sql = "DELETE FROM commands WHERE id = ?";
        try (Connection conn = getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to delete command record " + id + " from SQLite", e);
        }
    }

    public int countByDate(LocalDate date) {
        String sql = "SELECT COUNT(*) FROM commands WHERE log_date = ?;";
        try (Connection conn = getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, date.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to count commands", e);
        }
    }

    private String resolveLocalDate(String executedAt, String explicitLogDate) {
        try {
            OffsetDateTime odt = OffsetDateTime.parse(executedAt);
            return odt.atZoneSameInstant(ZoneId.systemDefault()).toLocalDate().toString();
        } catch (Exception ignored) {
            if (explicitLogDate != null && !explicitLogDate.isBlank()) {
                return explicitLogDate.trim();
            }
            return executedAt.length() >= 10 ? executedAt.substring(0, 10) : LocalDate.now().toString();
        }
    }
}
