# JavaFX Command History Logger — Technical Documentation

**Document scope:** complete technical architecture, implementation, data model, shell integration, build and runtime behavior, object-oriented design, extension guidance, operational constraints, and known gaps.

**Project:** `javafx-cmd-logger`  
**Artifact/version:** `com.example:javafx-cmd-logger:1.0.0`  
**Primary implementation language:** Java 17  
**Runtime target:** Java/JDK 17 or newer; JavaFX 21.0.4  
**Operating systems:** Windows, WSL, and Linux/Bash

---

## 1. Executive Summary

The application keeps the existing local shell execution log and adds a reusable command catalog. The catalog is searchable, grouped into Git and Bash entries, supports editing and clipboard use, and persists descriptions, flag details, usage counts, and recency in SQLite.

The system has two cooperating subsystems:

1. **Shell capture adapters** record commands in the user's active shell or terminal:
   - Bash/WSL through a Bash `DEBUG` trap and `PROMPT_COMMAND` hook.
   - Command Prompt through Clink and a Lua `onhistory` callback.
   - PowerShell through a custom `prompt` function.
2. **JavaFX desktop viewer and ingester** decode those shell entries, derive a local calendar date, persist deduplicated records in SQLite, and render/query them from the desktop UI.

The application is not an operating-system-wide process monitor. It can only observe commands executed in shells where the appropriate capture adapter has been sourced, loaded, or installed.

---

## 2. System Goals

### 2.1 Functional goals

- Capture command text after a command is entered or accepted by the shell.
- Record the command timestamp and working directory.
- Preserve command text and working-directory text without shell-shell line corruption.
- Maintain a human-readable, shell-independent append log.
- Import log records into SQLite with duplicate protection.
- Maintain the original shell execution log and its SQLite archive.
- Search and browse reusable Bash and Git command entries.
- Edit command details and copy commands to the local clipboard.
- Import local Bash history without reading its timestamp markers.
- Synchronize the execution log at startup or by an explicit action; do not poll it from the UI.
- Enrich execution-log commands with local man-page details and make them searchable in the catalog.

### 2.2 Non-functional goals

- Small-footprint desktop application.
- Local-only storage with no external service dependency.
- Cross-shell format shared by Bash, PowerShell, and CMD adapters.
- Readable source structure split into application, CLI, database, synchronization, and UI packages.
- Low shell prompt overhead.
- Append-friendly shared log usable by concurrent terminals.

### 2.3 Deliberate data boundary

The command archive is not an encrypted secret vault. Commands may contain passwords, tokens, API keys, connection strings, environment assignments, or private paths. The log and SQLite database must therefore be treated as sensitive local data.

---

## 3. Technical Stack

| Area | Technology | Role |
|---|---|---|
| Language | Java | Application, ingestion, database access, UI |
| JDK baseline | JDK 17 source/target | Java language and standard library baseline |
| Desktop UI | JavaFX 21.0.4 Controls | Windowing, controls, table, layouts, clipboard, CSS |
| JavaFX graphics | JavaFX Graphics transitive dependency | Native JavaFX rendering runtime |
| Database | SQLite | Local persistent command archive |
| SQLite JDBC | Xerial SQLite JDBC 3.46.1.3 | JDBC driver and native SQLite integration |
| Logging dependency | SLF4J 2.0.16 / slf4j-simple 2.0.16 | Console/JDBC library logging support |
| Build system | Apache Maven | Dependency resolution, compilation, packaging |
| Maven compiler plugin | 3.13.0 | Java compilation |
| JavaFX Maven plugin | 0.0.8 | JavaFX launch integration |
| Exec Maven plugin | 3.5.1 | Alternative Java launch configuration |
| CMD enhancement | Clink 1.9.37 | Makes CMD interactive input and history events observable |
| CMD script language | Lua 5.2 through Clink | Captures accepted CMD history lines |
| Bash | Bash `DEBUG` trap / `PROMPT_COMMAND` | Captures Bash commands |
| PowerShell | PowerShell profile/prompt hook | Captures PowerShell history |
| Windows setup | Batch (`setup-capture.cmd`) | Registers Clink and adds PowerShell profile sourcing |
| WSL setup | Bash (`setup-wsl.sh`) | Adds the Bash hook to WSL `~/.bashrc` |

---

## 4. Repository Layout

```text
javafx-cmd-logger/
├── pom.xml
├── dependency-reduced-pom.xml
├── shell/
│   ├── cmdlogger.bashrc
│   ├── cmdlogger.ps1
│   ├── cmdlogger.lua
│   ├── setup-capture.cmd
│   └── setup-wsl.sh
├── src/main/java/com/example/cmdlogger/
│   ├── Launcher.java
│   ├── MainApp.java
│   ├── catalog/
│   │   ├── BashEntry.java
│   │   ├── BashHistoryAdapter.java
│   │   ├── CommandEntry.java
│   │   ├── CommandEntryRepository.java
│   │   ├── CommandFactory.java
│   │   ├── CommandStore.java
│   │   └── GitEntry.java
│   ├── cli/LogIngestorCli.java
│   ├── db/CommandRecord.java
│   ├── db/CommandRepository.java
│   ├── log/CommandLogSyncService.java
│   └── ui/MainController.java
├── src/main/resources/com/example/cmdlogger/styles.css
└── target/
    ├── classes/
    ├── javafx-cmd-logger-1.0.0.jar
    ├── javafx-cmd-logger-1.0.0-shaded.jar
    ├── original-javafx-cmd-logger-1.0.0.jar
    └── maven-archiver/pom.properties
```

---

## 5. High-Level Architecture

```mermaid
flowchart LR
    BASH[Bash / WSL] -->|Encoded log line| LOG[commands.log]
    POWERSHELL[PowerShell] -->|Encoded log line| LOG
    CMD[Command Prompt + Clink] -->|Encoded log line| LOG

    LOG --> SYNC[CommandLogSyncService]
    SYNC -->|Base64 decode + timestamp parse| REPO[CommandRepository]
    REPO -->|JDBC| SQLITE[(commands.db / SQLite)]

    APP[MainApp] --> CONTROLLER[MainController]
    CONTROLLER --> STORE[CommandStore singleton]
    STORE --> CATALOG_REPO[CommandEntryRepository]
    CATALOG_REPO -->|JDBC| SQLITE
    CONTROLLER --> SEARCH[Search / Create / All Commands]
    SEARCH --> DETAIL[Command Detail]
    HISTORY[~/.bash_history] --> ADAPTER[BashHistoryAdapter]
    ADAPTER -->|cached local lookups| MAN[man and command help]
    ADAPTER --> STORE

    CLI[LogIngestorCli] --> SYNC
    SYNC --> REPO

    CSS[styles.css] --> TABLE
```

### 5.1 Layering

The source code follows a practical package-based separation:

- `com.example.cmdlogger`: application entry point and JavaFX lifecycle.
- `com.example.cmdlogger.cli`: command-line operations.
- `com.example.cmdlogger.db`: persistence and record mapping.
- `com.example.cmdlogger.catalog`: command-entry model, factory, singleton store, SQLite catalog repository, and bash-history adapter.
- `com.example.cmdlogger.log`: log parsing and synchronization.
- `com.example.cmdlogger.ui`: JavaFX presentation and interaction.

This is not a framework-heavy MVC implementation. It is more accurately a small desktop application organized around:

- application composition,
- repository/persistence,
- synchronization service,
- controller/view,
- shell adapter,
- record model.

### 5.2 Runtime composition

`MainApp.start(...)` constructs dependencies in this order:

