package com.example.nexus.workspace

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

data class WorkspaceEntry(
    val relativePath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long
)

data class SearchHit(
    val relativePath: String,
    val lineNumber: Int,
    val snippet: String
)

internal fun readBoundedUtf8(input: InputStream, maxBytes: Int): String {
    val buffer = ByteArray(8192)
    val out = ByteArrayOutputStream()
    var remaining = maxBytes
    var truncated = false
    while (remaining > 0) {
        val toRead = minOf(buffer.size, remaining)
        val count = input.read(buffer, 0, toRead)
        if (count == -1) break
        out.write(buffer, 0, count)
        remaining -= count
    }
    if (remaining == 0 && input.read() != -1) {
        truncated = true
    }
    val text = out.toString(Charsets.UTF_8.name())
    return if (truncated) "$text\n\n[Truncated at $maxBytes bytes]" else text
}

class WorkspaceManager(private val rootDir: File) {
    init {
        if (!rootDir.exists()) {
            rootDir.mkdirs()
        }
    }

    val rootCanonicalPath: String
        get() = rootDir.canonicalPath

    fun resolveSafePath(relativePath: String): File {
        val cleaned = relativePath.trim().trimStart('/', '\\')
        if (cleaned.contains("..") && isTraversalAttempt(cleaned)) {
            throw SecurityException("Path traversal blocked: '$relativePath'")
        }
        val candidate = if (cleaned.isEmpty()) rootDir else File(rootDir, cleaned)
        val rootCanon = rootDir.canonicalPath
        val candCanon = candidate.canonicalPath
        val allowed = candCanon == rootCanon || candCanon.startsWith(rootCanon + File.separator)
        if (!allowed) {
            throw SecurityException("Path escapes workspace sandbox: '$relativePath'")
        }
        return candidate
    }

    private fun isTraversalAttempt(path: String): Boolean {
        return path.split('/', '\\').any { it == ".." }
    }

    fun list(relativePath: String = ""): List<WorkspaceEntry> {
        val dir = resolveSafePath(relativePath)
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val rootPrefix = rootDir.canonicalPath
        return dir.listFiles().orEmpty()
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
            .map { file ->
                val rel = file.canonicalPath.removePrefix(rootPrefix).trimStart(File.separatorChar)
                WorkspaceEntry(
                    relativePath = rel,
                    name = file.name,
                    isDirectory = file.isDirectory,
                    sizeBytes = if (file.isDirectory) 0L else file.length(),
                    lastModified = file.lastModified()
                )
            }
    }

    fun readFile(relativePath: String, maxBytes: Int = 256 * 1024): String {
        val file = resolveSafePath(relativePath)
        if (!file.exists() || !file.isFile) {
            throw IllegalArgumentException("File does not exist: $relativePath")
        }
        return file.inputStream().use { readBoundedUtf8(it, maxBytes) }
    }

    fun writeFile(relativePath: String, content: String, append: Boolean = false): WorkspaceEntry {
        val file = resolveSafePath(relativePath)
        if (file.canonicalPath == rootCanonicalPath) {
            throw IllegalArgumentException("Path must specify a filename inside nexus_workspace/.")
        }
        file.parentFile?.let { parent ->
            val parentCanon = parent.canonicalPath
            if (parentCanon != rootCanonicalPath && !parentCanon.startsWith(rootCanonicalPath + File.separator)) {
                throw SecurityException("Parent directory escapes sandbox.")
            }
            if (!parent.exists()) parent.mkdirs()
        }
        if (append && file.exists()) {
            file.appendText(content, Charsets.UTF_8)
        } else {
            file.writeText(content, Charsets.UTF_8)
        }
        val rel = file.canonicalPath.removePrefix(rootCanonicalPath).trimStart(File.separatorChar)
        return WorkspaceEntry(rel, file.name, false, file.length(), file.lastModified())
    }

    fun mkdir(relativePath: String): WorkspaceEntry {
        val dir = resolveSafePath(relativePath)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("Failed to create directory: $relativePath")
        }
        val rel = dir.canonicalPath.removePrefix(rootCanonicalPath).trimStart(File.separatorChar)
        return WorkspaceEntry(rel, dir.name, true, 0L, dir.lastModified())
    }

    fun delete(relativePath: String): Boolean {
        val target = resolveSafePath(relativePath)
        if (target.canonicalPath == rootCanonicalPath) {
            throw SecurityException("Cannot delete workspace root.")
        }
        if (!target.exists()) return false
        return target.deleteRecursively()
    }

    fun search(query: String, maxHits: Int = 40): List<SearchHit> {
        if (query.isBlank()) return emptyList()
        val hits = mutableListOf<SearchHit>()
        val lower = query.lowercase()
        fun walk(dir: File) {
            if (hits.size >= maxHits) return
            dir.listFiles().orEmpty().forEach { f ->
                if (hits.size >= maxHits) return
                if (f.isDirectory) {
                    walk(f)
                } else if (f.length() <= 512 * 1024) {
                    val rel = f.canonicalPath.removePrefix(rootCanonicalPath).trimStart(File.separatorChar)
                    runCatching {
                        f.bufferedReader().useLines { lines ->
                            lines.forEachIndexed { idx, line ->
                                if (hits.size < maxHits && line.lowercase().contains(lower)) {
                                    hits.add(SearchHit(rel, idx + 1, line.trim().take(160)))
                                }
                            }
                        }
                    }
                }
            }
        }
        walk(rootDir)
        return hits
    }

    fun stats(): Pair<Int, Long> {
        var count = 0
        var totalBytes = 0L
        fun walk(dir: File) {
            dir.listFiles().orEmpty().forEach { f ->
                if (f.isDirectory) walk(f) else {
                    count++
                    totalBytes += f.length()
                }
            }
        }
        walk(rootDir)
        return count to totalBytes
    }
}

