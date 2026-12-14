package dev.homedroid

/**
 * Pure helpers for moving an existing Alpine rootfs to the release branch this build ships.
 *
 * A fresh install unpacks the current minirootfs, whose /etc/apk/repositories already names the
 * current branch. An install made by an older Homedroid keeps pointing at the branch it was
 * created with, so `apk upgrade` alone never leaves it (for example AdGuard Home stays on the
 * old branch's version). Migration is the standard Alpine release upgrade: rewrite the
 * repositories to the new branch, then `apk upgrade --available`. Only repository lines of the
 * form `.../alpine/vMAJOR.MINOR/...` are rewritten; `edge`, `latest-stable` and custom mirrors
 * the user set up are left alone.
 */
object AlpineBranchCore {
    const val TARGET = "3.25"
    const val TARGET_VERSION = "3.25.0"

    // dl-cdn.alpinelinux.org/alpine/v3.24/main (Alpine up to 3.24) or cdn.alpinelinux.org/v3.25/main (3.25 on).
    private val BRANCH_PATH = Regex("""/(alpine/)?v(\d+)\.(\d+)(?=/|$)""")

    private fun isAlpineRepo(line: String) = "alpinelinux.org" in line || "/alpine/v" in line

    /** Release branch (such as "3.24") named by the first active repository line, or null. */
    fun branchOf(repositories: String): String? {
        for (line in repositories.lineSequence()) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            if (!isAlpineRepo(t)) continue
            val m = BRANCH_PATH.find(t) ?: continue
            return "${m.groupValues[2]}.${m.groupValues[3]}"
        }
        return null
    }

    /** Compares "MAJOR.MINOR" branches; null when either does not parse. */
    fun compare(a: String, b: String): Int? {
        fun parse(s: String): Pair<Int, Int>? {
            val p = s.split('.')
            if (p.size != 2) return null
            return (p[0].toIntOrNull() ?: return null) to (p[1].toIntOrNull() ?: return null)
        }
        val x = parse(a) ?: return null
        val y = parse(b) ?: return null
        return if (x.first != y.first) x.first.compareTo(y.first) else x.second.compareTo(y.second)
    }

    /**
     * SHA-256 of the pinned minirootfs per Alpine architecture, computed from the official
     * `alpine-minirootfs-$TARGET_VERSION-<arch>.tar.gz` and equal to Alpine's published `.sha256`.
     * Bump together with [TARGET_VERSION].
     */
    val MINIROOTFS_SHA256: Map<String, String> = mapOf(
        "aarch64" to "d5b86450b26f7c28fd3a9384615e5b7054d1fb16addcabd8444478598dfb7672",
        "armv7" to "0bfc1d72e51e9549422457c6af82d9372bf9eb843da3750a81b74af71b05cc8f",
        "x86_64" to "2ca566adec81d9e0002c2a50366c3a139236bfc9b5763165fd02809613bab568",
    )

    /** What [Alpine.upgradePackages] has to do before a plain package upgrade. */
    enum class Step {
        /** Already on the target branch: plain `apk upgrade`. */
        NONE,

        /** Older branch: rewrite the repositories, then `apk upgrade --available`. */
        MIGRATE,

        /** Repositories already moved but an earlier `apk upgrade --available` did not finish. */
        RESUME,
    }

    /**
     * [repositories] as they are now and whether the migration marker is left over from an
     * interrupted run. The marker is written before the repositories change and removed once
     * `apk upgrade --available` succeeds, so a failed first attempt is retried the same way.
     */
    fun step(repositories: String, markerExists: Boolean, target: String = TARGET): Step = when {
        needsMigration(repositories, target) -> Step.MIGRATE
        markerExists && branchOf(repositories) == target -> Step.RESUME
        else -> Step.NONE
    }

    /** True when [repositories] names a release branch older than [target]. Unknown layouts never migrate. */
    fun needsMigration(repositories: String, target: String = TARGET): Boolean {
        val current = branchOf(repositories) ?: return false
        return (compare(current, target) ?: return false) < 0
    }

    /** [repositories] with every active `/alpine/vX.Y/` path moved to [target]; comments are untouched. */
    fun rewriteRepositories(repositories: String, target: String = TARGET): String =
        repositories.lines().joinToString("\n") { line ->
            if (line.trimStart().startsWith("#") || !isAlpineRepo(line)) line
            else BRANCH_PATH.replace(line) { m -> "/${m.groupValues[1]}v$target" }
        }

    /**
     * Shell script for the background update check on a rootfs that has not migrated yet: it
     * asks apk about the target branch's indexes without touching /etc/apk/repositories.
     */
    fun migrationCheckScript(newRepositories: String): String {
        fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"
        val lines = newRepositories.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val file = "/tmp/homedroid-next-repositories"
        return "printf '%s\\n' ${lines.joinToString(" ", transform = ::q)} > $file && " +
            "apk --repositories-file $file update && apk --repositories-file $file version -l '<'"
    }

    /** JSON body flag the dashboard sends once the user has agreed to the migration. */
    const val CONFIRM_FIELD = "confirmAlpineMigration"

    const val REFUSED = "This update moves Alpine Linux to $TARGET and upgrades every installed Alpine package " +
        "(Jellyfin, AdGuard Home and ffmpeg can jump major versions). Back up first, then confirm the update."

    /**
     * Whether an update request must be refused until the user confirms: the migration is
     * pending, the request will run the apk upgrade (some target app uses the `apk` driver)
     * and no explicit confirmation came with it.
     */
    fun confirmationRequired(pending: Boolean, targetKinds: Collection<String>, confirmed: Boolean): Boolean =
        pending && !confirmed && targetKinds.any { it == "apk" }

    /**
     * Big package jumps worth naming in the confirmation, for the modules that are installed.
     * Keys: "jellyfin" (10.11 to 12.3, migrates its database), "adguard" (0.107 to 1.0) and
     * "ffmpeg" (major update, used by Jellyfin and Home Assistant).
     */
    fun bigJumps(installedAppIds: Collection<String>): List<String> {
        val ids = installedAppIds.toSet()
        return buildList {
            if ("jellyfin" in ids) add("jellyfin")
            if ("adguard" in ids) add("adguard")
            if ("jellyfin" in ids || "homeassistant" in ids) add("ffmpeg")
        }
    }

    /** Version label for the user-visible log, "3.24" -> "Alpine 3.24". */
    fun label(branch: String?): String = if (branch == null) "Alpine" else "Alpine $branch"
}
