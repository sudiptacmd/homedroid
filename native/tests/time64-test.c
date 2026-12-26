/* Run through native/tests/time64-test.sh, which extracts the code from the patch. */
#include <assert.h>
#include <stdio.h>
#include "time64.h"

/* Exercise the actual ARM switch case with a synthetic guest stack. */
enum { AT_NULL = 0, AT_IGNORE = 1, AT_RANDOM = 25, AT_SYSINFO_EHDR = 33 };
typedef struct { uint32_t type, value; } Aux;

static void check_auxv(int hide)
{
	Aux stack[] = {{AT_SYSINFO_EHDR, 0xf0000000}, {AT_RANDOM, 123}, {AT_NULL, 0}};
	for (Aux *vector = stack; vector->type != AT_NULL; vector++) {
		switch (vector->type) {
#define ARCH_ARM_EABI 1
#define getenv(key) (hide && !strcmp(key, "PROOT_NO_VDSO") ? "1" : NULL)
#include "auxv.inc"
#undef getenv
#undef ARCH_ARM_EABI
		default: break;
		}
	}
	assert(stack[0].type == (hide ? AT_IGNORE : AT_SYSINFO_EHDR));
	assert(stack[0].value == (hide ? 0 : 0xf0000000));
	assert(stack[1].type == AT_RANDOM && stack[1].value == 123);
}

int main(void)
{
	check_auxv(0);
	check_auxv(1);

	/* The syscalls musl calls first on 32-bit ARM. */
	assert(time64_classify(403) == TIME64_GETTIME);
	assert(time64_classify(406) == TIME64_GETRES);

	/* Every other time64 number answers -ENOSYS so libc falls back... */
	static const unsigned enosys[] = {404, 405, 407, 408, 409, 410, 411, 412, 413, 414,
	                                  416, 417, 418, 419, 420, 421, 422, 423};
	for (unsigned i = 0; i < sizeof enosys / sizeof *enosys; i++)
		assert(time64_classify(enosys[i]) == TIME64_ENOSYS);

	/* ...and nothing outside the family is touched: the 32-bit calls, 415 (unassigned),
	 * the neighbours (statx 397, pidfd_send_signal 424) and PRoot's avoider (222). */
	static const unsigned none[] = {0, 78, 222, 263, 264, 397, 402, 415, 424, 435, 437, 439, 0xFFFFFFFFu};
	for (unsigned i = 0; i < sizeof none / sizeof *none; i++)
		assert(time64_classify(none[i]) == TIME64_NONE);

	/* System-wide clocks only. */
	static const int ok[] = {0, 1, 4, 5, 6, 7, 11};
	for (unsigned i = 0; i < sizeof ok / sizeof *ok; i++)
		assert(time64_clock_supported(ok[i]));
	static const int bad[] = {2 /* process cputime */, 3 /* thread cputime */, 8, 9, 10, -1, -42, 12, 1000};
	for (unsigned i = 0; i < sizeof bad / sizeof *bad; i++)
		assert(!time64_clock_supported(bad[i]));

	/* Layout of the 16-byte __kernel_timespec (little endian). */
	uint8_t out[16];
	int64_t sec, nsec;
	time64_encode(out, 1797276438LL, 781557000LL);
	memcpy(&sec, out, 8);
	memcpy(&nsec, out + 8, 8);
	assert(sec == 1797276438LL && nsec == 781557000LL);
	assert(out[4] == 0 && out[7] == 0 && out[12] == 0 && out[15] == 0);

	/* Past 2038 stays positive. */
	time64_encode(out, 4102444800LL, 0);
	memcpy(&sec, out, 8);
	assert(sec == 4102444800LL);

	puts("time64 ok");
	return 0;
}