/**
 * Play-Policy compliant Android storage adapter:
 * - Uses app-specific external Documents directory (zero runtime permission)
 * - Optionally integrates with a user-chosen persistable SAF OpenDocumentTree URI for Downloads/Documents
 */
class AndroidStorageAdapter(private val context: Context) {
    private val appDocsDir: File by lazy {
        (context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
            ?: File(context.filesDir, "android_documents")).apply {
            if (!exists()) mkdirs()
        }
    }
    private val sandboxMirror = WorkspaceManager(appDocsDir)

    @Volatile
    private var safTreeUri: Uri? = null

    fun setSafTreeUri(uriString: String) {
        safTreeUri = if (uriString.isBlank()) null else Uri.parse(uriString)
    }

    fun isSafLinked(): Boolean = safTreeUri != null

    fun hasPersistedReadPermission(uriString: String): Boolean {
        if (uriString.isBlank()) return false
        return runCatching {
            val target = Uri.parse(uriString)
            context.contentResolver.persistedUriPermissions.any {
                it.uri == target && it.isReadPermission
            }
        }.getOrDefault(false)
    }

    fun getSafTreeLabel(): String {
        val uri = safTreeUri ?: return "App Documents (Zero-Permission Sandbox)"
        return "SAF Linked: ${uri.lastPathSegment ?: uri}"
    }

    private fun normalizeSegments(relativePath: String): List<String> {
        val trimmed = relativePath.trim().trimStart('/', '\\')
        if (trimmed.isEmpty()) return emptyList()
        val segments = trimmed.split('/', '\\').filter { it.isNotEmpty() && it != "." }
        if (segments.any { it == ".." }) {
            throw SecurityException("Path traversal blocked: '$relativePath'")
        }
        return segments
    }

    fun listFiles(relativePath: String = ""): List<WorkspaceEntry> {
        val segments = normalizeSegments(relativePath)
        val tree = safTreeUri ?: return sandboxMirror.list(segments.joinToString("/"))
        val dirDocId = resolveSafDirDocId(tree, segments, createMissing = false) ?: return emptyList()
        val prefix = if (segments.isEmpty()) "" else segments.joinToString("/") + "/"
        return querySafChildren(tree, dirDocId, prefix)
    }

    fun readFile(relativePath: String, maxBytes: Int = 256 * 1024): String {
        val segments = normalizeSegments(relativePath)
        if (segments.isEmpty()) throw IllegalArgumentException("Missing file path.")
        val tree = safTreeUri ?: return sandboxMirror.readFile(segments.joinToString("/"), maxBytes)
        val parentDocId = resolveSafDirDocId(tree, segments.dropLast(1), createMissing = false)
            ?: throw IllegalArgumentException("Folder does not exist in linked storage: $relativePath")
        val child = findSafChild(tree, parentDocId, segments.last())
            ?: throw IllegalArgumentException("File does not exist in linked storage: $relativePath")
        if (child.isDirectory) throw IllegalArgumentException("Path is a directory: $relativePath")
        val docUri = DocumentsContract.buildDocumentUriUsingTree(tree, child.docId)
        val stream = context.contentResolver.openInputStream(docUri)
            ?: throw IllegalStateException("Unable to open SAF file stream: $relativePath")
        return stream.use { readBoundedUtf8(it, maxBytes) }
    }

