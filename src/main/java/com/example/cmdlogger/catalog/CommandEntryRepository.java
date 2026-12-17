package com.example.cmdlogger.catalog;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * SQLite persistence for the reusable command catalog. Execution log rows
 * remain in the existing commands table and are not changed by this class.
 */
public class CommandEntryRepository {
    private final String jdbcUrl;

    public CommandEntryRepository(Path dbPath) {
        try {
            Path parent = dbPath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (java.io.IOException | SecurityException e) {
            throw new IllegalStateException("Could not create database directory for " + dbPath, e);
        }
        jdbcUrl = "jdbc:sqlite:" + dbPath.toAbsolutePath();
        initializeSchema();
    }

    private Connection openConnection() throws SQLException {
        Connection connection = DriverManager.getConnection(jdbcUrl);
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout=5000");
        }
        return connection;
    }

    private void initializeSchema() {
        String sql = """
                CREATE TABLE IF NOT EXISTS command_entries (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    entry_type TEXT NOT NULL CHECK (entry_type IN ('GIT', 'BASH')),
                    title TEXT NOT NULL,
                    command_text TEXT NOT NULL,
                    normalized_key TEXT NOT NULL UNIQUE,
                    subcategory TEXT NOT NULL,
                    base_command TEXT NOT NULL,
                    description TEXT NOT NULL,
                    flag_details TEXT NOT NULL,
                    notes TEXT NOT NULL,
                    history_count INTEGER NOT NULL DEFAULT 0,
                    app_usage_count INTEGER NOT NULL DEFAULT 0,
                    last_accessed_seq INTEGER NOT NULL DEFAULT 0,
                    addition_seq INTEGER NOT NULL UNIQUE
                )
                """;
        try (Connection connection = openConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS imported_execution_records (
                        execution_record_id INTEGER PRIMARY KEY,
                        entry_id INTEGER NOT NULL
                    )
                    """);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not initialize the command catalog table.", e);
        }
    }

    public List<CommandEntry> findAll() {
        String sql = """
                SELECT id, entry_type, title, command_text, normalized_key, subcategory,
                       base_command, description, flag_details, notes, history_count,
                       app_usage_count, last_accessed_seq, addition_seq
                FROM command_entries
                ORDER BY addition_seq DESC, last_accessed_seq DESC
                """;
        List<CommandEntry> entries = new ArrayList<>();
        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet results = statement.executeQuery()) {
            while (results.next()) {
                entries.add(CommandFactory.restore(
                        results.getLong("id"),
                        results.getString("entry_type"),
                        results.getString("title"),
                        results.getString("command_text"),
                        results.getString("normalized_key"),
                        results.getString("subcategory"),
                        results.getString("base_command"),
                        results.getString("description"),
                        results.getString("flag_details"),
                        results.getString("notes"),
                        results.getInt("history_count"),
                        results.getInt("app_usage_count"),
                        results.getLong("last_accessed_seq"),
                        results.getLong("addition_seq")
                ));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not load command entries from SQLite.", e);
        }
        return entries;
    }

    public void save(CommandEntry entry) {
        if (entry.getId() == 0) {
            insert(entry);
        } else {
            update(entry);
        }
    }

    public Set<Long> findImportedExecutionRecordIds() {
        String sql = "SELECT execution_record_id FROM imported_execution_records";
        Set<Long> recordIds = new HashSet<>();
        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet results = statement.executeQuery()) {
            while (results.next()) {
                recordIds.add(results.getLong(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not load imported execution record IDs.", e);
        }
        return recordIds;
    }

    /**
     * Saves one log occurrence and its import marker in a single transaction.
     * The marker prevents a date refresh or app restart from counting it twice.
     */
    public boolean saveExecutionOccurrence(CommandEntry entry, long executionRecordId) {
        String existsSql = "SELECT 1 FROM imported_execution_records WHERE execution_record_id = ?";
        String markerSql = """
                INSERT INTO imported_execution_records (execution_record_id, entry_id)
                VALUES (?, ?)
                """;
        try (Connection connection = openConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement exists = connection.prepareStatement(existsSql)) {
                    exists.setLong(1, executionRecordId);
                    try (ResultSet result = exists.executeQuery()) {
                        if (result.next()) {
                            connection.rollback();
                            return false;
                        }
                    }
                }

                if (entry.getId() == 0) {
                    insert(connection, entry);
                } else {
                    update(connection, entry);
                }
                try (PreparedStatement marker = connection.prepareStatement(markerSql)) {
                    marker.setLong(1, executionRecordId);
                    marker.setLong(2, entry.getId());
                    marker.executeUpdate();
                }
                connection.commit();
                return true;
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not save an execution-log catalog entry.", e);
        }
    }

    public void delete(CommandEntry entry) {
        String sql = "DELETE FROM command_entries WHERE id = ?";
        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, entry.getId());
            statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Could not delete command entry from SQLite.", e);
        }
    }

    private void insert(CommandEntry entry) {
        try (Connection connection = openConnection()) {
            insert(connection, entry);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not save command entry. The command may already exist.", e);
        }
    }

    private void insert(Connection connection, CommandEntry entry) throws SQLException {
        String sql = """
                INSERT INTO command_entries (
                    entry_type, title, command_text, normalized_key, subcategory,
                    base_command, description, flag_details, notes, history_count,
                    app_usage_count, last_accessed_seq, addition_seq
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bindEntry(statement, entry);
            statement.executeUpdate();
            try (Statement idQuery = connection.createStatement();
                 ResultSet result = idQuery.executeQuery("SELECT last_insert_rowid()")) {
                if (result.next()) {
                    entry.setId(result.getLong(1));
                }
            }
        }
    }

    private void update(CommandEntry entry) {
        try (Connection connection = openConnection()) {
            update(connection, entry);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not update command entry. The command may already exist.", e);
        }
    }

    private void update(Connection connection, CommandEntry entry) throws SQLException {
        String sql = """
                UPDATE command_entries SET
                    entry_type = ?, title = ?, command_text = ?, normalized_key = ?,
                    subcategory = ?, base_command = ?, description = ?, flag_details = ?,
                    notes = ?, history_count = ?, app_usage_count = ?,
                    last_accessed_seq = ?, addition_seq = ?
                WHERE id = ?
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bindEntry(statement, entry);
            statement.setLong(14, entry.getId());
            statement.executeUpdate();
        }
    }

    private void bindEntry(PreparedStatement statement, CommandEntry entry) throws SQLException {
        statement.setString(1, entry.getEntryType());
        statement.setString(2, entry.getTitle());
        statement.setString(3, entry.getCommandText());
        statement.setString(4, entry.getNormalizedKey());
        statement.setString(5, entry.getSubcategory());
        statement.setString(6, entry.getBaseCommand());
        statement.setString(7, entry.getDescription());
        statement.setString(8, entry.getFlagDetails());
        statement.setString(9, entry.getNotes());
        statement.setInt(10, entry.getHistoryCount());
        statement.setInt(11, entry.getAppUsageCount());
        statement.setLong(12, entry.getLastAccessedSeq());
        statement.setLong(13, entry.getAdditionSequence());
    }
}
