package dev.homedroid

import org.json.JSONObject
import java.io.File

/**
 * Pure update-detection and batch-summary helpers, independent of Android runtime APIs so they
 * can be exercised directly by JVM unit tests.
 */
object AppUpdatesCore {
    const val STATUS_OUTDATED = "outdated"
    const val STATUS_CURRENT = "current"
    const val STATUS_CHECKING = "checking"
    const val STATUS_ERROR = "error"
    const val STATUS_UNKNOWN = "unknown"

    private val SHA256_HEX = Regex("[0-9a-fA-F]{64}")
    private val MEDIA_STACK_BUILD = Regex(
        """^\s+(\w+)/(\w+)\)\s+v=([\d.]+);\s*echo\s+"(\S+)\s+([0-9a-f]{64})"""",
        RegexOption.MULTILINE,
    )
    private val APK_VERSION_LINE = Regex("""^(\S+)\s+<\s+(\S+)$""")
    private val APK_PKG_SPLIT = Regex("""^(.+?)-(\d\S*)$""")
    private val DIST_INFO_DIR = Regex("""^(.+?)-(\d.*)$""")
    private val PEP503_SEP = Regex("""[-_.]+""")
    private val CLAUSE_OP = Regex("""^(~=|===|==|!=|<=|>=|<|>)\s*(.+)$""")
    private val VERSION_PARTS = Regex("""^(?:\d+!)?(\d+(?:\.\d+)*)(?:[-_.]?(a|alpha|b|beta|rc)(\d*))?(?:[-_.]?dev(\d*))?(?:[-_.]?post(\d*))?(?:\+.*)?$""")

    data class UpdateInfo(
        val status: String,
        val installedVersion: String? = null,
        val availableVersion: String? = null,
        val error: String? = null,
        val checkedAt: Long = 0L,
    ) {
        val eligible get() = status == STATUS_OUTDATED

        fun toJson(): JSONObject = JSONObject()
            .put("status", status)
            .put("installedVersion", installedVersion ?: JSONObject.NULL)
            .put("availableVersion", availableVersion ?: JSONObject.NULL)
            .put("error", error ?: JSONObject.NULL)
            .put("checkedAt", checkedAt)
    }

    /**
     * Counts invalidations, so that a background check which started before one (an update, an
     * uninstall) cannot write its older answer over the cache.
     */
    class CheckGenerations {
        data class Token(val all: Long, val app: Long)

        private var all = 0L
        private val apps = HashMap<String, Long>()

        /** [appId] null is every app. */
        @Synchronized fun invalidate(appId: String?) {
            if (appId == null) all++ else apps[appId] = (apps[appId] ?: 0L) + 1
        }

        @Synchronized fun token(appId: String) = Token(all, apps[appId] ?: 0L)
    }

    data class MediaStackTarget(val version: String, val sha256: String)

    fun alpineArchFor(nativeLibDirName: String): String? = when (nativeLibDirName) {
        "arm64" -> "aarch64"
        "arm" -> "armv7"
        "x86_64" -> "x86_64"
        else -> null
    }

    fun parseMediaStackTargets(script: String): Map<Pair<String, String>, MediaStackTarget> =
        MEDIA_STACK_BUILD.findAll(script).associate { m ->
            (m.groupValues[1] to m.groupValues[2]) to MediaStackTarget(
                version = m.groupValues[3],
                sha256 = m.groupValues[5],
            )
        }

    fun checkStamp(
        installedStamp: String?,
        expectedStamp: String,
        displayVersion: String? = null,
        nowSec: Long = 0L,
    ): UpdateInfo {
        val exp = expectedStamp.trim()
        val inst = installedStamp?.trim()?.ifEmpty { null }
        val avail = displayVersion?.trim()?.ifEmpty { null } ?: stampDisplayVersion(exp)
        if (inst == null) return UpdateInfo(STATUS_OUTDATED, null, avail, checkedAt = nowSec)
        if (inst == exp) return UpdateInfo(STATUS_CURRENT, avail, avail, checkedAt = nowSec)
        val installedDisplay = if (SHA256_HEX.matches(inst)) null else stampDisplayVersion(inst)
        return UpdateInfo(STATUS_OUTDATED, installedDisplay, avail, checkedAt = nowSec)
    }

