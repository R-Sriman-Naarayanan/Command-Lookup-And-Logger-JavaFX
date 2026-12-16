#!/usr/bin/env bash
set -e

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BASHRC_LINE="source \"$PROJECT_DIR/shell/cmdlogger.bashrc\""

if command -v cmd.exe >/dev/null 2>&1; then
    win_profile="$(cmd.exe /d /c 'echo %USERPROFILE%' 2>/dev/null | tr -d '\r' | tail -n 1)"
    if command -v wslpath >/dev/null 2>&1 && [[ "$win_profile" == C:* ]]; then
        win_home="$(wslpath -u "$win_profile")"
        export_line="export CMDLOGGER_LOG_FILE=\"$win_home/.local/share/cmdlogger/commands.log\""
    fi
fi

if [[ -z "${export_line:-}" ]]; then
    export_line='export CMDLOGGER_LOG_FILE="$HOME/.local/share/cmdlogger/commands.log"'
fi

mkdir -p "$HOME"
touch "$HOME/.bashrc"
{
    grep -qF 'CMDLOGGER_LOG_FILE=' "$HOME/.bashrc" || printf '\n%s\n' "$export_line" >> "$HOME/.bashrc"
    grep -qF "$PROJECT_DIR/shell/cmdlogger.bashrc" "$HOME/.bashrc" || printf '%s\n' "$BASHRC_LINE" >> "$HOME/.bashrc"
}

mkdir -p "$(dirname "${CMDLOGGER_LOG_FILE:-$HOME/.local/share/cmdlogger/commands.log}")"
echo "WSL command logger installed. Restart WSL or run: source ~/.bashrc"
