// geelysu — minimal su for the Geely head unit (Android 5.1, SELinux disabled).
// "geelysu --daemon" runs as root (started from install-recovery.sh at boot).
// "su [args]" (client) connects to abstract socket @geelysu, passes its stdin/out/err
// + argv; daemon checks caller uid (SO_PEERCRED) against an allow-list of package
// names (/system/etc/geelysu.allow, resolved via /data/system/packages.list),
// then forks a root shell on the caller's fds and returns the exit code.
#define _GNU_SOURCE
#include <stdio.h>
#include <stdarg.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <signal.h>
#include <time.h>
#include <fcntl.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <sys/stat.h>

#define SOCKNAME "geelysu"
#define ALLOW "/system/etc/geelysu.allow"
#define PKGLIST "/data/system/packages.list"
#define LOGF "/data/local/tmp/geelysu.log"
#define VERSION "1.0:GEELYSU"
#define MAXARGS 64

static void logmsg(const char *fmt, ...) {
    FILE *f = fopen(LOGF, "a"); if (!f) return;
    time_t t = time(NULL); char ts[32]; strftime(ts, sizeof ts, "%m-%d %H:%M:%S", localtime(&t));
    fprintf(f, "%s ", ts);
    va_list ap; va_start(ap, fmt); vfprintf(f, fmt, ap); va_end(ap);
    fputc('\n', f); fclose(f); chmod(LOGF, 0644);
}


static int sock_addr(struct sockaddr_un *a) {
    memset(a, 0, sizeof *a); a->sun_family = AF_UNIX;
    a->sun_path[0] = 0; memcpy(a->sun_path + 1, SOCKNAME, strlen(SOCKNAME));
    return offsetof(struct sockaddr_un, sun_path) + 1 + strlen(SOCKNAME);
}

static int uid_allowed(unsigned uid, char *who, size_t wl) {
    snprintf(who, wl, "uid %u", uid);
    if (uid == 0 || uid == 2000) { snprintf(who, wl, uid ? "shell" : "root"); return 1; }
    FILE *al = fopen(ALLOW, "r"); if (!al) return 0;
    char pkg[256]; int ok = 0;
    while (!ok && fgets(pkg, sizeof pkg, al)) {
        pkg[strcspn(pkg, " \r\n#")] = 0; if (!pkg[0]) continue;
        FILE *pl = fopen(PKGLIST, "r"); if (!pl) break;
        char line[1024];
        while (fgets(line, sizeof line, pl)) {
            char name[256]; unsigned u;
            if (sscanf(line, "%255s %u", name, &u) == 2 && u == uid && !strcmp(name, pkg)) {
                ok = 1; snprintf(who, wl, "%s(uid %u)", name, uid); break;
            }
        }
        fclose(pl);
    }
    fclose(al); return ok;
}

static int recv_all(int s, void *b, size_t n) { char *p = b; while (n) { ssize_t r = read(s, p, n); if (r <= 0) return -1; p += r; n -= r; } return 0; }
static int send_all(int s, const void *b, size_t n) { const char *p = b; while (n) { ssize_t r = write(s, p, n); if (r <= 0) return -1; p += r; n -= r; } return 0; }

