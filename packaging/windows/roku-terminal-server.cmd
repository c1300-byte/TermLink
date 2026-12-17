@echo off
rem Roku Terminal host server - command line (run, stop, status, password, devices, revoke, clip ...)
setlocal
set "RT=%~dp0"
"%RT%jre\bin\java.exe" -XX:+UseSerialGC -jar "%RT%roku-terminal-server.jar" %*
