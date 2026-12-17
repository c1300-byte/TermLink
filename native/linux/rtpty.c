/*
 * rtpty - Roku Terminal pseudo-terminal helper for Linux / POSIX.
 *
 * Copyright (C) 2026 Roku Terminal contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Why this exists: Java SE has no API to allocate a pseudo-terminal, make it
 * the controlling terminal of a child process, or change its window size
 * (TIOCSWINSZ). This helper does exactly those three things and nothing else.
 *
 * Usage:  rtpty <cols> <rows> <cwd|-> <program> [args...]
 *
 * stdin  : framed control stream from the host server:
 *            1 byte type, 4 byte big-endian payload length, payload
 *            'D' data   -> written to the PTY master (keyboard input)
 *            'R' resize -> payload: u16 cols, u16 rows (big-endian)
 *            'S' signal -> payload: u8 signal number, sent to the child's
 *                          process group and the terminal foreground group
 * stdout : raw bytes read from the PTY master (terminal output)
 * exit   : child's exit status (128+signal if killed by a signal)
 *
 * If stdin reaches EOF (the server went away) the child receives SIGHUP,
 * then SIGKILL after 3 seconds, exactly like a closed terminal window.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pty.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

static pid_t child = -1;
static int master = -1;

typedef struct { unsigned char *d; size_t len, cap; } buf_t;

static void buf_append(buf_t *b, const unsigned char *p, size_t n) {
    if (b->len + n > b->cap) {
        size_t nc = b->cap ? b->cap * 2 : 4096;
        while (nc < b->len + n) nc *= 2;
        unsigned char *nd = realloc(b->d, nc);
        if (!nd) { perror("rtpty: realloc"); exit(70); }
        b->d = nd; b->cap = nc;
    }
    memcpy(b->d + b->len, p, n);
    b->len += n;
}

static void buf_consume(buf_t *b, size_t n) {
    memmove(b->d, b->d + n, b->len - n);
    b->len -= n;
}

static int write_all(int fd, const unsigned char *p, size_t n) {
    while (n > 0) {
        ssize_t w = write(fd, p, n);
        if (w < 0) {
            if (errno == EINTR) continue;
            if (errno == EAGAIN) { struct pollfd pf = { fd, POLLOUT, 0 }; poll(&pf, 1, 100); continue; }
            return -1;
        }
        p += w; n -= (size_t)w;
    }
    return 0;
}

static void send_signal(int sig) {
    if (child <= 0) return;
    pid_t fg = master >= 0 ? tcgetpgrp(master) : -1;
    if (fg > 0 && fg != child) kill(-fg, sig);
    if (kill(-child, sig) != 0) kill(child, sig);
}

static int status_to_code(int st) {
    if (WIFEXITED(st)) return WEXITSTATUS(st);
    if (WIFSIGNALED(st)) return 128 + WTERMSIG(st);
    return 1;
}

/* Process complete frames from the input buffer; returns 0 normally. */
static void handle_frames(buf_t *in, buf_t *to_master) {
    while (in->len >= 5) {
        uint32_t plen = ((uint32_t)in->d[1] << 24) | ((uint32_t)in->d[2] << 16) |
                        ((uint32_t)in->d[3] << 8) | (uint32_t)in->d[4];
        if (plen > (1u << 24)) { fprintf(stderr, "rtpty: oversized frame\n"); exit(65); }
        if (in->len < 5 + plen) return;
        unsigned char type = in->d[0];
        unsigned char *p = in->d + 5;
        if (type == 'D') {
            buf_append(to_master, p, plen);
        } else if (type == 'R' && plen >= 4) {
            struct winsize ws;
            memset(&ws, 0, sizeof ws);
            ws.ws_col = (unsigned short)((p[0] << 8) | p[1]);
            ws.ws_row = (unsigned short)((p[2] << 8) | p[3]);
            if (ws.ws_col > 0 && ws.ws_row > 0) ioctl(master, TIOCSWINSZ, &ws);
        } else if (type == 'S' && plen >= 1) {
            send_signal(p[0]);
        }
        buf_consume(in, 5 + plen);
    }
}

