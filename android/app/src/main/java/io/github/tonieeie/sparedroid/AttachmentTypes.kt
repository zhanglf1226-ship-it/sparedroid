package io.github.tonieeie.sparedroid

internal object AttachmentTypes {
    private val CONTEXT_DOC_EXTS = setOf("pdf", "doc", "docx", "xlsx", "txt", "md")

    fun uploadExtension(mime: String?): String? =
        listOf("jpg", "png", "doc", "docx", "pdf").firstOrNull { mimeOf("file.$it") == mime }

    fun contextDocumentExtension(mime: String?, filename: String?): String? {
        val m = mime?.substringBefore(';')?.trim()?.lowercase()
        val fromMime = when (m) {
            "application/pdf" -> "pdf"
            "application/msword" -> "doc"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
            "text/plain" -> "txt"
            "text/markdown", "text/x-markdown" -> "md"
            else -> null
        }
        if (fromMime != null) return fromMime
        val ext = filename?.substringAfterLast('.', "")?.trim()?.lowercase().orEmpty()
        return if (ext in CONTEXT_DOC_EXTS) ext else null
    }

    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "pdf" -> "application/pdf"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "txt" -> "text/plain"
        "md" -> "text/markdown"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        else -> "application/octet-stream"
    }
}
