; Roku Terminal host server - Windows installer (NSIS 3, zlib license)
; Copyright (C) 2026 Roku Terminal contributors
; SPDX-License-Identifier: GPL-3.0-or-later
;
; Build:  scripts/build-windows-installer.sh  (or makensis packaging\windows\RokuTerminal.nsi
;         after staging files into packaging\windows\stage\ - see docs/DEVELOPER_GUIDE.md)
; Output: dist\RokuTerminal-Server-Setup.exe
;
; stage\ must contain: roku-terminal-server.jar, jre\ (Temurin 21 JRE for Windows x64),
;   native\windows-x86_64\rtconpty.exe, RokuTerminalService.exe (WinSW-x64), LICENSE.txt

Unicode true
!define APPNAME "Roku Terminal Server"
!ifndef VERSION
  !define VERSION "0.1.0"
!endif
Name "${APPNAME} ${VERSION}"
OutFile "..\..\dist\RokuTerminal-Server-Setup.exe"
InstallDir "$PROGRAMFILES64\RokuTerminal"
InstallDirRegKey HKLM "Software\RokuTerminal" "InstallDir"
RequestExecutionLevel admin
SetCompressor /SOLID lzma

!include "MUI2.nsh"
!include "x64.nsh"
!define MUI_ABORTWARNING
!insertmacro MUI_PAGE_LICENSE "stage\LICENSE.txt"
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_TEXT "Roku Terminal Server is installed.$\r$\n$\r$\nUse the Start menu entry 'Roku Terminal Server (console)' to run it and see the remote pairing password. Local-network TVs need no password."
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

Section "Roku Terminal Server (required)" SecCore
  SectionIn RO
  SetOutPath "$INSTDIR"
  File /r "stage\*.*"
  File "roku-terminal-server.cmd"
  File "start-server-background.cmd"
  File "RokuTerminalService.xml"
  WriteRegStr HKLM "Software\RokuTerminal" "InstallDir" "$INSTDIR"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\RokuTerminal" "DisplayName" "${APPNAME}"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\RokuTerminal" "DisplayVersion" "${VERSION}"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\RokuTerminal" "Publisher" "Roku Terminal contributors"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\RokuTerminal" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  CreateDirectory "$SMPROGRAMS\Roku Terminal"
  CreateShortcut "$SMPROGRAMS\Roku Terminal\Roku Terminal Server (console).lnk" "$INSTDIR\roku-terminal-server.cmd" "run"
  CreateShortcut "$SMPROGRAMS\Roku Terminal\Start server in background.lnk" "$INSTDIR\start-server-background.cmd"
  CreateShortcut "$SMPROGRAMS\Roku Terminal\Show pairing password.lnk" "$SYSDIR\cmd.exe" '/k "$INSTDIR\roku-terminal-server.cmd" password'
  CreateShortcut "$SMPROGRAMS\Roku Terminal\Server status.lnk" "$SYSDIR\cmd.exe" '/k "$INSTDIR\roku-terminal-server.cmd" status'
  CreateShortcut "$SMPROGRAMS\Roku Terminal\Stop server.lnk" "$INSTDIR\roku-terminal-server.cmd" "stop"
  CreateShortcut "$SMPROGRAMS\Roku Terminal\Uninstall.lnk" "$INSTDIR\Uninstall.exe"
SectionEnd

Section "Allow through Windows Firewall (private networks only)" SecFirewall
  nsExec::Exec 'netsh advfirewall firewall add rule name="Roku Terminal (TCP)" dir=in action=allow protocol=TCP localport=47621-47622 profile=private'
  nsExec::Exec 'netsh advfirewall firewall add rule name="Roku Terminal (discovery)" dir=in action=allow protocol=UDP localport=47620 profile=private'
SectionEnd

Section "Start automatically when I sign in" SecLogon
  ; Runs as the signed-in user (shells run as you). Stops when you sign out.
  nsExec::Exec 'schtasks /Create /F /TN "Roku Terminal Server" /SC ONLOGON /RL LIMITED /TR "\"$INSTDIR\jre\bin\javaw.exe\" -XX:+UseSerialGC -jar \"$INSTDIR\roku-terminal-server.jar\" run"'
SectionEnd

Section /o "Windows service (keeps running after sign-out)" SecService
  ; Asks for the account the service runs as. Use your own account so shells run as you.
  MessageBox MB_OK "A console window will ask for the Windows account the service should run as.$\r$\nEnter YOUR account (for example .\yourname) and its password, so terminals run as you.$\r$\nAvoid LocalSystem: it would give administrator-level SYSTEM shells."
  ExecWait '"$SYSDIR\cmd.exe" /c ""$INSTDIR\RokuTerminalService.exe" install /p && "$INSTDIR\RokuTerminalService.exe" start & pause"'
SectionEnd

LangString DESC_Core ${LANG_ENGLISH} "The server, a private Java runtime and the ConPTY helper."
LangString DESC_Fw ${LANG_ENGLISH} "Opens TCP 47621-47622 and UDP 47620 for private (home) networks only."
LangString DESC_Logon ${LANG_ENGLISH} "Starts the server in the background when you sign in (recommended)."
LangString DESC_Svc ${LANG_ENGLISH} "Installs a Windows service (WinSW). Needs your account password. Optional."
!insertmacro MUI_FUNCTION_DESCRIPTION_BEGIN
  !insertmacro MUI_DESCRIPTION_TEXT ${SecCore} $(DESC_Core)
  !insertmacro MUI_DESCRIPTION_TEXT ${SecFirewall} $(DESC_Fw)
  !insertmacro MUI_DESCRIPTION_TEXT ${SecLogon} $(DESC_Logon)
  !insertmacro MUI_DESCRIPTION_TEXT ${SecService} $(DESC_Svc)
!insertmacro MUI_FUNCTION_DESCRIPTION_END

Section "Uninstall"
  nsExec::Exec '"$INSTDIR\roku-terminal-server.cmd" stop'
  nsExec::Exec '"$INSTDIR\RokuTerminalService.exe" stop'
  nsExec::Exec '"$INSTDIR\RokuTerminalService.exe" uninstall'
  nsExec::Exec 'schtasks /Delete /F /TN "Roku Terminal Server"'
  nsExec::Exec 'netsh advfirewall firewall delete rule name="Roku Terminal (TCP)"'
  nsExec::Exec 'netsh advfirewall firewall delete rule name="Roku Terminal (discovery)"'
  RMDir /r "$SMPROGRAMS\Roku Terminal"
  RMDir /r "$INSTDIR"
  DeleteRegKey HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\RokuTerminal"
  DeleteRegKey HKLM "Software\RokuTerminal"
  ; Your settings, paired TVs and certificates stay in %APPDATA%\RokuTerminal (delete manually if wanted).
SectionEnd