int main(int argc, char **argv) {
    if (argc < 5) {
        fprintf(stderr, "usage: rtpty <cols> <rows> <cwd|-> <program> [args...]\n");
        return 64;
    }
    struct winsize ws;
    memset(&ws, 0, sizeof ws);
    ws.ws_col = (unsigned short)atoi(argv[1]);
    ws.ws_row = (unsigned short)atoi(argv[2]);
    if (ws.ws_col == 0) ws.ws_col = 80;
    if (ws.ws_row == 0) ws.ws_row = 24;
    const char *cwd = argv[3];

    signal(SIGPIPE, SIG_IGN);
    child = forkpty(&master, NULL, NULL, &ws);
    if (child < 0) { perror("rtpty: forkpty"); return 71; }
    if (child == 0) {
        /* Child: forkpty made us a session leader with the PTY as controlling tty. */
        /* Reset every signal to its default and unblock all of them. When the server was started in the
         * background from a script (nohup/&/setsid), SIGINT and SIGQUIT arrive here ignored, and an ignored
         * signal stays ignored across exec - Ctrl+C would then not interrupt programs in the terminal. */
        for (int sig = 1; sig < NSIG; sig++) signal(sig, SIG_DFL);
        sigset_t none;
        sigemptyset(&none);
        sigprocmask(SIG_SETMASK, &none, NULL);
        if (strcmp(cwd, "-") != 0 && chdir(cwd) != 0) {
            fprintf(stderr, "rtpty: cannot change directory to %s: %s\r\n", cwd, strerror(errno));
        }
        execvp(argv[4], &argv[4]);
        fprintf(stderr, "rtpty: cannot execute %s: %s\r\n", argv[4], strerror(errno));
        _exit(127);
    }

    fcntl(master, F_SETFL, fcntl(master, F_GETFL) | O_NONBLOCK);
    buf_t in = {0}, to_master = {0};
    unsigned char rb[16384];
    int stdin_open = 1, child_done = 0, status = 0;
    struct timespec eof_at = {0, 0};

    for (;;) {
        if (!child_done) {
            pid_t r = waitpid(child, &status, WNOHANG);
            if (r == child) child_done = 1;
        }
        struct pollfd pf[2];
        int n = 0;
        pf[n].fd = master; pf[n].events = POLLIN | (to_master.len ? POLLOUT : 0); pf[n].revents = 0; n++;
        if (stdin_open) { pf[n].fd = 0; pf[n].events = POLLIN; pf[n].revents = 0; n++; }
        int pr = poll(pf, (nfds_t)n, child_done ? 50 : 200);
        if (pr < 0 && errno != EINTR) { perror("rtpty: poll"); break; }

        int master_eof = 0;
        if (pr > 0 && (pf[0].revents & (POLLIN | POLLHUP | POLLERR))) {
            ssize_t r = read(master, rb, sizeof rb);
            if (r > 0) {
                if (write_all(1, rb, (size_t)r) != 0) { stdin_open = 0; } /* server gone */
            } else if (r == 0 || (errno != EAGAIN && errno != EINTR)) {
                master_eof = 1; /* EIO: all slave fds closed */
            }
        }
        if (pr > 0 && (pf[0].revents & POLLOUT) && to_master.len) {
            ssize_t w = write(master, to_master.d, to_master.len);
            if (w > 0) buf_consume(&to_master, (size_t)w);
        }
        if (stdin_open && n > 1 && (pf[1].revents & (POLLIN | POLLHUP | POLLERR))) {
            ssize_t r = read(0, rb, sizeof rb);
            if (r > 0) {
                buf_append(&in, rb, (size_t)r);
                handle_frames(&in, &to_master);
            } else if (r == 0 || (errno != EAGAIN && errno != EINTR)) {
                stdin_open = 0;
                send_signal(SIGHUP);
                clock_gettime(CLOCK_MONOTONIC, &eof_at);
            }
        }
        if (!stdin_open && !child_done && eof_at.tv_sec) {
            struct timespec now; clock_gettime(CLOCK_MONOTONIC, &now);
            if (now.tv_sec - eof_at.tv_sec >= 3) { send_signal(SIGKILL); eof_at.tv_sec = 0; }
        }
        if (child_done && (master_eof || pr == 0)) break;
    }
    if (!child_done) waitpid(child, &status, 0);
    return status_to_code(status);
}
