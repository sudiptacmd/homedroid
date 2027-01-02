package dev.homedroid

/**
 * Pure helpers for /dev/shm inside proot rootfs. Android's /dev has no `shm`, and proot binds it over the rootfs,
 * so POSIX semaphores and shared memory (Python multiprocessing's SemLock, sem_open, shm_open) fail with ENOENT.
 * A writable app-private folder is bound over /dev/shm after the /dev bind. The path depends only on [filesDir]
 * and the rootfs name, so the proot command line (and the Supervisor Spec) stays the same on every build.
 */
object ShmCore {
    const val GUEST = "/dev/shm"
    const val DIR_NAME = "shm"

    /** Host folder bound at /dev/shm for the rootfs called [rootfsName]; one per rootfs so modules in different images never share semaphores. */
    fun hostDir(filesDir: String, rootfsName: String): String =
        "${filesDir.trimEnd('/')}/$DIR_NAME/${rootfsName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "rootfs" }}"

    /** proot arguments for the /dev/shm bind; must come after `-b /dev` so it overlays that mount. */
    fun bindArgs(hostDir: String): List<String> = listOf("-b", "$hostDir:$GUEST")
}
