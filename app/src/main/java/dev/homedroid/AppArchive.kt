package dev.homedroid

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermission

/**
 * An app's data as one stream, for moving it to another phone in the cluster: its settings and
 * database (folders in Alpine and in appdata/) and, if asked, its library.
 *
 * Each part is a [Root]: a name in the stream and a folder on this phone. Symlinks are kept as
 * links (proot stores hard links as symlinks with absolute targets, which are the same on every
 * phone), never followed. Reading refuses any entry outside the roots it was given.
 */
object AppArchive {
    class Root(val name: String, val dir: File, val skip: File? = null)

    private val MAGIC = "HDMOVE1\n".toByteArray()

    /** Bytes of regular files under [roots]. */
    fun size(roots: List<Root>): Long {
        var total = 0L
        walk(roots) { _, _, attrs -> if (attrs.isRegularFile) total += attrs.size() }
        return total
    }

    /**
     * The root names an archive holds ("data0", "appdata", "library"), read from the entry headers
     * without unpacking; file contents are skipped. Fails on anything that is not an archive.
     */
    fun rootNames(input: InputStream): Set<String> {
        val data = DataInputStream(input.buffered(1 shl 16))
        val magic = ByteArray(MAGIC.size).also(data::readFully)
        if (!magic.contentEquals(MAGIC)) throw IOException("not an app archive")
        val names = linkedSetOf<String>()
        while (true) {
            val type = data.readUnsignedByte().toChar()
            if (type == 'E') return names
            val name = data.readUTF()
            names += name.substringBefore('/')
            when (type) {
                'D' -> { data.readInt(); data.readLong() }
                'F' -> {
                    data.readInt(); data.readLong()
                    var left = data.readLong()
                    if (left < 0) throw IOException("bad size")
                    while (left > 0) {
                        val n = data.skipBytes(minOf(left, Int.MAX_VALUE.toLong()).toInt())
                        if (n <= 0) { data.readByte(); left-- } else left -= n
                    }
                }
                'L' -> data.readUTF()
                else -> throw IOException("bad archive entry")
            }
        }
    }

    fun write(roots: List<Root>, out: OutputStream, progress: (Long) -> Unit = {}) {
        val data = DataOutputStream(out.buffered(1 shl 16))
        data.write(MAGIC)
        val buf = ByteArray(1 shl 16)
        var sent = 0L
        walk(roots) { name, path, attrs ->
            when {
                attrs.isSymbolicLink -> { data.writeByte('L'.code); data.writeUTF(name); data.writeUTF(Files.readSymbolicLink(path).toString()) }
                attrs.isDirectory -> { data.writeByte('D'.code); data.writeUTF(name); data.writeInt(mode(path)); data.writeLong(attrs.lastModifiedTime().toMillis()) }
                attrs.isRegularFile -> {
                    data.writeByte('F'.code); data.writeUTF(name); data.writeInt(mode(path)); data.writeLong(attrs.lastModifiedTime().toMillis())
                    val size = attrs.size()
                    data.writeLong(size)
                    val source = try { Files.newInputStream(path) } catch (e: IOException) { throw unreadable(name, e) }
                    source.use { input ->
                        var left = size
                        while (left > 0) {
                            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            // Padding or cutting would pass off a damaged copy as good, and a move deletes the original.
                            if (n < 0) throw IOException("file changed while archiving: $name")
                            data.write(buf, 0, n)
                            left -= n
                            sent += n
                        }
                        if (input.read() >= 0) throw IOException("file changed while archiving: $name")
                    }
                    progress(sent)
                }
            }
        }
        data.writeByte('E'.code)
        data.flush()
    }