1. Resolve the log path.
2. Resolve the SQLite database path.
3. Construct `CommandRepository`.
4. Construct `CommandLogSyncService` around the repository.
5. Synchronize existing execution-log lines once at startup.
6. Initialize the `CommandStore` with `CommandEntryRepository`.
7. Construct `MainController` with the store, log repository, sync service, and local history adapter.
8. Build the JavaFX scene graph and load CSS.
9. Import previously stored execution records to the catalog in a background task.

There is no periodic UI refresh. The catalog changes only in response to user actions, so list selection and scroll position are not reset by a timer.

---

## 6. Shared Command Log Format

All shell adapters are designed to append lines to one text file.

Default Windows and cross-shell location:

```text
%USERPROFILE%\.local\share\cmdlogger\commands.log
```

Default Java `user.home` location resolves equivalently for the desktop application.

Default SQLite location:

```text
%USERPROFILE%\.local\share\cmdlogger\commands.db
```

### 6.1 Line format

```text
<timestamp>\t<exit-code>\t<base64-working-directory>\t<base64-command>
```

Example shape:

```text
2026-12-16T19:45:06+05:30	0	QzpcVXNlcnNc...	ZWNobyBoZWxsbw==
```

| Field | Encoding | Purpose |
|---|---|---|
| Timestamp | ISO-like local time or shell-specific timestamp | Execution time and date |
| Exit code | Decimal integer | Command result/status |
| Working directory | Standard Base64, UTF-8 decoded | Preserve path and separators |
| Command | Standard Base64, UTF-8 decoded | Preserve command text and whitespace |

A tab character is used as an unambiguous delimiter because shell command text can contain spaces and is Base64 encoded. Base64 prevents tabs, newlines, and shell-sensitive characters in command text from corrupting line parsing.

### 6.2 Timestamp differences

- Bash emits `date '+%Y-%m-%dT%H:%M:%S%:z'`, including timezone offset.
- PowerShell emits `DateTimeOffset.Now.ToString('yyyy-MM-ddTHH:mm:sszzz')`.
- The Lua CMD adapter emits `os.date('%Y-%m-%dT%H:%M:%S')` in the current implementation, without an explicit offset.

A future revision should standardize the timestamp across all adapters to offset-bearing ISO 8601 so that zone conversion and sorting remain deterministic on all hosts.

### 6.3 Concurrency behavior

Bash wraps appends in `flock` with a lock file adjacent to the log.

PowerShell uses `AppendAllText`, and Lua/Clink uses Lua file append. Concurrent appends from multiple terminals can interleave at the OS level depending on implementation and timing. The database's `INSERT OR IGNORE` and a composite uniqueness rule for exact command/timestamp pairs provide deduplication after synchronization.

For stronger concurrency guarantees, every adapter should use a shared lock or a single writing service. However, SQLite WAL mode and the Bash lock reduce the risk in the primary tested environments.

---

## 7. Shell Capture Architecture

### 7.1 Bash and WSL

File: `shell/cmdlogger.bashrc`

The Bash adapter uses two Bash mechanisms:

- `DEBUG` trap: executes for shell commands as Bash processes them and captures the pending top-level command.
- `PROMPT_COMMAND`: runs before the next prompt and appends the captured command.

Environment variables:

| Variable | Default | Purpose |
|---|---:|---|
| `CMDLOGGER_DIR` | `$HOME/.local/share/cmdlogger` | Data directory |
| `CMDLOGGER_LOG_FILE` | `$CMDLOGGER_DIR/commands.log` | Shared text log |
| `CMDLOGGER_JAR` | empty | Optional Java JAR for immediate ingestion |
| `CMDLOGGER_INGEST_LIVE` | `0` | Enables immediate CLI ingestion |

The hook currently avoids blank commands, logging-helper commands, subshell/PROMPT internals, and only stores top-level command text at DEBUG time.

It can optionally call:

```bash
java -jar "$CMDLOGGER_JAR" --ingest-line "$log_line"
```

This ingestion is best-effort and never returns a prompt failure.

The hook has no complete guarantee to distinguish every compound command because Bash's DEBUG trap runs in a shell execution context. It may still capture shell syntax as entered or an intermediate command in complex constructs.

### 7.2 WSL setup

File: `shell/setup-wsl.sh`

The setup script:

1. Determines the project root.
2. Detects Windows `USERPROFILE` through `cmd.exe` if available.
3. Converts it to a WSL path through `wslpath`.
4. Writes `CMDLOGGER_LOG_FILE` into `~/.bashrc`.
5. Sources `cmdlogger.bashrc` from `~/.bashrc`.

This shares the Windows-side log path when WSL is configured to use the mounted Windows user profile.

### 7.3 PowerShell

File: `shell/cmdlogger.ps1`

The PowerShell adapter wraps or augments the `prompt` function. It:

1. Resolves `$env:USERPROFILE` as the default data root.
2. Creates the command logger directory.
3. Reads the latest PowerShell history entry.
4. Compares history ID with the previously captured ID.
5. Base64 encodes working directory and command text.
6. Appends the line to `commands.log`.

The profile is intended to be sourced by `Microsoft.PowerShell_profile.ps1` or the PowerShell 7 profile.

### 7.4 Command Prompt

Files:

- `shell/cmdlogger.lua`
- `shell/setup-capture.cmd`

Clink is a third-party enhancement that injects a Lua-enabled Readline-style interface into `cmd.exe`.

`setup-capture.cmd`:

- Adds Clink autorun to the current user's CMD registry configuration.
- Registers the project shell directory as a Clink script path.
- Appends the PowerShell profile source line.

The Lua script registers `clink.onhistory(append)`, which is called when a command is accepted into Clink history.

The Lua implementation contains a custom Base64 encoder because the initial implementation does not rely on a Lua third-party encoding package.

### 7.5 Shell setup scripts

- `setup-capture.cmd` is intended for Windows CMD and PowerShell setup.
- `setup-wsl.sh` is intended for Bash/WSL setup.
- No shell script should be able to guarantee capture for a shell already running before the script or hook was loaded.

Every existing terminal must be closed and reopened after installing or updating the hook.

---

## 8. Java Entry Points

### 8.1 `Launcher`

`Launcher` is a final utility-style class with a private constructor:

```java
public static void main(String[] args) {
    MainApp.main(args);
}
```

It prevents Java launcher internals from treating `MainApp` as the direct executable entry point in packaging scenarios. It is also the configured shaded/executable launcher in the dependency-reduced POM.

### 8.2 `MainApp`

`MainApp` inherits from `javafx.application.Application`.

Responsibilities:
- Define default data paths.
- Read optional JVM system properties.
- Construct the repository and synchronization service.
- Synchronize the existing log file on startup.
- Initialize the singleton command catalog store.
- Construct the JavaFX scene.
- Load CSS.
- Configure window dimensions and title.
- Route CLI arguments before starting JavaFX.

The JavaFX application entry point is `MainApp.start(Stage)`. The static `main(String[])` method delegates to `launch(args)` after CLI argument handling.

### 8.3 JVM path overrides

| System property | Default | Purpose |
|---|---|---|
| `-Dcmdlogger.log=<path>` | `~/.local/share/cmdlogger/commands.log` | Override text log |
| `-Dcmdlogger.db=<path>` | `~/.local/share/cmdlogger/commands.db` | Override SQLite database |

Example:

```cmd
mvn javafx:run -Dcmdlogger.log=C:\temp\commands.log -Dcmdlogger.db=C:\temp\commands.db
```

Property placement depends on Maven plugin syntax. For direct Java launch, pass `-D` before `-jar`.

### 8.4 CLI entry behavior

`LogIngestorCli.handleCliArgs(...)` is called before JavaFX starts.

Supported arguments:

| Argument | Behavior |
|---|---|
| `--sync` | Reads every line from `commands.log` and imports it |
| `--ingest-line "<encoded-line>"` | Imports one complete encoded log line |
| No arguments | Starts JavaFX application |
| Unknown arguments | Falls through to JavaFX application |

