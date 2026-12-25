package com.storyanalyser.data.saf

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.storyanalyser.core.io.FileChannelSource
import com.storyanalyser.core.io.RandomAccessSource
import com.storyanalyser.core.io.VirtualEntry
import com.storyanalyser.core.io.VirtualFileSystem
import com.storyanalyser.core.io.ZipFileSystem
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream

/** Opens a SAF document as a positional [RandomAccessSource] (FileChannel over the file descriptor). */
fun ContentResolver.openRandomAccess(uri: Uri): RandomAccessSource {
    val pfd = openFileDescriptor(uri, "r") ?: throw FileNotFoundException(uri.toString())
    val stream = FileInputStream(pfd.fileDescriptor)
    return FileChannelSource(stream.channel) {
        stream.close()
        pfd.close()
    }
}

private class SafEntry(
    private val resolver: ContentResolver,
    val uri: Uri,
    override val path: String,
    override val size: Long,
    override val lastModified: Long,
) : VirtualEntry {
    override val isRandomAccess: Boolean get() = true
    override fun openSource(): RandomAccessSource = resolver.openRandomAccess(uri)
    override fun openStream(): InputStream =
        resolver.openInputStream(uri)?.buffered(64 * 1024) ?: throw FileNotFoundException(uri.toString())
}

/**
 * A folder picked with ACTION_OPEN_DOCUMENT_TREE. Enumerated with DocumentsContract queries
 * (much faster than DocumentFile) once, then cached for the detection and parse passes.
 */
class SafTreeFileSystem(context: Context, private val treeUri: Uri) : VirtualFileSystem {
    private val resolver = context.contentResolver
    override val name: String = treeUri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/') ?: "folder"

    private val all: List<SafEntry> by lazy { enumerate() }
    private val byPath: Map<String, SafEntry> by lazy { all.associateBy { it.path } }
    @Volatile private var enumerated = false

    override fun entries(): Sequence<VirtualEntry> { enumerated = true; return all.asSequence() }

    /**
     * Single-file lookup. Most providers (internal storage, SD cards) use "root:relative/path"
     * document ids, so the document can be addressed directly without listing the whole tree;
     * other providers fall back to one full enumeration.
     */
    override fun find(path: String): VirtualEntry? {
        if (enumerated) return byPath[path]
        direct(path)?.let { return it }
        enumerated = true
        return byPath[path]
    }

    private fun direct(path: String): SafEntry? = try {
        val root = DocumentsContract.getTreeDocumentId(treeUri)
        val id = if (root.endsWith(":") || root.endsWith("/")) root + path else "$root/$path"
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            if (c.moveToFirst() && c.getString(2) != DocumentsContract.Document.MIME_TYPE_DIR) {
                SafEntry(resolver, uri, path, if (c.isNull(0)) 0 else c.getLong(0), if (c.isNull(1)) 0 else c.getLong(1))
            } else null
        }
    } catch (e: Exception) {
        null
    }

    override fun close() = Unit

    private fun enumerate(): List<SafEntry> {
        val out = ArrayList<SafEntry>()
        val stack = ArrayDeque<Pair<String, String>>() // documentId, path prefix
        stack.addLast(DocumentsContract.getTreeDocumentId(treeUri) to "")
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        while (stack.isNotEmpty()) {
            val (docId, prefix) = stack.removeLast()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            try {
                resolver.query(children, projection, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        val path = if (prefix.isEmpty()) name else "$prefix/$name"
                        if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                            stack.addLast(id to path)
                        } else {
                            val size = if (c.isNull(3)) 0L else c.getLong(3)
                            val modified = if (c.isNull(4)) 0L else c.getLong(4)
                            out += SafEntry(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, id), path, size, modified)
                        }
                    }
                }
            } catch (e: Exception) {
                // An unreadable sub-folder must not abort the scan.
                android.util.Log.w("SafTree", "Cannot list $prefix: ${e.message}")
                com.storyanalyser.core.io.Problems.report("Folder", prefix.ifEmpty { "the game's folder" }, com.storyanalyser.core.io.Problems.Kind.UNREAD, "Android doesn't let the app list this folder", e)
            }
        }
        return out
    }
}

/** A single picked file that is not a zip (e.g. a lone `.rpa` or `Game.rgss3a`). */
class SingleFileSystem(private val entry: VirtualEntry) : VirtualFileSystem {
    override val name: String get() = entry.path
    override fun entries(): Sequence<VirtualEntry> = sequenceOf(entry)
    override fun find(path: String): VirtualEntry? = entry.takeIf { it.path == path }
    override fun close() = Unit
}

object SafFileSystems {
    /** Opens a picked document: zip/apk/nw/pck archives become a [ZipFileSystem], anything else a one-file system. */
    fun openDocument(context: Context, uri: Uri): VirtualFileSystem {
        val resolver = context.contentResolver
        var name = "file"
        var size = 0L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0) ?: name
                size = if (c.isNull(1)) 0L else c.getLong(1)
            }
        }
        val source = resolver.openRandomAccess(uri)
        val head = ByteArray(4)
        val isZip = source.size >= 4 && runCatching { source.readFully(0, head) }.isSuccess &&
            head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
        if (isZip) return ZipFileSystem(source, name)
        source.close()
        return SingleFileSystem(SafEntry(resolver, uri, name, size, 0L))
    }
}
