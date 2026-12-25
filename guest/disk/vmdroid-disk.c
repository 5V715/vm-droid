/* Asks the phone for the key of the encrypted data disk, early in the boot.
 *
 * Usage: vmdroid-disk vsock|port|fd=<number> <script>
 *
 * Owns the stream to the phone and its messages. The work on the disk is done by the script
 * (disk.sh), one step per call. Ends with code 0 once the disk is open and ready to boot from.
 *
 * vsock is what the phone uses. port is a virtio serial port, for the tests in QEMU. fd is an open
 * socket, for test_protocol.py.
 *
 * Messages: u8 type, u32 BE length, payload. The types are listed below.
 *
 * Keys reach the script through pipes only: file descriptor 3 has the key that opens the disk,
 * 4 one that is to be added. They are never in an argument, the environment, a file or the log.
 */
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#include <linux/vm_sockets.h>

enum { STATE = 24, FORMAT = 25, UNLOCK = 26, PROGRESS = 27, RESULT = 28, RECOVER = 29 };
enum { DISK_KEY = 64, RECOVERY_KEY_MAX = 64, VSOCK_PORT = 7003 };
#define MAX_MESSAGE (8u * 1024 * 1024)
#define PORT_DEVICE "/dev/virtio-ports/vmdroid.disk"
#define WRITE_TIMEOUT_MS 10000

struct key { const uint8_t *data; size_t length; };
static const struct key no_key;

static const char *script;
static int phone = -1;     /* the stream, or -1 once the phone has left */
static uint8_t message[2 + DISK_KEY + 2 + RECOVERY_KEY_MAX]; /* the longest valid payload; holds keys */
static char state[16];     /* what the script last said about the disk */
static char problem[200];  /* why the last step failed, for the phone */
static int percent;        /* last progress sent, or -1 */

static void copy_text(char *target, size_t size, const char *text) {
    size_t length = strnlen(text, size - 1);
    memmove(target, text, length);
    target[length] = 0;
}

static void say(const char *text) { fprintf(stderr, "vmdroid: %s\n", text); }

static void pause_ms(long ms) { nanosleep(&(struct timespec){ms / 1000, ms % 1000 * 1000000}, NULL); }

/* Says every 30 seconds that nothing happens without the phone. Called after each wait. The tests
 * do not want to wait that long. */
static void still_waiting(void) {
    static time_t last;
    static int interval;
    if (!interval) {
        const char *setting = getenv("VMDROID_WAIT_SECONDS");
        interval = setting ? atoi(setting) : 0;
        if (interval < 1) interval = 30;
    }
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    if (last && now.tv_sec - last < interval) return;
    last = now.tv_sec;
    say("waiting for the phone to open the disk");
}

/* ---------------------------------------------------------------- the stream */

static void hang_up(void) {
    if (phone >= 0) close(phone);
    phone = -1;
}

/* Returns 0 if the phone left first. */
static int receive(uint8_t *data, size_t length) {
    while (length) {
        if (phone < 0) return 0;
        struct pollfd p = {phone, POLLIN, 0};
        if (poll(&p, 1, -1) < 0 && errno == EINTR) continue;
        ssize_t n = p.revents & POLLIN ? read(phone, data, length) : 0;
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) {
            hang_up();
            return 0;
        }
        data += n;
        length -= n;
    }
    return 1;
}

static void skip(uint32_t length) {
    uint8_t waste[4096];
    while (length && phone >= 0) {
        uint32_t part = length < sizeof waste ? length : sizeof waste;
        receive(waste, part);
        length -= part;
    }
    explicit_bzero(waste, sizeof waste); /* a key may have been in a message of the wrong length */
}

/* A phone that left or does not read must not stop an install, so errors only end the talk. */
static void transmit(uint8_t type, const void *payload, uint32_t length) {
    uint8_t data[5 + sizeof problem] = {type, length >> 24, length >> 16, length >> 8, length};
    if (length > sizeof data - 5) return;
    if (length) memcpy(data + 5, payload, length);
    for (size_t sent = 0, all = 5 + length; sent < all;) {
        if (phone < 0) return;
        struct pollfd p = {phone, POLLOUT, 0};
        int ready = poll(&p, 1, WRITE_TIMEOUT_MS);
        if (ready < 0 && errno == EINTR) continue;
        ssize_t n = ready > 0 && !(p.revents & (POLLHUP | POLLERR)) ? write(phone, data + sent, all - sent) : 0;
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) hang_up();
        else sent += n;
    }
}

