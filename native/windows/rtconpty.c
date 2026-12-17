/*
 * rtconpty - Roku Terminal pseudo-console helper for Windows 10 1809+ / 11.
 *
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Why this exists: Java SE cannot create a Windows Pseudo Console (ConPTY).
 * This helper creates one, starts the shell attached to it and relays bytes.
 *
 * Usage:  rtconpty.exe <cols> <rows>
 *   Environment RTPTY_CMDLINE : full command line of the shell (required)
 *   Environment RTPTY_CWD     : working directory (optional)
 *   (passed through the environment to avoid Windows argument re-quoting)
 *
 * stdin/stdout framing is identical to the Linux helper (see rtpty.c):
 *   'D' data, 'R' resize (u16 cols, u16 rows), 'S' signal (u8):
 *      1 (SIGHUP)  -> ClosePseudoConsole: attached programs get CTRL_CLOSE_EVENT
 *      2 (SIGINT)  -> writes ETX (Ctrl+C) to the console input
 *      9/15        -> TerminateProcess
 */
#define WIN32_LEAN_AND_MEAN
#ifndef _WIN32_WINNT
#define _WIN32_WINNT 0x0A00
#endif
#include <windows.h>
#include <shellapi.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifndef PROC_THREAD_ATTRIBUTE_PSEUDOCONSOLE
#define PROC_THREAD_ATTRIBUTE_PSEUDOCONSOLE 0x00020016
#endif

typedef HRESULT (WINAPI *CreatePseudoConsole_t)(COORD, HANDLE, HANDLE, DWORD, void **);
typedef HRESULT (WINAPI *ResizePseudoConsole_t)(void *, COORD);
typedef void (WINAPI *ClosePseudoConsole_t)(void *);

static CreatePseudoConsole_t pCreate;
static ResizePseudoConsole_t pResize;
static ClosePseudoConsole_t pClose;

static void *hpc = NULL;
static volatile LONG pc_closed = 0;
static HANDLE in_write = NULL, out_read = NULL;
static PROCESS_INFORMATION pi;
static CRITICAL_SECTION pc_lock;

static void close_pc(void) {
    EnterCriticalSection(&pc_lock);
    if (!pc_closed && hpc) { pc_closed = 1; pClose(hpc); }
    LeaveCriticalSection(&pc_lock);
}

static void fail(const char *what) {
    char msg[512];
    snprintf(msg, sizeof msg, "rtconpty: %s failed (error %lu)\r\n", what, GetLastError());
    DWORD w; WriteFile(GetStdHandle(STD_ERROR_HANDLE), msg, (DWORD)strlen(msg), &w, NULL);
    ExitProcess(71);
}

static int read_exact(HANDLE h, unsigned char *p, DWORD n) {
    while (n > 0) {
        DWORD r = 0;
        if (!ReadFile(h, p, n, &r, NULL) || r == 0) return 0;
        p += r; n -= r;
    }
    return 1;
}

static DWORD WINAPI output_thread(LPVOID arg) {
    (void)arg;
    HANDLE out = GetStdHandle(STD_OUTPUT_HANDLE);
    unsigned char buf[16384];
    for (;;) {
        DWORD r = 0, w = 0;
        if (!ReadFile(out_read, buf, sizeof buf, &r, NULL) || r == 0) break;
        if (!WriteFile(out, buf, r, &w, NULL)) break;
    }
    return 0;
}

static DWORD WINAPI input_thread(LPVOID arg) {
    (void)arg;
    HANDLE in = GetStdHandle(STD_INPUT_HANDLE);
    unsigned char hdr[5];
    unsigned char *payload = NULL;
    DWORD cap = 0;
    for (;;) {
        if (!read_exact(in, hdr, 5)) break;
        DWORD len = ((DWORD)hdr[1] << 24) | ((DWORD)hdr[2] << 16) | ((DWORD)hdr[3] << 8) | hdr[4];
        if (len > (1u << 24)) break;
        if (len > cap) { free(payload); cap = len; payload = (unsigned char *)malloc(cap ? cap : 1); if (!payload) break; }
        if (len && !read_exact(in, payload, len)) break;
        if (hdr[0] == 'D') {
            DWORD w; if (!pc_closed) WriteFile(in_write, payload, len, &w, NULL);
        } else if (hdr[0] == 'R' && len >= 4) {
            COORD c; c.X = (SHORT)((payload[0] << 8) | payload[1]); c.Y = (SHORT)((payload[2] << 8) | payload[3]);
            EnterCriticalSection(&pc_lock);
            if (!pc_closed && c.X > 0 && c.Y > 0) pResize(hpc, c);
            LeaveCriticalSection(&pc_lock);
        } else if (hdr[0] == 'S' && len >= 1) {
            if (payload[0] == 1) close_pc();
            else if (payload[0] == 2) { unsigned char etx = 3; DWORD w; if (!pc_closed) WriteFile(in_write, &etx, 1, &w, NULL); }
            else if (payload[0] == 9 || payload[0] == 15) TerminateProcess(pi.hProcess, 1);
        }
    }
    /* Server went away: behave like a closed console window. */
    close_pc();
    if (WaitForSingleObject(pi.hProcess, 3000) == WAIT_TIMEOUT) TerminateProcess(pi.hProcess, 1);
    return 0;
}