static void serve(int c) {
    struct ucred cr; socklen_t cl = sizeof cr;
    if (getsockopt(c, SOL_SOCKET, SO_PEERCRED, &cr, &cl) < 0) { close(c); return; }
    // receive 3 fds
    int fds[3] = {-1,-1,-1};
    char dummy; struct iovec iov = { &dummy, 1 };
    char cbuf[CMSG_SPACE(sizeof(int) * 3)];
    struct msghdr m = {0}; m.msg_iov = &iov; m.msg_iovlen = 1; m.msg_control = cbuf; m.msg_controllen = sizeof cbuf;
    if (recvmsg(c, &m, 0) <= 0) { close(c); return; }
    struct cmsghdr *cm = CMSG_FIRSTHDR(&m);
    // Only copy if the control message really carries all 3 fds; a short/garbage
    // cmsg would otherwise make us read uninitialized fd values and dup2() them.
    if (cm && cm->cmsg_level == SOL_SOCKET && cm->cmsg_type == SCM_RIGHTS
        && cm->cmsg_len >= CMSG_LEN(sizeof fds))
        memcpy(fds, CMSG_DATA(cm), sizeof fds);
    int argc; if (recv_all(c, &argc, 4) || argc < 0 || argc > MAXARGS) goto out;
    char *argv[MAXARGS + 4]; int i;
    for (i = 0; i < argc; i++) {
        int l; if (recv_all(c, &l, 4) || l < 0 || l > 65536) goto out;
        argv[i] = calloc(1, l + 1); if (recv_all(c, argv[i], l)) goto out;
    }
    char who[300]; int ok = uid_allowed(cr.uid, who, sizeof who);
    logmsg("%s %s: %s%s", ok ? "ALLOW" : "DENY", who, argc > 1 ? argv[1] : "(shell)", argc > 2 ? " ..." : "");
    int code = 1;
    if (!ok) { if (fds[2] >= 0) dprintf(fds[2], "su: permission denied (uid %u not allowed)\n", cr.uid); send_all(c, &code, 4); goto out; }
    // build shell argv: handle -c CMD, -v/-V, 0/root, -/-l, --mount-master/-mm, -p
    char *sargv[MAXARGS + 4]; int sn = 0; sargv[sn++] = "sh";
    for (i = 1; i < argc; i++) {
        char *a = argv[i];
        if (!strcmp(a, "-c") || !strcmp(a, "--command")) {
            if (i + 1 < argc) { sargv[sn++] = "-c"; sargv[sn++] = argv[++i]; }
            // remaining args are joined into the command by most callers; ignore extras
            break;
        }
        // ignore: 0, root, -, -l, --login, -mm, --mount-master, -p, --preserve-environment, -s SHELL
        if (!strcmp(a, "-s") || !strcmp(a, "--shell")) { i++; continue; }
    }
    sargv[sn] = NULL;
    pid_t p = fork();
    if (p == 0) {
        setsid();
        for (i = 0; i < 3; i++) if (fds[i] >= 0) dup2(fds[i], i);
        for (i = 3; i < 1024; i++) if (i != c) close(i);
        close(c);
        setenv("PATH", "/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin", 1);
        setenv("HOME", "/data", 1); setenv("USER", "root", 1); setenv("LOGNAME", "root", 1);
        if (chdir("/") < 0) {}
        execv("/system/bin/sh", sargv);
        _exit(127);
    }
    for (i = 0; i < 3; i++) if (fds[i] >= 0) { close(fds[i]); fds[i] = -1; }
    int st = 0; if (p > 0 && waitpid(p, &st, 0) > 0) code = WIFEXITED(st) ? WEXITSTATUS(st) : 128 + WTERMSIG(st);
    send_all(c, &code, 4);
out:
    for (i = 0; i < 3; i++) if (fds[i] >= 0) close(fds[i]);
    close(c);
}

static int daemon_main(void) {
    if (getuid() != 0) { fprintf(stderr, "geelysu: daemon must run as root\n"); return 1; }
    signal(SIGPIPE, SIG_IGN); signal(SIGCHLD, SIG_DFL);
    int s = socket(AF_UNIX, SOCK_STREAM, 0); struct sockaddr_un a; int al = sock_addr(&a);
    if (bind(s, (struct sockaddr *)&a, al) < 0) { logmsg("daemon: bind failed (%s) - already running?", strerror(errno)); return 1; }
    listen(s, 16);
    if (fork() > 0) _exit(0); setsid();
    int dn = open("/dev/null", O_RDWR); dup2(dn, 0); dup2(dn, 1); dup2(dn, 2);
    logmsg("daemon started pid %d", getpid());
    for (;;) {
        int c = accept(s, NULL, NULL); if (c < 0) { if (errno == EINTR) continue; sleep(1); continue; }
        pid_t p = fork();
        if (p == 0) { close(s); if (fork() == 0) { serve(c); _exit(0); } _exit(0); }
        close(c); if (p > 0) waitpid(p, NULL, 0);
    }
}

int main(int argc, char **argv) {
    if (argc > 1 && !strcmp(argv[1], "--daemon")) return daemon_main();
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "-v") || !strcmp(argv[i], "--version")) { puts(VERSION); return 0; }
        if (!strcmp(argv[i], "-V")) { puts("1"); return 0; }
        if (!strcmp(argv[i], "-h") || !strcmp(argv[i], "--help")) { puts("usage: su [-c CMD]"); return 0; }
        if (!strcmp(argv[i], "-c")) break;
    }
    int s = socket(AF_UNIX, SOCK_STREAM, 0); struct sockaddr_un a; int al = sock_addr(&a);
    if (connect(s, (struct sockaddr *)&a, al) < 0) { fprintf(stderr, "su: root daemon not running\n"); return 1; }
    int fds[3] = {0, 1, 2}; char d = 0; struct iovec iov = { &d, 1 };
    char cbuf[CMSG_SPACE(sizeof fds)]; struct msghdr m = {0};
    m.msg_iov = &iov; m.msg_iovlen = 1; m.msg_control = cbuf; m.msg_controllen = sizeof cbuf;
    struct cmsghdr *cm = CMSG_FIRSTHDR(&m); cm->cmsg_level = SOL_SOCKET; cm->cmsg_type = SCM_RIGHTS;
    cm->cmsg_len = CMSG_LEN(sizeof fds); memcpy(CMSG_DATA(cm), fds, sizeof fds);
    if (sendmsg(s, &m, 0) < 0) { perror("su"); return 1; }
    send_all(s, &argc, 4);
    for (int i = 0; i < argc; i++) { int l = strlen(argv[i]); send_all(s, &l, 4); send_all(s, argv[i], l); }
    int code = 1; if (recv_all(s, &code, 4)) code = 1;
    return code;
}