static void transmit_text(uint8_t type, const char *text) { transmit(type, text, strlen(text)); }

static void progress(int value) {
    if (value <= percent) return;
    percent = value;
    uint8_t byte = value;
    transmit(PROGRESS, &byte, 1);
}

/* ---------------------------------------------------------------- the script */

/* The script says "blank" or "locked", "error: <reason>", or anything with a percentage in it,
 * which is how rsync reports its progress. */
static void script_line(char *line) {
    if (!strncmp(line, "error: ", 7)) {
        copy_text(problem, sizeof problem, line + 7);
        for (char *c = problem; *c; c++)
            if (*c < ' ' || *c > '~') *c = '?';
    } else if (!strcmp(line, "blank") || !strcmp(line, "locked")) {
        copy_text(state, sizeof state, line);
    } else {
        char *sign = strchr(line, '%'), *digits = sign;
        while (digits && digits > line && digits[-1] >= '0' && digits[-1] <= '9') digits--;
        if (digits == sign || sign - digits > 3) return;
        int value = atoi(digits);
        progress(value < 99 ? value : 99); /* 100 is sent when everything is on the disk */
    }
}

/* A pipe that already holds the key and then ends. Keys are far smaller than a pipe. */
static int key_pipe(struct key key) {
    int ends[2];
    if (pipe2(ends, O_CLOEXEC)) return -1;
    ssize_t n = write(ends[1], key.data, key.length);
    close(ends[1]);
    if (n == (ssize_t)key.length) return ends[0];
    close(ends[0]);
    return -1;
}

static void run_child(const char *step, int output, int opening, int added) {
    /* Moved out of the way first: they may themselves be 3 or 4. */
    output = fcntl(output, F_DUPFD_CLOEXEC, 10);
    if (opening >= 0) opening = fcntl(opening, F_DUPFD_CLOEXEC, 10);
    if (added >= 0) added = fcntl(added, F_DUPFD_CLOEXEC, 10);
    close(3);
    close(4);
    int null = open("/dev/null", O_RDONLY | O_CLOEXEC);
    if (output < 0 || null < 0 || dup2(null, 0) < 0 || dup2(output, 1) < 0) _exit(126);
    if (null > 2) close(null);
    if (opening >= 0 && dup2(opening, 3) < 0) _exit(126);
    if (added >= 0 && dup2(added, 4) < 0) _exit(126);
    signal(SIGPIPE, SIG_DFL);
    execl(script, script, step, (char *)NULL);
    _exit(127);
}

/* Returns 1 if the step worked. Otherwise `problem` says why it did not. */
static int run(const char *step, struct key opening, struct key added) {
    int output[2], status = 0, a = -1, b = -1;
    problem[0] = 0;
    fflush(NULL);
    if (pipe2(output, O_CLOEXEC)) goto broken;
    if ((opening.length && (a = key_pipe(opening)) < 0) || (added.length && (b = key_pipe(added)) < 0)) {
        close(output[0]);
        close(output[1]);
        goto broken;
    }
    pid_t child = fork();
    if (child == 0) run_child(step, output[1], a, b);
    if (a >= 0) close(a);
    if (b >= 0) close(b);
    a = -1;
    close(output[1]);

    char line[256];
    size_t length = 0;
    for (;;) {
        char part[512];
        ssize_t n = read(output[0], part, sizeof part);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) break;
        for (ssize_t i = 0; i < n; i++) {
            if (part[i] == '\r' || part[i] == '\n') {
                line[length] = 0;
                script_line(line);
                length = 0;
            } else if (length < sizeof line - 1 && part[i]) {
                line[length++] = part[i];
            }
        }
    }
    close(output[0]);
    if (child < 0) goto broken;
    while (waitpid(child, &status, 0) < 0 && errno == EINTR) {}
    if (WIFEXITED(status) && !WEXITSTATUS(status)) return 1;
    if (!problem[0])
        snprintf(problem, sizeof problem, "the disk step \"%s\" failed with code %d", step,
                 WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status));
    return 0;

