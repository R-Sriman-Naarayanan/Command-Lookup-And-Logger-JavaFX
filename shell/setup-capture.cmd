@echo off
setlocal
set "CLINK=C:\Program Files (x86)\clink\clink_x64.exe"
if exist "%CLINK%" (
  "%CLINK%" autorun install
  "%CLINK%" installscripts "%~dp0"
)
set "PSPROFILE=%USERPROFILE%\Documents\WindowsPowerShell\Microsoft.PowerShell_profile.ps1"
set "PSPROFILE7=%USERPROFILE%\Documents\PowerShell\Microsoft.PowerShell_profile.ps1"
for %%P in ("%PSPROFILE7%" "%PSPROFILE%") do (
  if not exist "%%~P" mkdir "%%~dpP" >nul 2>&1 & type nul >> "%%~P"
  findstr /L /C:"cmdlogger.ps1" "%%~P" >nul || echo . "C:\Linux Command History Helper\javafx-cmd-logger\shell\cmdlogger.ps1" >> "%%~P"
)
echo Capture hooks configured. Open a new CMD or PowerShell window.
