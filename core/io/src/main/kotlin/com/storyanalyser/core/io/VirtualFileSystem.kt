package com.storyanalyser.core.io

import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/** A file inside a [VirtualFileSystem]. */
interface VirtualEntry {
    /** `/`-separated path relative to the file-system root, without a leading slash. */
    val path: String
    val size: Long
    /** Epoch millis; 0 when unknown. */
    val lastModified: Long

    /** True when [openSource] is supported (plain files, stored zip entries). */
    val isRandomAccess: Boolean

    /** @throws UnsupportedOperationException when [isRandomAccess] is false. */
    fun openSource(): RandomAccessSource

    fun openStream(): InputStream

    /** The entry's compressed bytes when it is deflated inside an archive, else null. */
    fun deflated(): DeflatedData? = null
}

/**
 * Read-only view of a game: a directory tree, a `.zip`/`.apk`, or (on Android) a SAF document tree.
 * [entries] is lazy so a 100k-file tree can be streamed without building a list first.
 */
interface VirtualFileSystem : Closeable {
    val name: String

    fun entries(): Sequence<VirtualEntry>

    fun find(path: String): VirtualEntry?
}

/** Plain `java.io.File` directory. Used by tests and for app-private copies. */
class DirectoryFileSystem(private val root: File) : VirtualFileSystem {
    override val name: String get() = root.name

    override fun entries(): Sequence<VirtualEntry> =
        root.walkTopDown()
            .onFail { _, _ -> /* unreadable dir: skip */ }
            .filter { it.isFile }
            .map { FileEntry(root, it) }

    override fun find(path: String): VirtualEntry? =
        File(root, path).takeIf { it.isFile }?.let { FileEntry(root, it) }

    override fun close() = Unit

    private class FileEntry(root: File, private val file: File) : VirtualEntry {
        override val path: String = file.relativeTo(root).invariantSeparatorsPath
        override val size: Long get() = file.length()
        override val lastModified: Long get() = file.lastModified()
        override val isRandomAccess: Boolean get() = true
        override fun openSource(): RandomAccessSource = FileChannelSource.open(file)
        override fun openStream(): InputStream = FileInputStream(file).buffered(64 * 1024)
    }
}

/**
 * Gives random access to any entry. Compressed ones are read in place ([InflateSource]); only when
 * that isn't possible are they copied to a temp file, which the system frees with the app at the latest.
 */
object Spooler {
    private const val IN_MEMORY = 1L shl 20
    private const val POINTS = "points"

    /**
     * Where the restart points of compressed archives are kept. Going through a large archive takes
     * minutes, so they are better not lost with the cache; by default they lie with the temp files.
     */
    @Volatile var pointsDir: File? = null

    /** Deletes copies left behind by runs of the app before [started]. */
    fun cleanUp(tempDir: File, started: Long) { tempDir.listFiles()?.forEach { if (it.isFile && it.lastModified() < started) it.delete() } }

    /** [maxBytes]: the largest entry that may be copied; reading in place has no limit. [onProgress]: bytes gone through the first time a large archive is opened. */
    fun randomAccess(entry: VirtualEntry, tempDir: File, maxBytes: Long = Long.MAX_VALUE, onProgress: (Long, Long) -> Unit = { _, _ -> }): RandomAccessSource {
        if (entry.isRandomAccess) return entry.openSource()
        if (entry.size <= IN_MEMORY) return ByteArraySource(entry.openStream().use { it.readBytes() })
        entry.deflated()?.let { d ->
            val key = "${entry.path}|${entry.lastModified}"
            try { return InflateSource.open(d, key, pointsDir ?: File(tempDir, POINTS), onProgress) } catch (e: java.io.InterruptedIOException) { throw e } catch (e: java.io.IOException) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException() // stopped by the user
                Problems.report("Archive", entry.path, Problems.Kind.NOTE, "Can't be read in place, so it is copied to temporary files", e)
            }
        }
        if (entry.size > maxBytes) throw UnsupportedFormatException("${entry.path} is too large to copy (${entry.size} bytes)")
        tempDir.mkdirs()
        if (tempDir.usableSpace in 1 until entry.size) throw UnsupportedFormatException("${entry.path} needs ${entry.size shr 20} MB of free space, ${tempDir.usableSpace shr 20} MB are left")
        val tmp = File.createTempFile("spool", ".bin", tempDir)
        try {
            entry.openStream().use { input -> tmp.outputStream().use { input.copyTo(it, 256 * 1024) } }
            val raf = java.io.RandomAccessFile(tmp, "r")
            // without a name the space is given back when the file is closed, even if the app is killed
            tmp.delete()
            return FileChannelSource(raf.channel) { raf.close(); tmp.delete() }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }
}