    private fun stampDisplayVersion(stamp: String): String =
        if ('/' in stamp) stamp.substringBefore('/') else stamp

    fun shortImageVersion(ref: String): String {
        val digest = ref.substringAfter('@', "")
        val name = ref.substringBefore('@')
        // "name:tag@sha256:…": the tag is the version people know.
        if (digest.isNotEmpty() && name.lastIndexOf(':') > name.lastIndexOf('/')) return name.substring(name.lastIndexOf(':') + 1)
        if (digest.isNotEmpty()) {
            return if (digest.startsWith("sha256:")) digest.removePrefix("sha256:").take(12) else digest.take(12)
        }
        val slash = ref.lastIndexOf('/')
        val colon = ref.lastIndexOf(':')
        return if (colon > slash) ref.substring(colon + 1) else ref.substring(slash + 1)
    }

    fun checkOci(
        expectedImages: Map<String, String>,
        installedRefs: Map<String, String?>,
        nowSec: Long = 0L,
    ): UpdateInfo {
        if (expectedImages.isEmpty()) return UpdateInfo(STATUS_UNKNOWN, checkedAt = nowSec)
        val primary = if ("server" in expectedImages) "server" else expectedImages.keys.first()
        val avail = shortImageVersion(expectedImages.getValue(primary))
        val instPrimary = installedRefs[primary]?.let(::shortImageVersion)
        val anyMismatch = expectedImages.any { (k, exp) ->
            val got = installedRefs[k]
            got != null && !Oci.sameImage(got, exp)
        }
        if (anyMismatch) return UpdateInfo(STATUS_OUTDATED, instPrimary, avail, checkedAt = nowSec)
        if (expectedImages.keys.any { installedRefs[it] == null }) {
            return UpdateInfo(STATUS_UNKNOWN, instPrimary, avail, checkedAt = nowSec)
        }
        return UpdateInfo(STATUS_CURRENT, avail, avail, checkedAt = nowSec)
    }

    /**
     * Evaluates an `oci-remote` app (user-defined custom OCI containers) against live registry digests.
     * Detects both image ref edits (e.g., tag changed in Edit) and upstream digest changes on moving tags.
     */
    fun checkOciRemote(
        expectedImages: Map<String, String>,
        installedRefs: Map<String, String?>,
        installedDigests: Map<String, String?>,
        remoteDigests: Map<String, String?>,
        nowSec: Long = 0L,
    ): UpdateInfo {
        if (expectedImages.isEmpty()) return UpdateInfo(STATUS_UNKNOWN, checkedAt = nowSec)
        val primary = if ("server" in expectedImages) "server" else expectedImages.keys.first()
        val expectedRef = expectedImages.getValue(primary)
        val installedRef = installedRefs[primary]
        val instDigest = installedDigests[primary]
        val remDigest = remoteDigests[primary]

        fun shortDigest(d: String?): String? = d?.trim()?.ifEmpty { null }?.removePrefix("sha256:")?.take(12)
        fun label(ref: String?, digest: String?): String? {
            val v = ref?.let(::shortImageVersion) ?: return shortDigest(digest)
            val sd = shortDigest(digest)
            return if (sd != null && !v.startsWith(sd)) "$v ($sd)" else v
        }

        // As for the catalog, adding a digest to the installed tag is no new ref; the digests below decide.
        val refMismatch = expectedImages.any { (k, exp) ->
            val got = installedRefs[k]
            got != null && !Oci.sameImage(got, exp)
        }
        if (refMismatch) {
            return UpdateInfo(
                status = STATUS_OUTDATED,
                installedVersion = installedRef?.let(::shortImageVersion),
                availableVersion = shortImageVersion(expectedRef),
                checkedAt = nowSec,
            )
        }
        if (expectedImages.keys.any { installedRefs[it] == null || installedDigests[it] == null || remoteDigests[it] == null }) {
            return UpdateInfo(STATUS_UNKNOWN, installedRef?.let(::shortImageVersion), checkedAt = nowSec)
        }
        val digestMismatch = expectedImages.keys.any { k -> installedDigests[k] != remoteDigests[k] }
        return if (digestMismatch) {
            UpdateInfo(STATUS_OUTDATED, label(installedRef, instDigest), label(expectedRef, remDigest), checkedAt = nowSec)
        } else {
            val cur = shortImageVersion(expectedRef)
            UpdateInfo(STATUS_CURRENT, cur, cur, checkedAt = nowSec)
        }
    }