CLI handling instantiates SQLite repository and synchronization service before the GUI process starts.

---

## 9. Java Object-Oriented and Language Concepts Used

### 9.1 Encapsulation

Each class exposes deliberate behavior while hiding implementation fields.

Examples:

- `CommandRecord` and `CommandEntry` keep their data private and expose deliberate accessors.
- `CommandRepository` keeps `jdbcUrl` private and exposes date/count/query/insert operations.
- `MainController` keeps UI controls and collections private and exposes `createRoot()`.
- `CommandLogSyncService` keeps repository composition private and exposes synchronization operations.

### 9.2 Composition

Composition is used instead of inheritance for application collaboration:

- `MainApp` creates `CommandRepository` and `CommandLogSyncService`.
- `CommandLogSyncService` contains a `CommandRepository`.
- `MainController` uses the singleton `CommandStore`.
- `CommandStore` contains `CommandEntryRepository` and owns the observable catalog list.
- `BashHistoryAdapter` turns local history lines into entries through `CommandFactory`.

This follows loose composition and allows database logic to operate outside JavaFX.

### 9.3 Inheritance

Catalog entries use a direct inheritance hierarchy:

```java
abstract class CommandEntry
class GitEntry extends CommandEntry
class BashEntry extends CommandEntry
```

The base class stores shared command data. The concrete classes supply the entry type, subcategory, base command, and their summary/detail formats. `MainApp` also extends JavaFX `Application` to provide the application lifecycle.

JavaFX control classes are also inherited internally through JavaFX API implementations, although the project does not create custom control subclasses.

### 9.4 Abstraction

Abstraction appears at operation boundaries:

- The UI asks for `findByDateAscending(...)` instead of constructing SQL.
- The synchronization service asks the repository to insert records instead of exposing JDBC details.
- `MainApp` delegates CLI handling to `LogIngestorCli`.

`CommandEntry` is an explicit abstract class: UI code can display either concrete subtype through the same shared API without checking each field separately.

### 9.5 Records

`SyncSummary` is a Java record:

```java
public record SyncSummary(
    int totalLinesRead,
    int newlyInserted,
    int skippedOrDuplicate
) {}
```

Records provide immutable data carriers with automatic constructor, accessors, `equals`, `hashCode`, and `toString` behavior.

### 9.6 Utility/final classes

`Launcher` and `LogIngestorCli` are final and have private constructors. This communicates that they are utility entry-point types and should not be instantiated or subclassed.

### 9.7 Polymorphism

`GitEntry` and `BashEntry` override the abstract formatting and type methods. The detail and list pages call these methods through a `CommandEntry` reference, so each subtype supplies its own behavior.

`CommandFactory` constructs the appropriate concrete class; UI code does not scatter subtype constructors throughout the application.

### 9.8 Generics

Generics are used throughout:

- `ObservableList<CommandEntry>` for the singleton catalog.
- `List<CommandEntry>` for SQLite query results and history imports.
- JavaFX `ListView<CommandEntry>` and `TreeView<String>` for the searchable feed and type/category hierarchy.

Generics enforce compile-time record/control type safety and eliminate casts.

### 9.9 Collections and observable collections

- `List` is a standard read/write collection interface.
- `ArrayList` is the repository's concrete result list.
- `ObservableList` enables JavaFX UI observation.
- `FXCollections.observableArrayList()` creates a JavaFX observable list.
- The controller builds the visible search results from the store's recency-ordered entries.

### 9.10 Exception handling

The code uses checked SQL and I/O exceptions and converts them to runtime exceptions at package boundaries.

Examples:

- `SQLException` becomes `RuntimeException("Failed to initialize SQLite schema")`.
- `IOException` becomes `RuntimeException("Failed reading command log file")`.
- Directory failures become `RuntimeException("Failed to create SQLite directory")`.

This is a fail-fast strategy for a small desktop application.

### 9.11 Text blocks and modern Java