int main(void) {
    int argc = 0;
    LPWSTR *argv = CommandLineToArgvW(GetCommandLineW(), &argc);
    if (!argv || argc < 3) {
        fputs("usage: rtconpty.exe <cols> <rows>  (RTPTY_CMDLINE, RTPTY_CWD in environment)\n", stderr);
        return 64;
    }
    COORD size; size.X = (SHORT)_wtoi(argv[1]); size.Y = (SHORT)_wtoi(argv[2]);
    if (size.X <= 0) size.X = 80;
    if (size.Y <= 0) size.Y = 24;

    static WCHAR cmdline[32768], cwd[32768];
    if (!GetEnvironmentVariableW(L"RTPTY_CMDLINE", cmdline, 32768)) { fputs("rtconpty: RTPTY_CMDLINE not set\n", stderr); return 64; }
    DWORD cwdlen = GetEnvironmentVariableW(L"RTPTY_CWD", cwd, 32768);
    SetEnvironmentVariableW(L"RTPTY_CMDLINE", NULL);
    SetEnvironmentVariableW(L"RTPTY_CWD", NULL);

    HMODULE k32 = GetModuleHandleW(L"kernel32.dll");
    pCreate = (CreatePseudoConsole_t)(void *)GetProcAddress(k32, "CreatePseudoConsole");
    pResize = (ResizePseudoConsole_t)(void *)GetProcAddress(k32, "ResizePseudoConsole");
    pClose = (ClosePseudoConsole_t)(void *)GetProcAddress(k32, "ClosePseudoConsole");
    if (!pCreate || !pResize || !pClose) {
        fputs("rtconpty: this Windows version has no ConPTY (requires Windows 10 1809 or newer)\n", stderr);
        return 69;
    }
    InitializeCriticalSection(&pc_lock);

    HANDLE in_read = NULL, out_write = NULL;
    if (!CreatePipe(&in_read, &in_write, NULL, 0)) fail("CreatePipe(in)");
    if (!CreatePipe(&out_read, &out_write, NULL, 0)) fail("CreatePipe(out)");
    HRESULT hr = pCreate(size, in_read, out_write, 0, &hpc);
    if (FAILED(hr)) { SetLastError((DWORD)hr); fail("CreatePseudoConsole"); }
    CloseHandle(in_read);
    CloseHandle(out_write);

    STARTUPINFOEXW si;
    ZeroMemory(&si, sizeof si);
    si.StartupInfo.cb = sizeof si;
    /* Without this the shell inherits OUR standard handles (the framed control pipe from
       the server) instead of the pseudo console, reads the raw protocol bytes and shows
       e.g. the frame type "D" instead of the typed command. NULL handles make the child
       use the pseudo console (same approach as node-pty). */
    si.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
    si.StartupInfo.hStdInput = NULL;
    si.StartupInfo.hStdOutput = NULL;
    si.StartupInfo.hStdError = NULL;
    SIZE_T attr_size = 0;
    InitializeProcThreadAttributeList(NULL, 1, 0, &attr_size);
    si.lpAttributeList = (LPPROC_THREAD_ATTRIBUTE_LIST)HeapAlloc(GetProcessHeap(), 0, attr_size);
    if (!si.lpAttributeList || !InitializeProcThreadAttributeList(si.lpAttributeList, 1, 0, &attr_size)) fail("InitializeProcThreadAttributeList");
    if (!UpdateProcThreadAttribute(si.lpAttributeList, 0, PROC_THREAD_ATTRIBUTE_PSEUDOCONSOLE, hpc, sizeof(hpc), NULL, NULL))
        fail("UpdateProcThreadAttribute");

    ZeroMemory(&pi, sizeof pi);
    if (!CreateProcessW(NULL, cmdline, NULL, NULL, FALSE,
                        EXTENDED_STARTUPINFO_PRESENT | CREATE_UNICODE_ENVIRONMENT,
                        NULL, cwdlen ? cwd : NULL, &si.StartupInfo, &pi)) {
        char msg[256];
        snprintf(msg, sizeof msg, "rtconpty: cannot start shell (error %lu)\r\n", GetLastError());
        DWORD w; WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), msg, (DWORD)strlen(msg), &w, NULL);
        return 127;
    }

    HANDLE th_out = CreateThread(NULL, 0, output_thread, NULL, 0, NULL);
    CreateThread(NULL, 0, input_thread, NULL, 0, NULL);

    WaitForSingleObject(pi.hProcess, INFINITE);
    DWORD code = 1;
    GetExitCodeProcess(pi.hProcess, &code);
    /* Closing the pseudo console flushes remaining output and breaks the pipe. */
    close_pc();
    WaitForSingleObject(th_out, 2000);
    DeleteProcThreadAttributeList(si.lpAttributeList);
    return (int)code;
}
