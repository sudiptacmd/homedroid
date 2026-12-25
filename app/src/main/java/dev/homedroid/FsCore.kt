package dev.homedroid

import java.io.File
import java.io.IOException

/**
 * File facts that java.nio.file would give us: lstat, readlink, symlink and chmod.
 *
 * java.nio.file only arrived in Android 8 (API 26), but Homedroid also runs on Android 7.1,
 * so on a phone these calls go through android.system.Os (API 21+) reflected into this file.
 * JVM unit tests, where Os does not exist, fall back to java.nio.file (reflected by name, so
 * the class never loads on Android) and finally to plain java.io. No Android imports, so the
 * class stays testable.
 */
object FsCore {
    /** One entry: what it is, its size, its modification time and its permission bits. */
    class Stat(val link: Boolean, val dir: Boolean, val file: Boolean, val size: Long, val modified: Long, val mode: Int)

    private const val S_IFMT = 0xF000
    private const val S_IFDIR = 0x4000
    private const val S_IFREG = 0x8000
    private const val S_IFLNK = 0xA000

    /** lstat said there is no entry (ENOENT/ENOTDIR). */
    private class Missing : RuntimeException()

    /**
     * lstat failed for another reason (EACCES and friends), so we can't tell what [file] is.
     * Callers that guard against links treat this as "maybe a link".
     */
    private class Unreadable : RuntimeException()

    private class OsApi {
        private val os = Class.forName("android.system.Os")
        private val lstat = os.getMethod("lstat", String::class.java)
        private val readlink = os.getMethod("readlink", String::class.java)
        private val symlink = os.getMethod("symlink", String::class.java, String::class.java)
        private val chmod = os.getMethod("chmod", String::class.java, Int::class.javaPrimitiveType)
        private val errnoException = Class.forName("android.system.ErrnoException")
        private val errno = errnoException.getField("errno")
        private val constants = Class.forName("android.system.OsConstants").let {
            listOf(it.getField("ENOENT").getInt(null), it.getField("ENOTDIR").getInt(null))
        }

        /** null when there is no entry; [Unreadable] when the error says nothing about links. */
        fun stat(f: File): Stat? = try {
            val st = lstat.invoke(null, f.path) ?: return null
            val c = st.javaClass
            val mode = c.getField("st_mode").getInt(st)
            val kind = mode and S_IFMT
            Stat(
                link = kind == S_IFLNK,
                dir = kind == S_IFDIR,
                file = kind == S_IFREG,
                size = c.getField("st_size").getLong(st),
                modified = c.getField("st_mtime").getLong(st) * 1000,
                mode = mode and 0x1FF,
            )
        } catch (t: Throwable) {
            val e = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            if (errnoException.isInstance(e) && errno.getInt(e) in constants) null else throw Unreadable()
        }

        /** Throws where Os is only the unit-test stub (android.jar returns null), so callers fall back. */
        fun probe() {
            val st = lstat.invoke(null, "/") ?: throw IllegalStateException("Os is a stub")
            st.javaClass.getField("st_mode")
        }

        fun readlink(f: File): String = readlink.invoke(null, f.path) as String

        fun symlink(target: String, link: File) {
            symlink.invoke(null, target, link.path)
        }

        fun chmod(f: File, mode: Int) {
            chmod.invoke(null, f.path, mode)
        }
    }

    /** java.nio.file by name: it does not exist on Android 7, where OsApi serves instead. */
    private class JvmApi {
        private val path = Class.forName("java.nio.file.Path")
        private val files = Class.forName("java.nio.file.Files")
        private val attrs = Class.forName("java.nio.file.attribute.BasicFileAttributes")
        private val attrArray = Class.forName("[Ljava.nio.file.attribute.FileAttribute;")
        private val linkArray = Class.forName("[Ljava.nio.file.LinkOption;")
        private val linkOption = Class.forName("java.nio.file.LinkOption")
        private val noFollow = java.lang.reflect.Array.newInstance(linkOption, 1).also {
            java.lang.reflect.Array.set(it, 0, linkOption.getField("NOFOLLOW_LINKS").get(null))
        }
        private val noAttrs = java.lang.reflect.Array.newInstance(attrArray.componentType, 0)
        private val readAttributes = files.getMethod("readAttributes", path, Class::class.java, linkArray)
        private val isLink = files.getMethod("isSymbolicLink", path)
        private val readLink = files.getMethod("readSymbolicLink", path)
        private val makeLink = files.getMethod("createSymbolicLink", path, path, attrArray)
        private val toPath = File::class.java.getMethod("toPath")
        // Method handles must come from the public BasicFileAttributes interface: the concrete
        // class is a non-exported JDK internal, which reflection refuses to call on JDK 17+.
        private val isDirectory = attrs.getMethod("isDirectory")
        private val isRegularFile = attrs.getMethod("isRegularFile")
        private val size = attrs.getMethod("size")
        private val lastModified = attrs.getMethod("lastModifiedTime")

