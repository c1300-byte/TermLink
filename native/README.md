# Native PTY helpers

Java SE cannot allocate a pseudo-terminal, make it a process's controlling terminal, change
its window size (Linux), or create a Windows pseudo console (ConPTY). These two small programs
do exactly that and nothing more; everything else stays in Java.

| Helper | Platform | API |
|---|---|---|
| `linux/rtpty.c` | Linux x86-64 (statically linked, runs on old and new distributions) | `forkpty`, `TIOCSWINSZ`, signals |
| `windows/rtconpty.c` | Windows 10 1809+ x86-64 | `CreatePseudoConsole`, `ResizePseudoConsole`, `ClosePseudoConsole` |

Protocol on the helper's stdin (from the server): `type(1) length(4, big-endian) payload` with
`D` = input bytes, `R` = resize (u16 cols, u16 rows), `S` = signal (u8: 1 hang-up, 2 interrupt,
9 kill, 15 terminate). Stdout = raw terminal output. Exit code = the shell's exit code. If the
server disappears (stdin EOF) the helper hangs up the shell.

Build: `./build.sh` (gcc for Linux; Zig — `pip install ziglang` — or mingw-w64 for Windows).
