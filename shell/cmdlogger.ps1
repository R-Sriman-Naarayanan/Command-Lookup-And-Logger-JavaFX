# Source this file from your PowerShell profile: . C:\path\to\cmdlogger.ps1

$script:CmdLoggerDir = if ($env:CMDLOGGER_DIR) { $env:CMDLOGGER_DIR } else { Join-Path $env:USERPROFILE '.local\share\cmdlogger' }
$script:CmdLoggerLog = if ($env:CMDLOGGER_LOG_FILE) { $env:CMDLOGGER_LOG_FILE } else { Join-Path $script:CmdLoggerDir 'commands.log' }
New-Item -ItemType Directory -Force -Path $script:CmdLoggerDir | Out-Null

function Write-CmdLoggerEntry {
    param([string]$Command, [int]$ExitCode)
    if ([string]::IsNullOrWhiteSpace($Command)) { return }
    $trimmed = $Command.Trim()
    $timestamp = [DateTimeOffset]::Now.ToString('yyyy-MM-ddTHH:mm:sszzz')
    $cwd = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes((Get-Location).Path))
    $encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($trimmed))
    $line = "$timestamp`t$ExitCode`t$cwd`t$encoded"
    [IO.File]::AppendAllText($script:CmdLoggerLog, $line + [Environment]::NewLine, [Text.UTF8Encoding]::new($false))
}

$script:__cmdloggerOriginalPrompt = $function:prompt
function global:prompt {
    $exitCode = if ($null -ne $global:LASTEXITCODE) { [int]$global:LASTEXITCODE } else { 0 }
    $last = Get-History -Count 1 -ErrorAction SilentlyContinue
    if ($last -and $last.Id -ne $script:__cmdloggerLastHistoryId) {
        $script:__cmdloggerLastHistoryId = $last.Id
        Write-CmdLoggerEntry -Command $last.CommandLine -ExitCode $exitCode
    }
    if ($script:__cmdloggerOriginalPrompt) { & $script:__cmdloggerOriginalPrompt } else { 'PS ' + (Get-Location) + '> ' }
}
