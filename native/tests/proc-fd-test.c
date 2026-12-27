/* What a program gets when it reopens one of its own descriptors through /proc/self/fd/N under
 * proot's fake root. Run through native/tests/proc-fd-test.sh. */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <unistd.h>

#define CHECK(ok) do { if (!(ok)) { \
	fprintf(stderr, "proc-fd-test.c:%d: %s (%s)\n", __LINE__, #ok, strerror(errno)); exit(1); } } while (0)

static int reopen(int fd, int flags)
{
	char path[64];
	snprintf(path, sizeof(path), "/proc/self/fd/%d", fd);
	return open(path, flags | O_CLOEXEC, 0600);
}

/* fd is a new, empty, writable file. */
static void check_file(int fd, int can_read)
{
	char text[16] = "";
	CHECK(fd >= 0 && write(fd, "hello", 5) == 5);

	/* Read-only means read-only, with an offset of its own. Chromium checks both of these
	 * before it shares memory with another process. */
	int readonly = reopen(fd, O_RDONLY);
	CHECK(readonly >= 0);
	CHECK((fcntl(readonly, F_GETFL) & O_ACCMODE) == O_RDONLY);
	CHECK(mmap(NULL, 5, PROT_READ | PROT_WRITE, MAP_SHARED, readonly, 0) == MAP_FAILED);
	CHECK(read(readonly, text, sizeof(text)) == 5 && memcmp(text, "hello", 5) == 0);

	/* A log that links to /dev/stdout goes on at the same place as the descriptor. */
	int log = reopen(fd, O_WRONLY | O_APPEND | O_CREAT);
	CHECK(log >= 0 && write(log, " log", 4) == 4);
	CHECK(lseek(fd, 0, SEEK_CUR) == 9);
	if (can_read)
		CHECK(pread(fd, text, sizeof(text), 0) == 9 && memcmp(text, "hello log", 9) == 0);
	close(log);
	close(readonly);
	close(fd);
}

static void *check_all(void *unused)
{
	(void) unused;
	unlink("file");
	check_file(open("file", O_RDWR | O_CREAT | O_EXCL, 0600), 1);
	unlink("file");
	check_file(open("file", O_WRONLY | O_CREAT | O_EXCL, 0600), 0);
	unlink("file");
	check_file(open("file", O_RDWR | O_CREAT | O_EXCL, 0), 1); /* root ignores the mode */
	check_file(memfd_create("memfd", MFD_CLOEXEC), 1);

	/* A file that has no name any more. */
	unlink("file");
	int gone = open("file", O_RDWR | O_CREAT | O_EXCL, 0600);
	unlink("file");
	check_file(gone, 1);

	/* The kernel does not open a socket by its path (ENXIO), so this one is still a dup(). */
	int pair[2];
	CHECK(socketpair(AF_UNIX, SOCK_STREAM, 0, pair) == 0);
	int again = reopen(pair[0], O_RDONLY);
	CHECK(again >= 0 && write(again, "x", 1) == 1);
	close(again);
	close(pair[0]);
	close(pair[1]);
	return NULL;
}

int main(void)
{
	CHECK(geteuid() == 0); /* the patched code runs only with fake root */
	check_all(NULL);
	/* In a thread, /proc/self/fd becomes /proc/<thread id>/fd. */
	pthread_t thread;
	CHECK(pthread_create(&thread, NULL, check_all, NULL) == 0 && pthread_join(thread, NULL) == 0);
	puts("proc-fd ok");
	return 0;
}
