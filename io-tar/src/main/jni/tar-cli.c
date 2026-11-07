/* main is tar/src/tar.c inside the static tar library. This unit gives the executable a source file. */

#include <errno.h>
#include <signal.h>
#include <stdlib.h>
#include <sys/prctl.h>
#include <sys/types.h>
#include <unistd.h>

/* Must match TAR_PARENT_ENV in provider/.../filesystem/TarCliLaunch.kt. */
#define PARENT_ENV "SNAPSHOT_TAR_PARENT"

/*
 * ProcessBuilder cannot run code between fork and exec, so the compress-side tar sets its own
 * parent-death signal here, before main. The signal fires when the thread that forked tar exits;
 * callTarCli blocks that thread in waitFor() until tar ends. A parent that died before prctl
 * leaves getppid() != the recorded pid (a child subreaper may adopt the orphan, so 1 is not the test).
 */
__attribute__((constructor))
static void exit_with_parent(void) {
    const char *value = getenv(PARENT_ENV);
    if (value == NULL) return;
    char *end = NULL;
    errno = 0;
    const long parent = strtol(value, &end, 10);
    const int valid = errno == 0 && end != value && *end == '\0' && parent > 0;
    unsetenv(PARENT_ENV);
    if (!valid) _exit(127);
    if (prctl(PR_SET_PDEATHSIG, SIGTERM) != 0) _exit(127);
    if (getppid() != (pid_t) parent) _exit(127);
}