    /**
     * Unpacks a stream from [write] into [roots], matched by name. Entries for other names, or
     * that would land outside their root (through "..", or a link in the way), fail the whole read.
     * With [foldersOnly] (every root is a folder, as for a module's data) an entry that is a file or link named after a root is
     * refused too. Returns the bytes of file content written.
     */
    fun read(roots: List<Root>, input: InputStream, foldersOnly: Boolean = false, progress: (Long) -> Unit = {}): Long {
        val data = DataInputStream(input.buffered(1 shl 16))
        val magic = ByteArray(MAGIC.size).also(data::readFully)
        if (!magic.contentEquals(MAGIC)) throw IOException("not an app archive")
        val byName = roots.associateBy { it.name }
        val dirTimes = mutableListOf<Pair<File, Long>>()
        val buf = ByteArray(1 shl 16)
        var written = 0L
        while (true) {
            val type = data.readUnsignedByte().toChar()
            if (type == 'E') break
            val name = data.readUTF()
            val target = resolve(byName, name)
            // Only a folder may be named after a root: a link or file there would replace the module's own folder
            // (for example with a link into Homedroid's private files), and every later entry would be refused too late.
            if (foldersOnly && type != 'D' && '/' !in name) throw IOException("archive replaces a root")
            when (type) {
                'D' -> {
                    val mode = data.readInt(); val time = data.readLong()
                    // A link in the way is never followed (chmod and mkdirs would act on what it points to).
                    if (Files.isSymbolicLink(target.toPath())) throw IOException("archive writes through a link")
                    if (!target.isDirectory && !target.mkdirs()) throw IOException("could not create ${target.name}")
                    setMode(target, mode)
                    dirTimes += target to time
                }
                'F' -> {
                    val mode = data.readInt(); val time = data.readLong(); val size = data.readLong()
                    if (size < 0) throw IOException("bad size")
                    target.parentFile!!.mkdirs()
                    Files.deleteIfExists(target.toPath())
                    target.outputStream().use { out ->
                        var left = size
                        while (left > 0) {
                            val n = data.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) throw IOException("archive cut off")
                            out.write(buf, 0, n)
                            left -= n
                            written += n
                        }
                    }
                    setMode(target, mode)
                    target.setLastModified(time)
                    progress(written)
                }
                'L' -> {
                    val link = data.readUTF()
                    target.parentFile!!.mkdirs()
                    Files.deleteIfExists(target.toPath())
                    Files.createSymbolicLink(target.toPath(), File(link).toPath())
                }
                else -> throw IOException("bad archive entry")
            }
        }
        // Folders last: writing their contents changed their times.
        for ((dir, time) in dirTimes.asReversed()) dir.setLastModified(time)
        return written
    }

    /**
     * Calls [visit] with each entry's stream name, root first, never following links. Anything that
     * can't be read fails the walk (except under a root's skip), so a partial copy is never taken as whole.
     */
    private fun walk(roots: List<Root>, visit: (String, Path, BasicFileAttributes) -> Unit) {
        for (root in roots) {
            val base = root.dir.toPath()
            // A root may also be a single file (copying one file between phones).
            // notExists, not !exists: a root that can't even be looked up must fail, not be left out.
            if (Files.notExists(base, LinkOption.NOFOLLOW_LINKS)) continue
            val skip = root.skip?.canonicalFile?.toPath()
            Files.walkFileTree(base, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (skip != null && dir != base && dir.toFile().canonicalFile.toPath() == skip) return FileVisitResult.SKIP_SUBTREE
                    visit(entry(root, base, dir), dir, attrs)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    visit(entry(root, base, file), file, attrs)
                    return FileVisitResult.CONTINUE
                }

                // An unreadable folder lands here before preVisitDirectory, so the skip is checked again.
                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    if (skip != null && file != base && file.toFile().canonicalFile.toPath() == skip) return FileVisitResult.CONTINUE
                    throw unreadable(entry(root, base, file), exc)
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw unreadable(entry(root, base, dir), exc)
                    return FileVisitResult.CONTINUE
                }
            })
        }
    }

    private fun unreadable(name: String, cause: IOException) =
        IOException("could not read $name (${cause.javaClass.simpleName})", cause)

    private fun entry(root: Root, base: Path, p: Path): String {
        val rel = base.relativize(p).joinToString("/")
        return if (rel.isEmpty()) root.name else "${root.name}/$rel"
    }

    /** Where entry [name] goes; only inside its root, and never through a symlink. */
    private fun resolve(roots: Map<String, Root>, name: String): File {
        val parts = name.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." || '\u0000' in it }) throw IOException("bad path in archive")
        val root = roots[parts[0]] ?: throw IOException("unexpected data in archive: ${parts[0]}")
        var f = root.dir
        for (part in parts.drop(1)) {
            if (Files.isSymbolicLink(f.toPath())) throw IOException("archive writes through a link")
            f = File(f, part)
        }
        return f
    }

    private fun mode(p: Path): Int = try {
        Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS).sumOf { 1 shl (8 - it.ordinal) }
    } catch (_: Exception) { -1 }

    private fun setMode(f: File, mode: Int) {
        if (mode < 0) return
        try {
            Files.setPosixFilePermissions(f.toPath(), PosixFilePermission.values().filter { mode and (1 shl (8 - it.ordinal)) != 0 }.toSet())
        } catch (_: Exception) {}
    }
}
