package com.novcloud.echo.data

/**
 * Formats Android does not decode that Echo plays itself (FFmpeg decoders behind its own APE and ASF extractors), by
 * file extension. Their duration comes from the file's own header when the system has none.
 */
object OwnFormats {
    const val MIME_APE = "audio/x-ape"
    const val MIME_WMA = "audio/x-ms-wma"

    fun decoded(nameOrPath: String): Boolean = extension(nameOrPath) in EXTENSIONS

    fun mime(nameOrPath: String): String = when (extension(nameOrPath)) {
        "ape" -> MIME_APE
        "wma", "asf" -> MIME_WMA
        else -> ""
    }

    private fun extension(nameOrPath: String) = nameOrPath.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    private val EXTENSIONS = setOf("ape", "wma", "asf")
}