    fun parseApkInstalled(dbText: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var pkg: String? = null
        var ver: String? = null
        for (raw in dbText.lineSequence()) {
            val line = raw.trimEnd('\r')
            if (line.isEmpty()) {
                if (pkg != null && ver != null) out[pkg] = ver
                pkg = null
                ver = null
            } else if (line.startsWith("P:")) {
                pkg = line.substring(2)
            } else if (line.startsWith("V:")) {
                ver = line.substring(2)
            }
        }
        if (pkg != null && ver != null) out[pkg] = ver
        return out
    }

    fun parseApkUpgradable(output: String, installed: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (raw in output.lineSequence()) {
            val m = APK_VERSION_LINE.matchEntire(raw.trim()) ?: continue
            val left = m.groupValues[1]
            val newVer = m.groupValues[2]
            val known = installed.entries.firstOrNull { (pkg, ver) -> left == "$pkg-$ver" }
            val pkgName = known?.key ?: APK_PKG_SPLIT.matchEntire(left)?.groupValues?.get(1) ?: continue
            out[pkgName] = newVer
        }
        return out
    }

    fun checkApk(
        packages: List<String>,
        installed: Map<String, String>,
        upgradable: Map<String, String>,
        nowSec: Long = 0L,
    ): UpdateInfo {
        val primary = packages.firstOrNull()
        val instPrimary = primary?.let { installed[it] }
        val outdatedPkg = packages.firstOrNull { it in upgradable }
        if (outdatedPkg != null) {
            val refPkg = if (primary != null && primary in upgradable) primary else outdatedPkg
            return UpdateInfo(
                status = STATUS_OUTDATED,
                installedVersion = installed[refPkg] ?: instPrimary,
                availableVersion = upgradable[refPkg],
                checkedAt = nowSec,
            )
        }
        if (instPrimary != null) {
            // A catalog update can add a dependency before a new package version is published.
            // Keep the manual update available until the complete package set is installed.
            if (!installed.keys.containsAll(packages)) return UpdateInfo(STATUS_UNKNOWN, instPrimary, checkedAt = nowSec)
            return UpdateInfo(STATUS_CURRENT, instPrimary, instPrimary, checkedAt = nowSec)
        }
        return UpdateInfo(STATUS_UNKNOWN, checkedAt = nowSec)
    }

    fun matchesDistInfoDir(dirName: String, packageName: String): Boolean {
        if (!dirName.endsWith(".dist-info")) return false
        val m = DIST_INFO_DIR.matchEntire(dirName.removeSuffix(".dist-info")) ?: return false
        val normPkg = PEP503_SEP.replace(packageName.lowercase(), "_")
        val normDir = PEP503_SEP.replace(m.groupValues[1].lowercase(), "_")
        return normDir == normPkg
    }

    fun parseDistInfoVersion(metadataText: String): String? {
        for (raw in metadataText.lineSequence()) {
            val line = raw.trimEnd('\r')
            if (line.isEmpty()) break
            if (line.startsWith("Version:", ignoreCase = true)) {
                return line.substringAfter(':').trim().ifEmpty { null }
            }
        }
        return null
    }

