package io.github.tonieeie.sparedroid

internal object AttachmentTypes {
    fun uploadExtension(mime: String?): String? =
        listOf("jpg", "png", "doc", "docx", "pdf").firstOrNull { mimeOf("file.$it") == mime }

    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "pdf" -> "application/pdf"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        else -> "application/octet-stream"
    }
}
