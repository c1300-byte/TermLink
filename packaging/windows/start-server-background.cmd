@echo off
rem Starts the Roku Terminal server without a console window (keeps running after this window closes).
rem Stop it with:  roku-terminal-server stop
setlocal
set "RT=%~dp0"
start "" "%RT%jre\bin\javaw.exe" -XX:+UseSerialGC -jar "%RT%roku-terminal-server.jar" run
echo Roku Terminal server started in the background. Show the pairing password with: roku-terminal-server password