SQL and table schema strings use Java text blocks (`"""...").

Java features include:

- Java 17 text blocks.
- `var` local inference for the CSS URL.
- Records.
- Lambda expressions.
- Property listeners.
- `try-with-resources` for JDBC and file readers.
- `java.time` date/time classes.
- `java.nio` and `java.nio.file` APIs.
- `java.util.Base64`.

### 9.12 Functional interfaces and lambdas

Callbacks are used for:

- JavaFX button actions.
- Search TextField listeners.
- List and tree selection actions.
- Clipboard, edit, delete, and import actions.

Lambdas reduce callback boilerplate but are not used as a substitute for testable controller methods.

### 9.13 Try-with-resources

JDBC objects implement `AutoCloseable`; try-with-resources guarantees closure for:

- `Connection`
- `Statement`
- `PreparedStatement`
- `ResultSet`
- `BufferedReader`

This is important because the application repeatedly opens SQLite connections.

### 9.14 Override

`@Override` is used for JavaFX `MainApp.start(Stage)`, ensuring the application lifecycle contract is implemented correctly.

### 9.15 Static methods and constants

Static methods are used for:

- Default path construction.
- Application launch delegation.
- Utility entry operations.

The project does not create a dedicated configuration singleton or immutable configuration object.

---

## 10. Persistence and Data Model

### 10.1 SQLite schema

```sql
CREATE TABLE IF NOT EXISTS commands (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    command_text TEXT NOT NULL,
    executed_at TEXT NOT NULL,
    log_date TEXT NOT NULL,
    working_dir TEXT,
    UNIQUE(command_text, executed_at)
);

CREATE INDEX IF NOT EXISTS idx_commands_log_date_time
ON commands (log_date, executed_at ASC, id ASC);
```

The actual source code declares the uniqueness constraint on `(command_text, executed_at)`.

### 10.2 Logical fields

| Field | Java/SQL type | Meaning |
|---|---|---|
| `id` | `INTEGER PRIMARY KEY AUTOINCREMENT` | SQLite identity |
| `command_text` | `TEXT NOT NULL` | Decoded command |
| `executed_at` | `TEXT NOT NULL` | Original timestamp text |
| `log_date` | `TEXT NOT NULL` | Local yyyy-MM-dd derived date |
| `working_dir` | `TEXT` | Decoded working directory |

### 10.3 Duplicate strategy

`INSERT OR IGNORE` prevents insertion when the SQLite unique pair already exists.

This makes synchronization idempotent:

- First pass inserts new records.
- Second pass treats existing records as duplicates/skipped.
- The UI can invoke synchronization repeatedly without multiplying records.

Duplicate identity ignores working directory and exit status. Two executions of the same command at exactly the same timestamp are considered one record even if they happened in different directories.

### 10.4 Local date resolution

`resolveLocalDate(...)` attempts:

1. Parse `executedAt` as `OffsetDateTime`.
2. Convert the instant to `ZoneId.systemDefault()`.
3. Return the local calendar date.
4. Fall back to an explicit log date.
5. Fall back to the first ten characters or today's date.

This is designed to keep the date picker aligned with local execution time, but it cannot reliably normalize timestamps lacking timezone offsets such as the current CMD Lua timestamp.

### 10.5 SQLite connection settings

Every connection executes:

```sql
PRAGMA journal_mode=WAL;
PRAGMA synchronous=NORMAL;
PRAGMA busy_timeout=5000;
```

| Setting | Purpose |
|---|---|
| WAL | Write-ahead logging for readers/writers |
| NORMAL | Balanced durability and write performance |
| `busy_timeout` | Wait up to five seconds when SQLite is busy |

WAL improves concurrent access from SQLite readers and shell ingestion but also creates runtime WAL/SHM sidecars in the database directory when active.

### 10.6 Record mapping

`CommandRecord` is the read-model DTO:

- It separates SQL/ingestion concerns from presentation.
- It provides time formatting.
- It determines morning/afternoon/evening/night labels.
- It exposes `LocalDate` parsing for UI/model consistency.

It is not a JPA or ORM entity. There is no ORM framework.

---

## 11. Synchronization and Ingestion Design

### 11.1 `CommandLogSyncService`

This service is responsible for:

- Reading `commands.log`.
- Parsing UTF-8 text line by line.
- Validating line structure and exit code format.
- Base64 decoding working directory and command text.
- Forwarding data to `CommandRepository`.
- Producing a synchronization summary.

### 11.2 `SyncSummary`

The record contains:

- `totalLinesRead`
- `newlyInserted`
- `skippedOrDuplicate`

These values support status messages and CLI output.

### 11.3 Synchronous ingestion

`ingestEncodedLine(...)`:

1. Rejects null or blank input.
2. Splits on the first four tab-separated fields.
3. Validates exit code text using `-?\\d+`.
4. Decodes working directory and command with Standard Base64.
5. Rejects blank command text.
6. Calls `repository.insertIfAbsent(...)`.

The current implementation validates exit status but does not reject nonzero exit codes. It therefore no longer enforces the former “exit 0 only” behavior. The database schema and `CommandRecord` do not contain an exit-code field, so status values cannot be shown or filtered reliably.

### 11.4 Startup synchronization

On GUI startup:

```java
syncService.syncLogFile(logPath);
```

This reads all existing log lines once. It is useful for recovery after the app was closed or for shell ingestion that does not immediately synchronize.

### 11.5 Synchronization behavior

The execution log is synchronized once during application startup. The catalog imports unprocessed execution records in the background. The catalog page can separately import `~/.bash_history` on demand. History and execution-record enrichment run in JavaFX tasks; documentation lookup tries local man pages, Git subcommand help, and cached `<command> --help` output with timeouts. Man summaries use the complete first paragraph from `DESCRIPTION`, falling back to the `NAME` entry.

There is no timer-driven UI refresh. The header **Sync** button, **Ctrl+R**, and Execution Log's **Sync Log Now** button invoke the same guarded sync action. It updates the log, enriches newly recorded commands, and refreshes the active page without resetting catalog lists or tree expansion.

### 11.6 Performance implications

The startup synchronization reads the complete execution log and opens a SQLite connection for each valid line. This may take time for large logs; a future optimization could track a file offset and batch inserts. Bash-history import is also performed once per explicit request rather than continuously.

---

## 12. JavaFX UI Architecture

### 12.1 Root layout

`MainController.createRoot()` builds a navigation header, one active page, and a status line. The window is 1160×760 pixels with minimum 800×600 dimensions.

### 12.2 Header

The navigation header opens Execution Log, Search & Recency, Create Entry, and All Commands, in that order. Execution Log is the landing page. A shared Back button returns to the preceding page, and the form and catalog views are retained when navigating away.

### 12.3 Search and recency

The search page shows newest additions first. Search matches title, command text, type, subcategory, and description. Each result has a command line and a metadata line with the latest execution date/time/directory, entry type, and usage counts. Each result can be opened or copied; opening and copying update persisted app-usage and access counters.

### 12.4 Create and import

The create page accepts type, title, command, subcategory, description, flags, and notes. `CommandFactory` validates and normalizes entries, and duplicate commands are reported before insertion. The history import button adapts local `~/.bash_history` lines and looks up local man-page summaries and option text. Git commands also use local subcommand help, while missing or incomplete man-page results fall back to cached `<command> --help` output.

### 12.5 Detail and editing

The same detail page is opened from search and the All Commands tree. It shows the full command, summary, flags, subcategory, notes, history occurrences, and app uses. Edit saves changes to SQLite; Delete removes an entry after confirmation. Text areas wrap and scroll for long details.

### 12.6 Hierarchical catalog

The All Commands page groups entries under `BASH` or `GIT`, then by subcategory/workflow area. Selecting a command opens the shared detail page.

### 12.7 Execution log

The Execution Log page restores the date-based history browser with a `DatePicker`, time/period/command/working-directory table, and a scrollable inspector. Each row has Copy and Delete actions; Delete confirms before removing the SQLite row and updating the visible list while preserving another selected row. **Sync Log Now** calls the same global sync action as the header button and Ctrl+R; it reloads the selected date and enriches new rows into catalog entries. Sync controls are disabled while a sync is running, and the status line reports progress and the result. There is no timer-based refresh.

### 12.8 Clipboard

JavaFX `Clipboard` and `ClipboardContent` copy command text. A status message confirms the copy.

### 12.9 CSS

File: `src/main/resources/com/example/cmdlogger/styles.css`

CSS controls:

- App background.
- Top bar and status bar.
- Typography.
- Buttons.
- Search result, catalog, form, and detail-page styling.
- Monospace fields.
- Badge and empty-state styles.

CSS is loaded at runtime from the classpath.

### 12.10 JavaFX threading

Local history reading, execution-log queries, and man-page lookup run in a JavaFX `Task`; resulting entries are added to the observable catalog on the JavaFX application thread. Normal catalog edits are local SQLite operations initiated by user actions.

---

## 13. Open-Source Libraries and Tools

### 13.1 JavaFX Controls

Artifact:

```xml
org.openjfx:javafx-controls:21.0.4
```

Used for:

- `Application`, `Stage`, and `Scene`.
- `ListView`, `TreeView`, `TextField`, and `TextArea`.
- Buttons, labels, scroll panes, and layout containers.

Why: JavaFX provides a full local desktop UI toolkit and CSS styling without embedding a browser or external web framework.

Licensing: JavaFX is under the GPL with a linking exception; projects should retain their own legal review for redistribution.

### 13.2 JavaFX Graphics

Pulled transitively as `javafx-graphics` with platform classifiers.

Why: provides native rendering and platform-specific JavaFX runtime components.

The shaded JAR previously included JavaFX platform classes, but shading JavaFX is not recommended because module metadata, native components, and service classes can break rendering. The final intended run mode is Maven JavaFX plugin or a properly assembled JavaFX runtime image.

### 13.3 Xerial SQLite JDBC

Artifact:

```xml
org.xerial:sqlite-jdbc:3.46.1.3
```

Used for:

- JDBC `DriverManager`
- Native SQLite access
- Prepared statements
- Transactions implicitly through JDBC operations
- WAL/busy-timeout configuration

Why: provides a zero-server local database and embeds SQLite native libraries for the target platform.

Alternatives: H2 or Derby could support a serverless database, but would increase storage/runtime dependencies. SQLite fits local portable storage and direct SQL querying.

Licensing: SQLite JDBC/Xerial library licensing should be reviewed according to redistribution policy; SQLite itself is public domain, while JDBC packaging/licensing details should be checked for the chosen distribution.

### 13.4 SLF4J / slf4j-simple

Artifacts:

```text
org.slf4j:slf4j-api:2.0.16
org.slf4j:slf4j-simple:2.0.16
```

Used for:

- logging facade support expected by downstream libraries such as JDBC/native packages
- simple console logging configuration

Why: provides simple logging integration without introducing a larger logging framework such as Logback or Log4j.

### 13.5 Maven Compiler Plugin

Artifact:

```text
org.apache.maven.plugins:maven-compiler-plugin:3.13.0
```

Why: performs source compilation with Java 17 settings.

### 13.6 JavaFX Maven Plugin

Artifact:

```text
org.openjfx:javafx-maven-plugin:0.0.8
```

Why: launches JavaFX with the correct runtime modules and platform dependencies.

Primary command:

```cmd
mvn javafx:run
```

### 13.7 Exec Maven Plugin

Artifact:

```text
org.codehaus.mojo:exec-maven-plugin:3.5.1
```

Why: provides an alternative plugin-based JVM launch mechanism. The main executable configuration points to `com.example.cmdlogger.Launcher`.

### 13.8 Maven Shade Plugin

The plugin and dependency-reduced POM show previous/existing shaded packaging configuration. Shade 3.6.0 creates an uber-JAR containing dependencies.

Why originally: attempt to create a standalone executable JAR.

Caution: the project previously encountered JavaFX runtime class errors when running a shaded JAR directly. JavaFX module/native runtime separation means Maven `javafx:run` or a jlink/jpackage distribution is safer than general shading for GUI execution.

The Maven Shade plugin is not as safe for JavaFX as JavaFX-specific packaging tools or jpackage.

### 13.9 Clink

Open-source enhanced CMD shell tool.

Why: `cmd.exe` by itself does not provide an application-neutral, persistent Lua hook API for every submitted input line. Clink provides history events and injection into interactive CMD processes.

### 13.10 Lua

Lua is embedded in Clink and not a Java dependency.

Why: Clink scripts can listen for command/history events and append them to the shared log.

### 13.11 Bash and PowerShell

Not third-party Java libraries, but shell runtimes and hook hosts.

- Bash is used through standard DEBUG traps and prompt hooks.
- PowerShell is used through profile prompt-history callbacks.

### 13.12 Base64

Java `java.util.Base64` and shell/Powershell/Lua implementations are used to encode command text and working paths.

Why:

- Prevent tabs/newlines in fields from breaking the log format.
- Preserve UTF-8 command text.
- Avoid shell escaping on prompt append.

Base64 is encoding, not encryption.

---

## 14. Maven Build Architecture

### 14.1 Coordinates

```xml
<groupId>com.example</groupId>
<artifactId>javafx-cmd-logger</artifactId>
<version>1.0.0</version>
```

### 14.2 Java settings

```xml
<maven.compiler.source>17</maven.compiler.source>
<maven.compiler.target>17</maven.compiler.target>
<project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
```

### 14.3 Dependency resolution

The project downloads dependencies from Maven Central or configured repositories. Maven cache is normally under:

```text
%USERPROFILE%\.m2\repository
```

### 14.4 Build lifecycle

Typical lifecycle:

```cmd
mvn clean
mvn compile
mvn test
mvn package
mvn javafx:run
```

Typical full package command:

```cmd
mvn clean package
```

The project has no Java test sources under `src/test` at present.

### 14.5 Generated classes

Compilation generates:

```text
target/classes/com/example/cmdlogger/**/*.class
```

Resources are copied to the same classpath structure.

### 14.6 Artifact behavior

Package output includes non-shaded and shade-related JAR variants. The JavaFX plugin is the reliable launch route for desktop execution.

---

## 15. Build and Run Guide

### 15.1 Windows prerequisites

Required:

- JDK 17 or newer.
- Apache Maven.
- Windows CMD or PowerShell.
- JavaFX dependencies resolved by Maven.
- Clink for CMD capture.
- Optional WSL + Bash for WSL capture.

Verify:

```cmd
java -version
mvn -v
```

### 15.2 Run with Maven

From project root:

```cmd
cd /d "C:\Linux Command History Helper\javafx-cmd-logger"
mvn javafx:run
```

If Maven is temporarily downloaded outside `PATH`:

```cmd
set PATH=C:\Users\renga\AppData\Local\Temp\apache-maven\apache-maven-3.9.11\bin;%PATH%
mvn javafx:run
```

For a permanent environment, install Maven and add its `bin` directory to `PATH`.

### 15.3 Build only

```cmd
mvn clean package
```

### 15.4 Run CLI synchronization

With Maven classpath:

```cmd
mvn -q exec:java -Dexec.args="--sync"
```

The executable JAR may also use the CLI if packaged as a launcher that includes all dependencies:

```cmd
java -jar target\javafx-cmd-logger-1.0.0.jar --sync
```

Direct JavaFX launch is module/runtime-sensitive. Maven `javafx:run` is the recommended path.

### 15.5 Configure shell capture

Windows setup:

```cmd
cd /d "C:\Linux Command History Helper\javafx-cmd-logger"
shell\setup-capture.cmd
```

Close and reopen CMD/PowerShell after setup.

PowerShell source:

```powershell
. "C:\Linux Command History Helper\javafx-cmd-logger\shell\cmdlogger.ps1"
```

Bash source:

```bash
source "/mnt/c/Linux Command History Helper/javafx-cmd-logger/shell/cmdlogger.bashrc"
```

WSL setup:

```bash
cd "/mnt/c/Linux Command History Helper/javafx-cmd-logger"
bash shell/setup-wsl.sh
source ~/.bashrc
```

### 15.6 Diagnose capture

Check log exists:

```cmd
where.exe clink
powershell -Command "Test-Path $env:USERPROFILE\.local\share\cmdlogger\commands.log"
```

Tail log:

```cmd
powershell -Command "Get-Content \"$env:USERPROFILE\.local\share\cmdlogger\commands.log\" -Tail 20"
```

Check Clink:

```cmd
"C:\Program Files (x86)\clink\clink_x64.exe" info
"C:\Program Files (x86)\clink\clink_x64.exe" autorun show
```

### 15.7 Reset local data

Database only:

```cmd
del /q "%USERPROFILE%\.local\share\cmdlogger\commands.db"
del /q "%USERPROFILE%\.local\share\cmdlogger\commands.db-wal"
del /q "%USERPROFILE%\.local\share\cmdlogger\commands.db-shm"
```

Entire local archive:

```cmd
rmdir /s /q "%USERPROFILE%\.local\share\cmdlogger"
```

This permanently deletes command history.

---

## 16. Runtime Data Flow

### 16.1 Successful command flow

```mermaid
sequenceDiagram
    participant User
    participant BashHistory
    participant Adapter as BashHistoryAdapter
    participant Man as Local man pages
    participant Factory as CommandFactory
    participant Store as CommandStore
    participant Repo as CommandEntryRepository
    participant DB as SQLite
    participant UI as MainController

    User->>UI: Import Bash history
    UI->>Adapter: readHistory(~/.bash_history)
    Adapter->>BashHistory: Read raw command lines
    Adapter->>Man: Query each base command (cached, timed)
    Adapter->>Factory: Create typed entry
    Factory-->>Adapter: GitEntry or BashEntry
    Adapter-->>UI: Return imported entries
    UI->>Store: Add entries and occurrences
    Store->>Repo: Save catalog state
    Repo->>DB: INSERT or UPDATE
    UI->>User: Show updated command catalog
```

### 16.2 Command create and detail flow

1. The create page passes form values to `CommandFactory`.
2. `CommandStore` checks the normalized command key for duplicates.
3. `CommandEntryRepository` saves the entry in SQLite.
4. Search or the All Commands tree opens the shared detail page.
5. Access and copy actions update counters and `lastAccessedSeq`.

### 16.3 Execution-log synchronization

The existing shell hooks and CLI continue to write/import `commands.log`. The desktop application synchronizes it at startup or when **Sync Log Now** is pressed. Loaded execution records are converted through `BashHistoryAdapter`, then saved to the catalog with their execution metadata. The `imported_execution_records` table makes this operation idempotent across date changes and restarts.

### 16.4 Execution-log catalog import

1. `CommandRepository` returns records ordered by execution time.
2. `BashHistoryAdapter.buildEntryFromCommand(...)` infers the type and uses cached, timed local man, Git-subcommand, and `--help` lookups.
3. `CommandStore` updates the normalized command entry and appends date/time/working-directory metadata.
4. The SQLite import marker prevents a repeated sync from incrementing `historyCount` again.
5. The Search & Recency feed updates from the observable list without a periodic full-list replacement.

---

## 17. Query Behavior

### 17.1 Execution-history query

```sql
SELECT id, command_text, executed_at, log_date, working_dir
FROM commands
WHERE log_date = ?
ORDER BY executed_at ASC, id ASC;
```

This query supports the retained execution-history archive. The current catalog UI instead loads `command_entries`, which is ordered by `addition_seq DESC, last_accessed_seq DESC`.

### 17.2 Catalog recency query

```sql
SELECT id, title, command_text, entry_type, subcategory,
       history_count, app_usage_count, last_accessed_seq, addition_seq
FROM command_entries
ORDER BY addition_seq DESC, last_accessed_seq DESC;
```

Addition order takes precedence over access recency, matching the Search & Recency feed.

### 17.3 Count query

```sql
SELECT COUNT(*) FROM commands WHERE log_date = ?;
```

Used by the execution-history repository. It is not part of the command catalog pages.

### 17.4 Index

The log-date index supports date filtering and result ordering:

```sql
CREATE INDEX idx_commands_log_date_time
ON commands (log_date, executed_at ASC, id ASC);
```

The command catalog currently filters its loaded observable list in memory. A command-text index would help only if catalog search moves to SQLite queries.

---

## 18. Security and Privacy

### 18.1 Local text log

The text log contains command history and working directories. It should be protected through OS file permissions, user separation, backup rules, and secure deletion practices.

### 18.2 SQLite database

The SQLite database is also readable by any process running as the same operating-system user. SQLite offers no field-level or application-level encryption in this implementation.

### 18.3 Base64 is not encryption

Base64 encoding:

- Is reversible without a secret key.
- Does not protect passwords or tokens.
- Primarily solves text-log framing and shell escaping.

### 18.4 Sensitive command examples

Commands should be considered sensitive if they include:

- Passwords.
- Access tokens.
- Private SSH details.
- API credentials.
- Customer data.
- Private endpoint URLs.
- Database connection strings.

### 18.5 SQL injection protection

SQL uses `PreparedStatement` with placeholders for inserts and date queries. Command text is stored as a parameter, not interpolated into SQL.

### 18.6 Shell-hook security

Shell hooks execute inside the user's shell context.

They should:

- Never execute captured command text.
- Never send command text across the network.
- Not use elevated privileges.
- Avoid invoking Java unnecessarily for every prompt.

### 18.7 Network behavior

The application itself uses no HTTP client or remote database. Maven dependencies are downloaded over the network during build only. Runtime command capture and SQLite storage are local.

---

## 19. Reliability and Failure Behavior

### 19.1 Log absent

If `commands.log` does not exist:

- Synchronization returns a zero summary.
- GUI startup continues.
- Shell hooks can create the log later.

### 19.2 Database directory creation failure

`CommandRepository` throws a runtime exception if it cannot create the database parent directory.

### 19.3 SQLite initialization failure

Schema/index initialization errors are wrapped in `RuntimeException`.

### 19.4 Malformed log line

Malformed or blank log lines are counted as skipped by `syncLogFile(...)`.

Malformed Base64 currently can throw `IllegalArgumentException`, which is not caught inside `decodeBase64(...)`. A production implementation should catch it and report malformed entries without crashing the sync service.

### 19.5 Concurrent database access

The repository opens a connection per operation and enables WAL/busy timeout. This is simple and robust for small concurrent usage but may become a bottleneck for many shell/process writers.

### 19.6 CLI ingestion

Shell live-ingestion calls are best-effort and append `|| true` in Bash or redirect output in shell hooks. They must not break a user's prompt.

### 19.7 JavaFX runtime warnings

JDK 25 and newer warning messages about native access, unsafe memory, or unnamed modules do not necessarily indicate application failure. A supported JDK 17/21 runtime is preferable for a conservative deployment.

---

## 20. Known Implementation Gaps and Technical Debt

The following items should be addressed before considering the project a hardened production tool.

### 20.1 Exit status is not persisted

Although the log format contains exit code:

- `CommandRepository` schema has no `exit_code` column.
- `ingestEncodedLine(...)` validates but discards it.
- `MainController` assumes exit code `0` and reconstructs raw entries with `0`.

Recommended fix:

```sql
ALTER TABLE commands ADD COLUMN exit_code INTEGER;
```

For fresh databases, include `exit_code INTEGER NOT NULL DEFAULT 0` in the initial schema. Preserve exit status in the unique key or de-duplicate another way if identical command/timestamp combinations have different statuses.

### 20.2 Timestamp format inconsistency

Bash and PowerShell include timezone offsets, while CMD Lua may omit it.

Recommended fix:

- Standardize every adapter on `yyyy-MM-dd'T'HH:mm:ssXXX` with offset, or UTC `Z` plus separate local date.
- Store UTC epoch milliseconds or ISO UTC in an additional field.
- Preserve display timestamp separately if necessary.

### 20.3 Full log reparse during synchronization

Startup synchronization rereads and decodes the complete execution log. The UI no longer repeats this operation on a timer.

Recommended fix:

- Track file size and timestamp.
- Read only bytes after the last consumed byte.
- Add a background queue and batch inserts.

### 20.4 Repeated SQLite connection per log entry

Each ingested line may open a new JDBC connection.

Recommended fix:

- Batch insert in a transaction.
- Open one connection per synchronization cycle.
- Use a prepared statement batch.

### 20.5 Startup database work on JavaFX thread

The existing execution-log synchronization runs during application startup. A very large log could delay the first window display.

Recommended fix:

- Use `ExecutorService` or `Task<List<CommandRecord>>`.
- Publish updates with `Platform.runLater(...)`.
- Add loading/error state.

### 20.6 No execution-log retention policy

Execution-history rows grow indefinitely and the legacy history archive has no pruning setting. Command catalog entries can be deleted from the detail page.

Recommended fix:

- Add retention policy (days/record count).
- Add VACUUM support.
- Keep an audit log for deletions.

### 20.7 No tests

There are no unit or integration test sources.

Recommended minimum test suite:

- Timestamp parsing.
- Base64 round trips.
- Malformed log lines.
- Duplicate insert behavior.
- Date queries around DST and midnight.
- Repository schema initialization.
- Bash hook format.
- PowerShell hook format.
- Lua Base64 round trip.
- JavaFX smoke startup.

### 20.8 Background import cancellation

History import runs in a daemon JavaFX `Task`. Closing the application does not currently expose a user-facing cancellation action.

### 20.10 Base64 invalid input

`Base64.getDecoder().decode(...)` can throw unchecked decoding exceptions. A malformed log should be ignored with a summary category instead of terminating synchronization.

### 20.11 Duplicate identity is too narrow

Uniqueness is `(command_text, executed_at)`. It ignores working directory and shell host.

Recommended composite identity:

```text
(shell_name, command_text, executed_at, working_dir)
```

Or use a unique generated sequence/hash rather than timestamp alone.

### 20.12 No log rotation

`commands.log` can grow indefinitely. A size-based or date-based rotation system should be added.

### 20.13 No source-of-origin field

The format does not identify whether the command came from Bash, WSL, PowerShell, or CMD. This should be added for clear cross-shell reporting.

### 20.14 No shell host field

Computer/WSL hostname is not stored. Multiple machines can share logs only through synchronized log files, but the database cannot identify them.

Recommended fields:

- `shell_type`
- `host_name`
- `session_id`
- `exit_code`
- `duration_ms`
- `utc_executed_at`
- `local_executed_at`

---

## 21. Extension Guide

### 21.1 Recommended package structure

As the project grows:

```text
com.example.cmdlogger/
├── app/
├── cli/
├── domain/
├── infrastructure/
│   ├── db/
│   └── log/
├── shell/
└── ui/
```

Recommended domain types:

- `CommandEntry`
- `ShellEnvironment`
- `CaptureSource`
- `ExitStatus`
- `SyncResult`

### 21.2 Repository interface

Introduce:

```java
public interface CommandStore {
    boolean insertIfAbsent(CommandEntry entry);
    List<CommandRecord> findByDate(LocalDate date);
    int countByDate(LocalDate date);
}
```

Implement:

```java
public class SqliteCommandStore implements CommandStore
```

Benefits:

- Test with an in-memory implementation.
- Replace SQLite or add remote storage later.
- Separate domain and JDBC concerns.

### 21.3 Log source interface

Introduce:

```java
public interface CommandLogReader {
    SyncSummary synchronize(CommandStore store);
}
```

The implementation can maintain file offsets and perform batched transactions.

### 21.4 Domain model

Replace the database-facing `CommandRecord` with a richer immutable entry:

```java
public record CommandEntry(
    String commandText,
    Instant executedAt,
    ZoneId timeZone,
    String workingDir,
    int exitCode,
    ShellType shellType,
    String hostName,
    String sessionId
) {}
```

Use `Instant` for chronological correctness and a separate `ZoneId` for local display.

### 21.5 Exit status support

Database migration strategy:

- Add `exit_code`.
- Add `shell_type`.
- Add `host_name`.
- Add `utc_executed_at`.
- Keep `executed_at` for backwards compatibility for one release.
- Add migration/version table.
- Handle existing databases with `ALTER TABLE` and default values.

### 21.6 FXML UI migration

The UI is currently assembled in Java. For larger UI evolution:

- Move layout to FXML.
- Move CSS remains in `styles.css`.
- Use a dedicated controller for FXML event wiring.
- Use properties (`StringProperty`, `ObjectProperty`) for binding.

Do not mix FXML and imperative layout unnecessarily unless component initialization benefits from it.

### 21.7 MVVM-style UI extension

For future features:

- `CommandViewModel`
- `CommandFilterViewModel`
- `CommandArchiveViewModel`
- JavaFX `ObservableValue` properties
- Service calls on background threads

This avoids large imperative controller growth.

### 21.8 Incremental ingestion implementation

Recommended approach:

```java
public final class CommandLogReader {
    private long readOffset;

    public SyncSummary syncNewLines(Path log) {
        // open RandomAccessFile or read only bytes from offset
        // batch insert valid records
        // advance offset only after committed success
    }
}
```

Use record markers and handle partial final lines safely because a shell might be appending concurrently.

### 21.9 Log watcher

Alternatives:

- Java NIO `WatchService`.
- A scheduler at 250–1000 ms.
- Shell-specific live ingestion.

A watcher should trigger one queue event rather than rereading/synchronizing in multiple UI callbacks.

### 21.10 Export/import features

Add format exports:

- CSV.
- JSON.
- SQL-compatible backup.
- Redacted export mode.

Import support should validate timestamps, Base64, shell source, and exit status.

### 21.11 Filtering enhancements

Possible filters:

- Success/failure status.
- Shell type.
- Host name.
- Working directory exact/prefix.
- Command regex.
- Time range.
- Session ID.
- Date range.

For a very large catalog, push filtering to SQL `WHERE` rather than loading every entry into the observable list.

### 21.12 Pagination

For long histories:

```sql
LIMIT ? OFFSET ?;
```

Or keyset pagination:

```sql
WHERE id > ? ORDER BY id LIMIT ?;
```

Keyset pagination is preferable for a growing or frequently changing archive.

### 21.13 Archive rotation

Add:

- Daily log segment names.
- Periodic SQLite vacuum.
- Configurable retention.
- Optional export-before-delete.

### 21.14 Secret redaction

Add configurable redaction before persistence:

- Mask common password options.
- Recognize `TOKEN=`, `PASSWORD=`, `API_KEY=` patterns.
- Provide opt-out or hash-only storage.

Redaction is difficult to make complete. The safest default is encryption or explicit opt-in capture, depending on policy.

### 21.15 Encryption options

For sensitive command archives:

- OS-provided DPAPI for Windows secrets.
- SQLCipher instead of vanilla SQLite.
- Application-generated local key stored in OS credential storage.
- End-to-end encryption for centralized storage.

Do not implement custom cryptography without security review.

### 21.16 Packaging

Use one of:

- `jpackage` for Windows installer/application image.
- GraalVM Native Image only after validating JavaFX support in the target version.
- JavaFX SDK runtime with launcher script.
- Platform-specific MSI/MSIX package for Windows.

The generated JAR should not depend on a temporary Maven Maven path for normal desktop use.

### 21.17 Packaging shell setup

Installer improvements:

- Install to a versioned or fixed application directory.
- Register shell hooks declaratively.
- Give enable/disable choices.
- Add uninstall cleanup for profile and Clink script paths.
- Preserve user command archive during application uninstall unless the user explicitly deletes it.

---

## 22. Testing Strategy

### 22.1 Unit tests

Add JUnit 5 or another test framework.

Priority test areas:

- `decodeBase64(...)`
- invalid Base64 handling
- malformed line handling
- exit-code parsing
- blank command handling
- local date resolution
- DST transitions
- midnight boundaries
- duplicate inserts
- sync summary calculations

### 22.2 Repository tests

Use temporary directories and a temporary SQLite database:

- New schema creation.
- Table/index existence.
- Insert and duplicate behavior.
- Date query ascending order.
- Count by date.
- Working-directory null handling.
- Concurrent writes.

### 22.3 Integration tests

Test one complete flow:

1. Append a shell-format log line.
2. Synchronize log file.
3. Query SQLite.
4. Verify UI model data.
5. Resynchronize and verify no duplicate.

### 22.4 Shell tests

- Bash format and working directory with spaces.
- PowerShell format and working directory with spaces.
- CMD format and command text with quotes.
- Unicode and non-ASCII paths.
- Newline-free append behavior.
- Live app refresh.

### 22.5 JavaFX tests

Use TestFX or direct scene graph tests:

- Window opens.
- Date picker changes data.
- Search filters command text.
- Copy button writes clipboard.
- Inspector updates on selection.
- Empty date shows placeholder.

### 22.6 CLI tests

- `--sync` imports existing log.
- `--ingest-line` imports one line.
- Unknown argument behavior.
- Missing log file behavior.
- Invalid log line behavior.

---

## 23. Troubleshooting Guide

### 23.1 Maven is not found

If `mvn` or `mvn.cmd` is not recognized:

```cmd
set PATH=C:\path\to\apache-maven\bin;%PATH%
mvn -v
```

### 23.2 JavaFX runtime components are missing

Use:

```cmd
mvn javafx:run
```

Do not treat a normal JAR as a standalone JavaFX package without configuring JavaFX modules/native components.

### 23.3 JavaFX shading runtime errors

Symptoms include missing `com.sun.javafx` or `com.sun.prism` classes.

Resolve by:

- Running through Maven JavaFX plugin.
- Using a jpackage-generated runtime image.
- Avoiding or disabling JavaFX shading packaging.

### 23.4 Commands not in app

Verify:

1. Hook is loaded in the active terminal.
2. `commands.log` exists.
3. The log path matches app's default path.
4. Restart the app or open Execution Log and press **Sync Log Now**.
5. To add reusable commands, use Create Entry and import `~/.bash_history`.
6. Clear the catalog search query if the command is still filtered out.

### 23.5 WSL commands go to wrong log

Check:

```bash
echo "$CMDLOGGER_LOG_FILE"
```

For Windows sharing, it should point to the Windows-mounted user profile, for example:

```text
/mnt/c/Users/<username>/.local/share/cmdlogger/commands.log
```

### 23.6 CMD commands not captured

Verify Clink injection:

```cmd
"C:\Program Files (x86)\clink\clink_x64.exe" info
```

Verify the script path and open a fresh CMD window.

### 23.7 PowerShell commands not captured

Verify the profile:

```powershell
$PROFILE
Test-Path $PROFILE
Get-Content $PROFILE
. $PROFILE
```

### 23.8 SQLite locked

If operations report database lock or busy errors:

- Reduce concurrent ingest operations.
- Confirm no stale process holds an abnormal lock.
- Check WAL sidecar files.
- Increase busy timeout.
- Serialize writes in one synchronization transaction.

### 23.9 UI does not refresh

Verify:

- JavaFX timeline is running.
- Date picker is on the command date.
- Search field is empty.
- Database synchronization did not throw an exception.

---

## 24. Quality and Maintainability Assessment

### Strengths

- Simple, understandable local architecture.
- Clear package separation.
- Reproducible Maven dependencies.
- SQL uses prepared statements.
- Idempotent database insert.
- Cross-platform shell hooks.
- Live GUI refresh.
- JavaFX CSS separation.
- Base64 protects line framing and Unicode text.

### Risks

- Full log rereading each second.
- UI-thread database work.
- No exit-status persistence.
- Timestamp format inconsistency.
- No source/shell/host metadata.
- No test suite.
- No log retention policy.
- No secret filtering or encryption.
- Potentially shaded JavaFX packaging complexity.
- Limited malformed-log error handling.

### Refactoring priorities

1. Add exit code/shell/host/UTC timestamp fields.
2. Add incremental file synchronization.
3. Batch SQLite writes.
4. Move database work off JavaFX thread.
5. Add repository interface and domain model.
6. Add JUnit/TestFX testing.
7. Standardize shell log format.
8. Add retention, export, deletion, and redaction settings.
9. Package with jpackage instead of relying on Maven shade.

---

## 25. Recommended Target Architecture

```mermaid
flowchart TB
    subgraph Capture[Shell Capture]
        Bash[Bash Hook]
        Pwsh[PowerShell Hook]
        Cmd[Clink Lua Hook]
    end

    Capture --> Queue[File Watcher / Ingest Queue]
    Queue --> Decoder[Strict Log Decoder]
    Decoder --> Service[Command Archive Service]

    subgraph Persistence[Persistence]
        Service --> Store[CommandStore Interface]
        Store --> Sqlite[SQLite Implementation]
        Store --> Future[Future Store Implementation]
    end

    subgraph UI[Desktop UI]
        VM[View Models]
        FX[JavaFX Views]
        VM --> Service
        FX --> VM
    end

    Service --> Export[Export / Retention / Redaction]
```

This target architecture keeps shell capture adapters, decoding, domain behavior, storage, UI state, and distribution concerns separated.

---

## 26. Project Team Operations

### 26.1 Development workflow

```cmd
cd /d "C:\Linux Command History Helper\javafx-cmd-logger"
mvn clean test
mvn javafx:run
```

A normal pull/rebuild workflow:

```cmd
mvn clean compile
mvn test
mvn package
mvn javafx:run
```

### 26.2 Release workflow

Recommended release steps:

1. Run unit/integration tests.
2. Package using JavaFX-compatible packaging.
3. Validate installation on Windows.
4. Validate CMD, PowerShell, WSL, and non-WSL Bash captures.
5. Validate database migration from prior versions.
6. Validate privacy/retention policy.
7. Test on JDK 17 and JDK 21.

### 26.3 Local data paths

| Data | Path |
|---|---|
| Log | `%USERPROFILE%\.local\share\cmdlogger\commands.log` |
| SQLite | `%USERPROFILE%\.local\share\cmdlogger\commands.db` |
| Bash lock | `%USERPROFILE%/.local/share/cmdlogger/commands.log.lock` when using mounted profile path |
| PowerShell profile | `%USERPROFILE%\Documents\PowerShell\Microsoft.PowerShell_profile.ps1` |
| Windows PowerShell profile | `%USERPROFILE%\Documents\WindowsPowerShell\Microsoft.PowerShell_profile.ps1` |

### 26.4 Source ownership boundaries

| Component | Owner concern |
|---|---|
| Shell hooks | Shell compatibility and command formatting |
| Sync service | Log parsing and synchronization |
| Repository | SQL/schema and record mapping |
| UI | Presentation and interaction |
| Setup scripts | One-time shell integration |
| Maven POM | Dependencies and launch/build |

---

## 27. API and Data Contract Reference

### 27.1 Command log contract

```text
<Timestamp>\t<ExitCode>\t<Base64(PWD)>\t<Base64(Command)> 
```

Rules:

- Exactly four or more tab fields, with command Base64 as the fourth field.
- Exit code must match `-?\\d+` in Java synchronization.
- Command text must decode to nonblank text.
- Timestamp must be parseable or skipped in date fallback.
- Empty command text is rejected.

### 27.2 Java synchronization contract

```java
SyncSummary syncLogFile(Path logFilePath)
boolean ingestEncodedLine(String line)
boolean insertIfAbsent(
    String commandText,
    String executedAt,
    String explicitLogDate,
    String workingDir
)
```

### 27.3 Java UI contract

```java
Parent createRoot()
ObservableList<CommandEntry> getEntries()
void add(CommandEntry entry)
void saveChanges(CommandEntry entry)
void delete(CommandEntry entry)
void recordAccess(CommandEntry entry)
```

### 27.4 CLI contract

```text
--sync
--ingest-line <encoded-line>
```

---

## 28. End-to-End Example

### 28.1 Bash execution

A user in WSL types:

```bash
mkdir directory1
```

The Bash hook:

1. Captures `mkdir directory1` in the DEBUG trap.
2. Appends `PWD` and command as Base64.
3. Generates timestamp and exit status.
4. Writes a tab-separated line to shared `commands.log`.

### 28.2 Java synchronization

The JavaFX app or `--sync` CLI:

1. Reads the line.
2. Validates exit code.
3. Decodes directory and command.
4. Resolves local date.
5. Inserts into SQLite if absent.

### 28.3 JavaFX command catalog

The JavaFX pages display commands ordered by addition recency, allow title/command/detail edits, show the type/subcategory tree, and provide clipboard copy and delete actions. Usage and history counters persist in SQLite.

### 28.4 CMD execution

A CMD command entered in a Clink-enabled session raises the Clink history event. The Lua hook encodes current working directory and command, then appends to the same shared log.

### 28.5 PowerShell execution

PowerShell history returns the latest command ID and text after prompt execution. The profile hook writes the command as another encoded line.

---

## 29. Glossary

| Term | Meaning |
|---|---|
| Archive | Collection of command records and their metadata |
| Capture adapter | Shell-specific mechanism that observes command input |
| Clink | Enhanced Command Prompt with Lua and history hooks |
| DTO | Data transfer/read model object |
| Encoded line | Tab-separated line containing Base64 fields |
| Ingestion | Reading and decoding log lines into SQLite |
| JDBC | Java Database Connectivity API |
| History adapter | Converts local Bash history lines into typed catalog entries |
| ObservableList | JavaFX collection that can notify UI controls of changes |
| Repository | Persistence abstraction/implementation for database operations |
| WAL | SQLite write-ahead logging mode |
| Working directory | Shell current directory at command execution |

---

## 30. Final Technical Summary

The application is a local, shell-to-SQLite command archive with a JavaFX viewer. Its essential data contract is a Base64-protected tab-separated text line; shell-specific hooks append that contract, Java synchronization decodes it and stores it in SQLite, and JavaFX lists and inspects it by date.

The implementation is clear enough for maintenance and extension, but it should not yet be treated as a finalized enterprise/history-security product. The highest-impact improvements are exit-status persistence, strict/standard timestamps, shell/source metadata, incremental synchronization, background database work, tests, secret handling, and JavaFX-native packaging.