broken:
    if (a >= 0) close(a);
    snprintf(problem, sizeof problem, "the disk step \"%s\" could not start", step);
    return 0;
}

static int read_state(void) {
    state[0] = 0;
    if (!run("state", no_key, no_key)) return 0;
    if (state[0]) return 1;
    snprintf(problem, sizeof problem, "the state of the disk is unknown");
    return 0;
}

/* ---------------------------------------------------------------- the requests */

/* Takes `u16 length, key` off the front of the payload. */
static int take_key(const uint8_t **at, size_t *left, struct key *key) {
    if (*left < 2) return 0;
    size_t length = (*at)[0] << 8 | (*at)[1];
    if (length > *left - 2) return 0;
    *key = (struct key){*at + 2, length};
    *at += 2 + length;
    *left -= 2 + length;
    return 1;
}

static int format(size_t length) {
    const uint8_t *at = message;
    struct key disk, recovery;
    if (!take_key(&at, &length, &disk) || !take_key(&at, &length, &recovery) || length
        || disk.length != DISK_KEY || !recovery.length || recovery.length > RECOVERY_KEY_MAX) {
        snprintf(problem, sizeof problem, "malformed format message");
        return -1;
    }
    if (!run("format", disk, no_key) || !run("add-recovery", disk, recovery) || !run("open", disk, no_key)) return 0;
    progress(0);
    return run("install", no_key, no_key);
}

static int unlock(size_t length) {
    struct key disk = {message, length};
    if (length != DISK_KEY) {
        snprintf(problem, sizeof problem, "malformed unlock message");
        return -1;
    }
    return run("open", disk, no_key) && run("boot", no_key, no_key);
}

static int recover(size_t length) {
    const uint8_t *at = message;
    struct key recovery, disk;
    if (!take_key(&at, &length, &recovery) || !take_key(&at, &length, &disk) || length
        || !recovery.length || recovery.length > RECOVERY_KEY_MAX || (disk.length && disk.length != DISK_KEY)) {
        snprintf(problem, sizeof problem, "malformed recovery message");
        return -1;
    }
    /* The key is replaced last. If anything before that fails, the phone hears an error and the
     * disk still has the old key. */
    if (!run("open-recovery", recovery, no_key) || !run("boot", no_key, no_key)) return 0;
    return !disk.length || (run("drop-key", recovery, no_key) && run("add-key", recovery, disk));
}

/* Decides from the header alone whether a message is acceptable now. */
static int acceptable(uint8_t type, uint32_t length) {
    int blank = !strcmp(state, "blank");
    problem[0] = 0;
    if (length > MAX_MESSAGE)
        snprintf(problem, sizeof problem, "a message of %u bytes is too large", length);
    else if (type != FORMAT && type != UNLOCK && type != RECOVER)
        snprintf(problem, sizeof problem, "unexpected message %u", type);
    else if (type == FORMAT && !blank)
        snprintf(problem, sizeof problem, "the disk is not blank");
    else if (type != FORMAT && blank)
        snprintf(problem, sizeof problem, "the disk is blank");
    else if (length > sizeof message)
        snprintf(problem, sizeof problem, "message %u has the wrong length", type);
    return !problem[0];
}

static int phone_left_within(int ms) {
    struct pollfd p = {phone, POLLRDHUP, 0};
    return poll(&p, 1, ms) > 0;
}