    fun parsePyvenvPython(pyvenvCfgText: String): String? {
        var fallback: String? = null
        for (raw in pyvenvCfgText.lineSequence()) {
            val line = raw.trim()
            if ('=' !in line) continue
            val k = line.substringBefore('=').trim().lowercase()
            val v = line.substringAfter('=').trim()
            if (v.isEmpty()) continue
            if (k == "version_info") return v
            if (k == "version") fallback = v
        }
        return fallback
    }

    private data class ParsedVersion(
        val release: List<Int>,
        val stage: Int, // -1 = dev, 0 = a, 1 = b, 2 = rc, 3 = final, 4 = post
        val preNum: Int,
        val devNum: Int,
        val postNum: Int,
    ) : Comparable<ParsedVersion> {
        override fun compareTo(other: ParsedVersion): Int {
            val n = maxOf(release.size, other.release.size)
            for (i in 0 until n) {
                val d = release.getOrElse(i) { 0 } - other.release.getOrElse(i) { 0 }
                if (d != 0) return d
            }
            if (stage != other.stage) return stage - other.stage
            if (preNum != other.preNum) return preNum - other.preNum
            if (postNum != other.postNum) return postNum - other.postNum
            return devNum - other.devNum
        }
    }

    private fun parseVersion(raw: String): ParsedVersion? {
        val s = raw.trim().lowercase()
        val m = VERSION_PARTS.matchEntire(s) ?: return null
        val release = m.groupValues[1].split('.').map { it.toIntOrNull() ?: 0 }
        val preTag = m.groupValues[2]
        val preNum = m.groupValues[3].toIntOrNull() ?: 0
        val hasDev = m.groupValues[4].isNotEmpty() || ".dev" in s
        val devNum = m.groupValues[4].toIntOrNull() ?: 0
        val hasPost = m.groupValues[5].isNotEmpty() || ".post" in s
        val postNum = m.groupValues[5].toIntOrNull() ?: 0
        val stage = when {
            preTag == "a" || preTag == "alpha" -> 0
            preTag == "b" || preTag == "beta" -> 1
            preTag == "rc" -> 2
            hasDev -> -1
            hasPost -> 4
            else -> 3
        }
        return ParsedVersion(release, stage, preNum, devNum, postNum)
    }

