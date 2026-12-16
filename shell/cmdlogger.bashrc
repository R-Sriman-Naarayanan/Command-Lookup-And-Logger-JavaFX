# Single-source Bash command logger for JavaFX + SQLite viewer
# Add `source /path/to/javafx-cmd-logger/shell/cmdlogger.bashrc` to ~/.bashrc

CMDLOGGER_DIR="${CMDLOGGER_DIR:-$HOME/.local/share/cmdlogger}"
CMDLOGGER_LOG_FILE="${CMDLOGGER_LOG_FILE:-$CMDLOGGER_DIR/commands.log}"
CMDLOGGER_JAR="${CMDLOGGER_JAR:-}"
CMDLOGGER_INGEST_LIVE="${CMDLOGGER_INGEST_LIVE:-0}"

__cmdlogger_capture_debug() {
    # Skip empty commands, subshell/PROMPT_COMMAND internals, and our own hook helper
    if [[ -z "${BASH_COMMAND:-}" ]]; then
        return
    fi
    if [[ "$BASH_COMMAND" == *"__cmdlogger_"* ]]; then
        return
    fi
    if [[ -n "${PROMPT_COMMAND:-}" && "$BASH_COMMAND" == "$PROMPT_COMMAND" ]]; then
        return
    fi

    # Capture the top-level command entered by the user before subcommands overwrite it
    if [[ -z "${__CMDLOGGER_PENDING_CMD:-}" && "${BASH_SUBSHELL:-0}" -eq 0 ]]; then
        __CMDLOGGER_PENDING_CMD="$BASH_COMMAND"
    fi
}

__cmdlogger_on_prompt() {
    local exit_code=$?
    local cmd="${__CMDLOGGER_PENDING_CMD:-}"
    unset __CMDLOGGER_PENDING_CMD

    # Record all entered commands, including failed commands

    # Ignore blank / whitespace-only commands
    local trimmed="${cmd#"${cmd%%[![:space:]]*}"}"
    trimmed="${trimmed%"${trimmed##*[![:space:]]}"}"
    if [[ -z "$trimmed" ]]; then
        return
    fi

    # Ignore logging commands themselves
    if [[ "$trimmed" == __cmdlogger_* ]]; then
        return
    fi

    mkdir -p "$CMDLOGGER_DIR"

    # Local ISO-8601 timestamp with offset, e.g., 2026-12-16T19:06:00+05:30
    local iso_ts
    iso_ts="$(date '+%Y-%m-%dT%H:%M:%S%:z')"

    local b64_cwd b64_cmd log_line
    b64_cwd="$(printf '%s' "$PWD" | base64 -w 0)"
    b64_cmd="$(printf '%s' "$cmd" | base64 -w 0)"
    log_line="${iso_ts}"$'	'"${exit_code}"$'	'"${b64_cwd}"$'	'"${b64_cmd}"

    # Atomic-ish append under an exclusive flock across concurrent terminals
    (
        flock -x 200
        printf '%s
' "$log_line" >> "$CMDLOGGER_LOG_FILE"
    ) 200>"${CMDLOGGER_LOG_FILE}.lock"

    # Optional immediate SQLite ingestion via CLI jar (never blocks or fails prompt)
    if [[ "$CMDLOGGER_INGEST_LIVE" == "1" && -n "$CMDLOGGER_JAR" && -f "$CMDLOGGER_JAR" ]]; then
        java -jar "$CMDLOGGER_JAR" --ingest-line "$log_line" >/dev/null 2>&1 || true
    fi
}

trap '__cmdlogger_capture_debug' DEBUG

if [[ -z "${PROMPT_COMMAND:-}" ]]; then
    PROMPT_COMMAND="__cmdlogger_on_prompt"
elif [[ "$PROMPT_COMMAND" != *"__cmdlogger_on_prompt"* ]]; then
    PROMPT_COMMAND="__cmdlogger_on_prompt; ${PROMPT_COMMAND#;}"
fi