/* Talks with one phone. Returns 1 when the disk is ready, 0 if the phone left before that. */
static int serve(void) {
    char told[sizeof problem] = "";
    int known = 0;     /* whether `state` is still true */
    uint32_t rest = 0; /* what is left of a refused message */
    while (phone >= 0) {
        if (!known && !read_state()) {
            /* Never taken for a blank disk. Said once, then tried again until it changes. */
            if (strcmp(told, problem)) {
                say(problem);
                transmit_text(RESULT, problem);
                copy_text(told, sizeof told, problem);
            }
            if (phone >= 0 && phone_left_within(3000)) hang_up();
            continue;
        }
        known = 1;
        transmit_text(STATE, state);
        /* Refused messages are answered first and skipped afterwards, so that a header with an
         * absurd length gets its answer, and the next message is still found. */
        skip(rest);
        rest = 0;

        uint8_t header[5];
        if (!receive(header, sizeof header)) return 0;
        uint32_t length = (uint32_t)header[1] << 24 | header[2] << 16 | header[3] << 8 | header[4];
        int result = -1;
        if (acceptable(header[0], length)) {
            percent = -1;
            if (receive(message, length))
                result = header[0] == FORMAT ? format(length) : header[0] == UNLOCK ? unlock(length) : recover(length);
            explicit_bzero(message, sizeof message);
        } else {
            rest = length;
        }
        if (result == 1) {
            if (percent >= 0) progress(100);
            transmit(RESULT, NULL, 0);
            return 1;
        }
        if (result == 0) {
            char reason[sizeof problem];
            memcpy(reason, problem, sizeof reason);
            run("close", no_key, no_key); /* whatever the failed steps left open */
            memcpy(problem, reason, sizeof reason);
            known = 0;
        }
        if (phone >= 0) say(problem);
        transmit_text(RESULT, problem);
    }
    return 0;
}

/* ---------------------------------------------------------------- waiting for the phone */

/* A port has no connections, only the news whether someone holds the other end. */
static void wait_on_port(void) {
    for (;; pause_ms(200)) {
        still_waiting();
        if (phone < 0) phone = open(PORT_DEVICE, O_RDWR | O_CLOEXEC | O_NOCTTY);
        struct pollfd p = {phone, 0, 0};
        if (phone >= 0 && poll(&p, 1, 0) == 0) return;
    }
}

static int listen_vsock(void) {
    struct sockaddr_vm address = {.svm_family = AF_VSOCK, .svm_cid = VMADDR_CID_ANY, .svm_port = VSOCK_PORT};
    int server = socket(AF_VSOCK, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (server >= 0 && !bind(server, (struct sockaddr *)&address, sizeof address) && !listen(server, 4)) return server;
    /* Said once per reason: the module may just not be loaded yet, and this is tried every second. */
    static int said;
    int reason = errno;
    if (server >= 0) close(server);
    if (reason != said) {
        fprintf(stderr, "vmdroid: cannot listen for the phone: %s\n", strerror(reason));
        said = reason;
    }
    return -1;
}

static void wait_on_vsock(void) {
    static int server = -1;
    for (;;) {
        still_waiting();
        if (server < 0 && (server = listen_vsock()) < 0) {
            pause_ms(1000);
            continue;
        }
        struct pollfd p = {server, POLLIN, 0};
        if (poll(&p, 1, 5000) <= 0) continue;
        struct sockaddr_vm peer = {0};
        socklen_t size = sizeof peer;
        int client = accept4(server, (struct sockaddr *)&peer, &size, SOCK_CLOEXEC);
        if (client < 0) continue;
        /* Only the phone itself. Its other VMs and programs in this one have other numbers. */
        if (size == sizeof peer && peer.svm_family == AF_VSOCK && peer.svm_cid == VMADDR_CID_HOST) {
            phone = client;
            return;
        }
        close(client);
    }
}

int main(int argc, char **argv) {
    if (argc != 3) {
        fprintf(stderr, "usage: vmdroid-disk vsock|port|fd=<number> <script>\n");
        return 2;
    }
    const char *way = argv[1];
    script = argv[2];
    signal(SIGPIPE, SIG_IGN);

    if (!strncmp(way, "fd=", 3)) {
        phone = atoi(way + 3);
        fcntl(phone, F_SETFD, FD_CLOEXEC);
        return !serve();
    }
    int port = !strcmp(way, "port");
    if (!port && strcmp(way, "vsock")) {
        fprintf(stderr, "vmdroid-disk: unknown way \"%s\"\n", way);
        return 2;
    }
    do {
        port ? wait_on_port() : wait_on_vsock();
        say("the phone is here");
    } while (!serve());
    say("the disk is open");
    return 0; /* closes the stream */
}