    fun parseNumericVersion(v: String): List<Int> {
        val m = VERSION_PARTS.matchEntire(v.trim().lowercase()) ?: return v.trim().split('.').mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }
        return m.groupValues[1].split('.').map { it.toIntOrNull() ?: 0 }
    }

    fun isPreRelease(v: String): Boolean {
        val p = parseVersion(v) ?: return false
        return p.stage < 3
    }

    fun comparePypiVersion(a: String, b: String): Int {
        val pa = parseVersion(a)
        val pb = parseVersion(b)
        if (pa != null && pb != null) return pa.compareTo(pb)
        val na = parseNumericVersion(a)
        val nb = parseNumericVersion(b)
        for (i in 0 until maxOf(na.size, nb.size)) {
            val d = na.getOrElse(i) { 0 } - nb.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return a.compareTo(b)
    }

    fun pythonSatisfies(pyVersion: String, requiresPython: String?): Boolean {
        if (requiresPython.isNullOrBlank()) return true
        val py = parseNumericVersion(pyVersion)
        if (py.isEmpty()) return true
        for (rawClause in requiresPython.split(',')) {
            val clause = rawClause.trim()
            if (clause.isEmpty()) continue
            val m = CLAUSE_OP.matchEntire(clause) ?: continue
            val op = m.groupValues[1]
            val targetRaw = m.groupValues[2].trim()
            val wildcard = targetRaw.endsWith(".*")
            val target = parseNumericVersion(targetRaw.removeSuffix(".*"))
            if (target.isEmpty()) continue
            val ok = when (op) {
                "==", "===" -> if (wildcard) prefixMatches(py, target) else compareTuples(py, target) == 0
                "!=" -> if (wildcard) !prefixMatches(py, target) else compareTuples(py, target) != 0
                ">=" -> compareTuples(py, target) >= 0
                "<=" -> compareTuples(py, target) <= 0
                ">" -> compareTuples(py, target) > 0
                "<" -> compareTuples(py, target) < 0
                "~=" -> compareTuples(py, target) >= 0 && (target.size <= 1 || prefixMatches(py, target.dropLast(1)))
                else -> true
            }
            if (!ok) return false
        }
        return true
    }

    private fun prefixMatches(actual: List<Int>, prefix: List<Int>): Boolean =
        prefix.indices.all { i -> actual.getOrElse(i) { 0 } == prefix[i] }

    private fun compareTuples(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }

    fun latestCompatiblePypiVersion(
        pypiJson: String,
        installedPython: String?,
        allowPre: Boolean = false,
    ): String? {
        val root = JSONObject(pypiJson)
        val info = root.optJSONObject("info")
        if (info != null && !info.optBoolean("yanked")) {
            val infoVer = info.optString("version")
            val infoReq = info.optString("requires_python").ifEmpty { null }
            if (infoVer.isNotEmpty() &&
                (allowPre || !isPreRelease(infoVer)) &&
                (installedPython == null || pythonSatisfies(installedPython, infoReq))
            ) {
                return infoVer
            }
        }
        val releases = root.optJSONObject("releases") ?: return null
        var best: String? = null
        val keys = releases.keys()
        while (keys.hasNext()) {
            val ver = keys.next()
            if (!allowPre && isPreRelease(ver)) continue
            val files = releases.optJSONArray(ver) ?: continue
            var compatible = false
            for (i in 0 until files.length()) {
                val f = files.optJSONObject(i) ?: continue
                if (f.optBoolean("yanked")) continue
                val req = f.optString("requires_python").ifEmpty { null }
                if (installedPython == null || pythonSatisfies(installedPython, req)) {
                    compatible = true
                    break
                }
            }
            if (compatible && (best == null || comparePypiVersion(ver, best) > 0)) {
                best = ver
            }
        }
        return best
    }

    fun checkPypi(
        installedVersion: String?,
        pypiJson: String,
        installedPython: String?,
        nowSec: Long = 0L,
    ): UpdateInfo {
        val inst = installedVersion?.trim()?.ifEmpty { null }
        val allowPre = inst != null && isPreRelease(inst)
        val latest = latestCompatiblePypiVersion(pypiJson, installedPython, allowPre)
        if (inst == null) return UpdateInfo(STATUS_UNKNOWN, null, latest, checkedAt = nowSec)
        if (latest == null) return UpdateInfo(STATUS_UNKNOWN, inst, null, checkedAt = nowSec)
        val outdated = comparePypiVersion(latest, inst) > 0
        return UpdateInfo(
            status = if (outdated) STATUS_OUTDATED else STATUS_CURRENT,
            installedVersion = inst,
            availableVersion = latest,
            checkedAt = nowSec,
        )
    }

    fun guestFile(root: File, guestPath: String?): File? {
        val rel = guestPath?.trimStart('/')?.takeIf { it.isNotEmpty() } ?: return null
        if (rel.split('/').any { it == "." || it == ".." }) return null
        return File(root, rel)
    }

    fun readPypiInstalled(alpineRoot: File, venvPath: String?, packageName: String?): Pair<String?, String?> {
        val venvDir = guestFile(alpineRoot, venvPath) ?: return null to null
        val pkg = packageName?.takeIf { it.isNotEmpty() } ?: return null to null
        if (!venvDir.isDirectory) return null to null

        val cfgFile = File(venvDir, "pyvenv.cfg")
        var pyVer = if (cfgFile.isFile) runCatching { parsePyvenvPython(cfgFile.readText()) }.getOrNull() else null

        val libDir = File(venvDir, "lib")
        val pyDir = libDir.listFiles()?.firstOrNull { it.isDirectory && it.name.startsWith("python") }
        if (pyVer == null && pyDir != null) pyVer = pyDir.name.removePrefix("python").ifEmpty { null }

        val site = pyDir?.let { File(it, "site-packages") } ?: return null to pyVer
        if (!site.isDirectory) return null to pyVer

        val distInfo = site.listFiles()?.firstOrNull {
            it.isDirectory && matchesDistInfoDir(it.name, pkg)
        } ?: return null to pyVer

        val meta = File(distInfo, "METADATA")
        val ver = if (meta.isFile) runCatching { parseDistInfoVersion(meta.readText()) }.getOrNull() else null
        return ver to pyVer
    }

    fun eligibleForUpdateAll(installedIds: List<String>, statuses: Map<String, UpdateInfo>): List<String> =
        installedIds.filter { statuses[it]?.eligible == true }

    private val npmPackageCache = StatFileCache<String?>()

    internal fun clearCaches() {
        npmPackageCache.clear()
    }

    fun readNpmInstalled(alpineRoot: File, packageName: String?): String? {
        val pkg = packageName?.trim()?.takeIf { it.isNotEmpty() && !it.contains("..") } ?: return null
        val candidates = listOf(
            File(alpineRoot, "usr/local/lib/node_modules/$pkg/package.json"),
            File(alpineRoot, "usr/lib/node_modules/$pkg/package.json"),
        )
        for (file in candidates) {
            val ver = npmPackageCache.get(file) { f ->
                runCatching { JSONObject(f.readText()).optString("version").trim() }.getOrNull()?.ifEmpty { null }
            }
            if (!ver.isNullOrEmpty()) return ver
        }
        return null
    }

    /**
     * An `apk` result from the current Alpine branch of a rootfs whose target branch could not be
     * read: an update it found is real, but "current" was never verified against the target.
     */
    fun unverifiedBranch(info: UpdateInfo, reason: String): UpdateInfo =
        if (info.status == STATUS_CURRENT) info.copy(status = STATUS_ERROR, availableVersion = null, error = reason) else info

    fun checkNpm(installedVersion: String?, npmLatestJson: String, nowSec: Long = 0L): UpdateInfo {
        val inst = installedVersion?.trim()?.ifEmpty { null }
        val latest = runCatching { JSONObject(npmLatestJson).optString("version").trim() }.getOrNull()?.ifEmpty { null }
        if (inst == null) return UpdateInfo(STATUS_UNKNOWN, null, latest, checkedAt = nowSec)
        if (latest == null) return UpdateInfo(STATUS_UNKNOWN, inst, null, checkedAt = nowSec)
        val outdated = comparePypiVersion(latest, inst) > 0
        return UpdateInfo(
            status = if (outdated) STATUS_OUTDATED else STATUS_CURRENT,
            installedVersion = inst,
            availableVersion = latest,
            checkedAt = nowSec,
        )
    }

    /**
     * One status for an app made of several npm packages, [results] with the primary one first:
     * outdated, failed or unverified in any of them wins, so "current" needs all of them.
     */
    fun combineNpm(results: List<UpdateInfo>): UpdateInfo =
        listOf(STATUS_OUTDATED, STATUS_ERROR, STATUS_UNKNOWN)
            .firstNotNullOfOrNull { status -> results.firstOrNull { it.status == status } }
            ?: results.first()

    fun selectUpdateAllIds(eligibleIds: List<String>, requestedIds: Set<String>?): List<String> =
        eligibleIds.filter { requestedIds == null || it in requestedIds }

    fun formatBatchSummary(total: Int, succeeded: List<String>, failed: List<Pair<String, String>>): String? {
        if (failed.isEmpty()) return null
        val details = failed.joinToString("; ") { (name, err) -> "$name ($err)" }
        return "Updated ${succeeded.size} of $total apps; failed: $details"
    }
}