    fun writeFile(relativePath: String, content: String): WorkspaceEntry {
        val segments = normalizeSegments(relativePath)
        if (segments.isEmpty()) throw IllegalArgumentException("Missing file path.")
        val tree = safTreeUri ?: return sandboxMirror.writeFile(segments.joinToString("/"), content)
        val parentDocId = resolveSafDirDocId(tree, segments.dropLast(1), createMissing = true)
            ?: throw IllegalStateException("Failed to resolve target directory in linked storage.")
        val fileName = segments.last()
        val existing = findSafChild(tree, parentDocId, fileName)
        val targetUri = if (existing != null && !existing.isDirectory) {
            DocumentsContract.buildDocumentUriUsingTree(tree, existing.docId)
        } else {
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(tree, parentDocId)
            DocumentsContract.createDocument(
                context.contentResolver,
                parentDocUri,
                guessMimeType(fileName),
                fileName
            ) ?: throw IllegalStateException("Failed to create document '$fileName' in linked storage.")
        }

        val bytes = content.toByteArray(Charsets.UTF_8)
        val out = runCatching { context.contentResolver.openOutputStream(targetUri, "wt") }.getOrNull()
            ?: context.contentResolver.openOutputStream(targetUri, "w")
            ?: throw IllegalStateException("Unable to write to SAF document: $fileName")
        out.use { it.write(bytes) }
        val rel = segments.joinToString("/")
        return WorkspaceEntry(rel, fileName, false, bytes.size.toLong(), System.currentTimeMillis())
    }

    fun search(query: String, maxHits: Int = 40): List<SearchHit> {
        if (query.isBlank()) return emptyList()
        val tree = safTreeUri ?: return sandboxMirror.search(query, maxHits)
        val lower = query.lowercase()
        val hits = mutableListOf<SearchHit>()
        val rootDocId = DocumentsContract.getTreeDocumentId(tree)

        fun walk(dirDocId: String, prefix: String, depth: Int) {
            if (hits.size >= maxHits || depth > 3) return
            val children = querySafRawChildren(tree, dirDocId)
            for (child in children) {
                if (hits.size >= maxHits) return
                val rel = "$prefix${child.name}"
                if (child.isDirectory) {
                    walk(child.docId, "$rel/", depth + 1)
                } else if (child.sizeBytes in 1..262_144 && isSearchableText(child.name, child.mimeType)) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, child.docId)
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            val text = readBoundedUtf8(stream, 262_144)
                            text.lineSequence().forEachIndexed { idx, line ->
                                if (hits.size < maxHits && line.lowercase().contains(lower)) {
                                    hits.add(SearchHit(rel, idx + 1, line.trim().take(160)))
                                }
                            }
                        }
                    }
                }
            }
        }
        walk(rootDocId, "", 0)
        return hits
    }

    private data class SafChild(
        val docId: String,
        val name: String,
        val mimeType: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val lastModified: Long
    )

    private fun resolveSafDirDocId(treeUri: Uri, segments: List<String>, createMissing: Boolean): String? {
        var currentId = DocumentsContract.getTreeDocumentId(treeUri)
        for (segment in segments) {
            val child = findSafChild(treeUri, currentId, segment)
            if (child != null && child.isDirectory) {
                currentId = child.docId
            } else if (createMissing && child == null) {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentId)
                val created = DocumentsContract.createDocument(
                    context.contentResolver,
                    parentUri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    segment
                ) ?: return null
                currentId = DocumentsContract.getDocumentId(created)
            } else {
                return null
            }
        }
        return currentId
    }

    private fun querySafChildren(treeUri: Uri, parentDocId: String, prefix: String): List<WorkspaceEntry> {
        return querySafRawChildren(treeUri, parentDocId)
            .sortedWith(compareBy<SafChild> { !it.isDirectory }.thenBy { it.name.lowercase() })
            .map { child ->
                WorkspaceEntry(
                    relativePath = "$prefix${child.name}",
                    name = child.name,
                    isDirectory = child.isDirectory,
                    sizeBytes = child.sizeBytes,
                    lastModified = child.lastModified
                )
            }
    }

    private fun querySafRawChildren(treeUri: Uri, parentDocId: String): List<SafChild> {
        return runCatching {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            val entries = mutableListOf<SafChild>()
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2) ?: ""
                    val size = cursor.getLong(3)
                    val modified = cursor.getLong(4)
                    entries.add(
                        SafChild(
                            docId = docId,
                            name = name,
                            mimeType = mime,
                            isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                            sizeBytes = size,
                            lastModified = modified
                        )
                    )
                }
            }
            entries
        }.getOrDefault(emptyList())
    }

    private fun findSafChild(treeUri: Uri, parentDocId: String, targetName: String): SafChild? {
        return querySafRawChildren(treeUri, parentDocId).firstOrNull { it.name == targetName }
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "json" -> "application/json"
            "md" -> "text/markdown"
            "csv" -> "text/csv"
            "xml" -> "application/xml"
            "html", "htm" -> "text/html"
            else -> "text/plain"
        }
    }

    private fun isSearchableText(name: String, mime: String): Boolean {
        if (mime.startsWith("text/") || mime in setOf("application/json", "application/xml", "application/javascript")) {
            return true
        }
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf("txt", "md", "json", "csv", "log", "xml", "yaml", "yml", "nx", "kt", "java", "py", "js", "ts", "ini", "cfg")
    }
}
