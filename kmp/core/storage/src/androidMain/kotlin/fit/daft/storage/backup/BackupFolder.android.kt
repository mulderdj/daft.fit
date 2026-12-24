package fit.daft.storage.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.OutputStream

/**
 * Android SAF streaming backup folder writer.
 * Direct Kotlin port of `android/app/src/main/java/fit/daft/app/BackupFolderPlugin.java`:
 * writes to `<name>.part`, flushes, and atomically renames to `<name>` via `DocumentsContract`.
 */
class AndroidBackupFolder(
    private val context: Context,
) : BackupFolder {
    override val kind: String = "android"

    private fun treeUri(): Uri? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(TREE_KEY, null) ?: return null
        val uri = Uri.parse(raw)
        return context.contentResolver.persistedUriPermissions
            .firstOrNull { it.uri == uri && it.isWritePermission }
            ?.uri
    }

    private fun dirDoc(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun children(tree: Uri): Map<String, Uri> {
        val out = LinkedHashMap<String, Uri>()
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        context.contentResolver.query(kids, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out[c.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
            }
        }
        return out
    }

    override suspend fun label(): String? {
        val tree = treeUri() ?: return null
        val id = DocumentsContract.getTreeDocumentId(tree) ?: return null
        val colon = id.indexOf(':')
        val path = if (colon >= 0) id.substring(colon + 1) else id
        return path.ifEmpty { id }
    }

    override suspend fun ready(): Boolean = treeUri() != null

    override suspend fun write(name: String, bytes: ByteArray) {
        BackupFolder.requireValidName(name)
        val tree = treeUri() ?: throw IllegalStateException("Choose a backup folder first.")
        val cr = context.contentResolver
        val existing = children(tree)
        existing["$name.part"]?.let { runCatching { DocumentsContract.deleteDocument(cr, it) } }
        val doc = DocumentsContract.createDocument(cr, dirDoc(tree), MIME, "$name.part")
            ?: throw IllegalStateException("Could not create the backup file.")
        try {
            val stream: OutputStream = cr.openOutputStream(doc, "w")
                ?: throw IllegalStateException("Could not open the backup file.")
            stream.use { out ->
                var offset = 0
                while (offset < bytes.size) {
                    val end = minOf(bytes.size, offset + BackupFolder.CHUNK_SIZE)
                    out.write(bytes, offset, end - offset)
                    offset = end
                }
                out.flush()
            }
            existing[name]?.let { runCatching { DocumentsContract.deleteDocument(cr, it) } }
            if (DocumentsContract.renameDocument(cr, doc, name) == null) {
                throw IllegalStateException("Could not finish the backup file.")
            }
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(cr, doc) }
            throw t
        }
    }

    override suspend fun list(): List<String> {
        val tree = treeUri() ?: return emptyList()
        return runCatching {
            children(tree).keys.filter { BackupFileCodec.BACKUP_NAME.matches(it) }.sorted()
        }.getOrDefault(emptyList())
    }

    override suspend fun remove(name: String) {
        BackupFolder.requireValidName(name)
        val tree = treeUri() ?: return
        val doc = children(tree)[name] ?: return
        DocumentsContract.deleteDocument(context.contentResolver, doc)
    }

    companion object {
        const val PREFS_NAME = "daftfit.backup"
        const val TREE_KEY = "tree"
        private const val MIME = "application/octet-stream"
    }
}