        private fun pathOf(f: File): Any = toPath.invoke(f)

        fun stat(f: File): Stat? = try {
            val p = pathOf(f)
            val a = readAttributes.invoke(null, p, attrs, noFollow) ?: return null
            val link = isLink.invoke(null, p) as Boolean
            Stat(
                link = link,
                dir = !link && isDirectory.invoke(a) as Boolean,
                file = !link && isRegularFile.invoke(a) as Boolean,
                size = size.invoke(a) as Long,
                modified = lastModified.invoke(a).let {
                    it.javaClass.getMethod("toMillis").invoke(it) as Long
                },
                mode = if (f.canExecute()) 0x1ED else 0x1A4,
            )
        } catch (t: Throwable) {
            // Method.invoke wraps everything, so unwrap before deciding whether the entry is
            // simply not there (ENOENT/ENOTDIR) or the path could not be read (EACCES...).
            // Compared by name: naming java.nio.file's exception classes here would load them
            // on Android 7, which is exactly what this file exists to avoid.
            val e = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            when (e.javaClass.name) {
                "java.nio.file.NoSuchFileException", "java.nio.file.NotDirectoryException" -> null
                else -> throw Unreadable()
            }
        }

        fun readlink(f: File): String =
            (readLink.invoke(null, pathOf(f)) as Any).toString()

        fun symlink(target: String, link: File) {
            makeLink.invoke(null, pathOf(link), pathOf(File(target)), noAttrs)
        }
    }

    // Os is absent (or only the throwing android.jar stub) in JVM tests.
    private val api: OsApi? = try { OsApi().also { it.probe() } } catch (_: Throwable) { null }
    private val jvm: JvmApi? = try { JvmApi() } catch (_: Throwable) { null }

    /** The entry at [f] without following a final symlink; null if there is nothing there. */
    fun stat(f: File): Stat? = try {
        statOrThrow(f)
    } catch (_: Unreadable) {
        null
    }

    private fun statOrThrow(f: File): Stat? {
        api?.let { return it.stat(f) }
        jvm?.let { return it.stat(f) }
        if (!f.exists() && !f.isFile && !f.isDirectory) return null
        return Stat(
            link = false,
            dir = f.isDirectory,
            file = f.isFile,
            size = if (f.isFile) f.length() else 0L,
            modified = f.lastModified(),
            mode = if (f.canExecute()) 0x1ED else 0x1A4,
        )
    }

    /** Whether there is an entry at [f], counting a symlink whose target is gone. */
    fun exists(f: File): Boolean = stat(f) != null

    fun isSymlink(f: File): Boolean = stat(f)?.link == true

    /**
     * True when [f] is a symlink and also when that cannot be determined, because lstat failed
     * for a reason other than "no such entry" (EACCES, EIO). Callers use it to refuse writing
     * through a link, so it fails closed instead of quietly saying "not a link".
     */
    fun mayBeSymlink(f: File): Boolean = try {
        statOrThrow(f)?.link == true
    } catch (_: Unreadable) {
        true
    }

    fun isDirectory(f: File): Boolean = stat(f)?.let { it.dir && !it.link } == true

    /** The target of symlink [f]. */
    fun readlink(f: File): String {
        api?.let { return it.readlink(f) }
        jvm?.let { return it.readlink(f) }
        throw IOException("symlinks are not supported here")
    }

    fun symlink(target: String, link: File) {
        api?.let { it.symlink(target, link); return }
        jvm?.let { it.symlink(target, link); return }
        throw IOException("symlinks are not supported here")
    }

    fun chmod(f: File, mode: Int) {
        if (mode < 0) return
        api?.let { it.chmod(f, mode); return }
        f.setExecutable(mode and 0x49 != 0, false)
        f.setReadable(mode and 0x124 != 0, false)
        f.setWritable(mode and 0x92 != 0, false)
    }

    /** [f] with "." and ".." resolved lexically, as Path.normalize() does. */
    fun normalize(f: File): File {
        val out = ArrayList<String>()
        for (part in f.absoluteFile.path.split('/')) {
            when {
                part.isEmpty() || part == "." -> Unit
                part == ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
                else -> out.add(part)
            }
        }
        return File("/" + out.joinToString("/"))
    }

    /** Moves [src] over [dst], falling back to copy-and-delete across volumes. */
    fun moveReplace(src: File, dst: File): Boolean {
        if (src.renameTo(dst)) return true
        return try {
            // Never open dst for writing: it could be a link, and a short copy would destroy the old file.
            val part = File.createTempFile("homedroid-", ".part", dst.absoluteFile.parentFile)
            try {
                src.inputStream().use { input -> part.outputStream().use { input.copyTo(it) } }
                if (!part.renameTo(dst)) return false
            } finally {
                part.delete()
            }
            src.delete()
            true
        } catch (_: IOException) {
            false
        }
    }
}
