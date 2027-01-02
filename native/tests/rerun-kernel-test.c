/* Run through native/tests/rerun-kernel-test.sh, which extracts the code from the patch. */
#define _POSIX_C_SOURCE 200809L

#include <errno.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/types.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <unistd.h>

/* The patch's real is_kernel_older_than(), with uname(2) answered by the test. */
static const char *fake_release = "";
static int fake_uname_fails, fake_uname_calls;

static int fake_uname(struct utsname *buf)
{
	fake_uname_calls++;
	if (fake_uname_fails) {
		errno = ENOSYS;
		return -1;
	}
	memset(buf, 0, sizeof(*buf));
	snprintf(buf->release, sizeof(buf->release), "%s", fake_release);
	return 0;
}

#define uname fake_uname
#include "is_kernel.inc"
#undef uname

static int failures;

static void expect(const char *what, bool want)
{
	if (is_kernel_older_than(5, 2) != want) {
		fprintf(stderr, "rerun kernel FAIL: %s: want %d\n", what, want);
		_exit(1);
	}
}

static void calls(const char *what, int want)
{
	if (fake_uname_calls != want) {
		fprintf(stderr, "rerun kernel FAIL: %s: uname calls %d, want %d\n",
			what, fake_uname_calls, want);
		_exit(1);
	}
}

/* Run @body in a fresh process so the function's static cache starts empty. */
static void in_child(void (*body)(void))
{
	pid_t pid = fork();
	int status = 0;

	if (pid == 0) {
		body();
		_exit(0);
	}
	if (pid < 0 || waitpid(pid, &status, 0) < 0
	    || !WIFEXITED(status) || WEXITSTATUS(status) != 0)
		failures++;
}

static const char *release;
static bool want_older;

static void one_release(void)
{
	fake_release = release;
	expect(release, want_older);
	calls(release, 1);
}

static void twice_case(void)
{
	fake_release = release;
	expect(release, want_older);
	expect("asked twice", want_older);
	calls("asked twice", 1);
}

static void uname_failure(void)
{
	fake_release = "4.14.0";
	fake_uname_fails = 1;
	expect("uname failure", false);
	expect("uname failure is retried", false);
	calls("uname failure", 2);
	fake_uname_fails = 0;
	expect("4.14.0 after uname recovers", true);
	expect("4.14.0 is cached", true);
	calls("4.14.0 after uname recovers", 3);
}

/* A malformed release stays unknown: it is retried and a later valid one is picked up. */
static void malformed_then_valid(void)
{
	fake_release = release;
	expect("malformed first", false);
	expect("malformed retried", false);
	calls("malformed retried", 2);
	fake_release = "4.14.357-openela-perf";
	expect("valid after malformed", true);
	expect("valid after malformed is cached", true);
	calls("valid after malformed", 3);
}

int main(void)
{
	static const struct {
		const char *release;
		bool older;
	} matrix[] = {
		{"4.14.357-openela-perf", true}, {"4.19", true}, {"5.1", true},
		{"5.2", false}, {"5.2.0-rc1", false}, {"5.10.0", false},
		{"6.6", false}, {"10.0", false}, {"3.18", true},
		{"", false}, {"android", false}, {"5", false},
		{"5.", false}, {"5.-1", false}, {"0.0", false}, {"-1.-1", false},
	};
	static const char *const malformed[] = {"", "android", "5", "5.", "5.-1", "0.0", "-1.-1"};
	size_t i;

	for (i = 0; i < sizeof matrix / sizeof *matrix; i++) {
		release = matrix[i].release;
		want_older = matrix[i].older;
		in_child(one_release);
	}
	in_child(uname_failure);
	for (i = 0; i < 2; i++) {
		release = i == 0 ? "4.14.357-openela-perf" : "5.10.0";
		want_older = i == 0;
		in_child(twice_case);
	}
	for (i = 0; i < sizeof malformed / sizeof *malformed; i++) {
		release = malformed[i];
		in_child(malformed_then_valid);
	}

	if (failures != 0) {
		fprintf(stderr, "rerun kernel: %d case(s) failed\n", failures);
		return 1;
	}
	puts("rerun kernel ok");
	return 0;
}
