package dev.estante.core.cover

/** Generated placeholder artwork for books that have no cover image. */
object Covers {

    /**
     * Low-saturation tonal gradient pairs for books without artwork. They stay
     * inside the neutral palette instead of competing with real covers.
     */
    private val GRADIENTS: List<Pair<String, String>> = listOf(
        "#4A4A4A" to "#262626",
        "#454B54" to "#24282E",
        "#4D4640" to "#29241F",
        "#3F4A47" to "#202724",
        "#4C4751" to "#27242B",
        "#4E4A3F" to "#28251E",
        "#3F4652" to "#1F232A",
        "#4B4242" to "#272020",
    )

    /** Deterministic two-colour gradient (hex) derived from a seed string. */
    fun gradientHex(seed: String): Pair<String, String> {
        var hash: Long = -3750763034362895579L // FNV-1a 64-bit offset basis
        for (byte in seed.toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toLong() and 0xFF)
            hash *= 1099511628211L
        }
        val index = ((hash and 0x7FFF_FFFF_FFFF_FFFFL) % GRADIENTS.size).toInt()
        return GRADIENTS[index]
    }

    /** Up to two initials, used on the generated cover. */
    fun monogram(title: String): String = title
        .split(Regex("\\s+"))
        .asSequence()
        .filter { it.isNotEmpty() }
        .take(2)
        .mapNotNull { it.firstOrNull() }
        .joinToString("")
        .uppercase()

    /** Guess an image MIME type from its leading bytes. */
    fun mimeFor(bytes: ByteArray): String = when {
        bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> "image/png"
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
        bytes.size >= 4 && bytes.startsWith("GIF8") -> "image/gif"
        bytes.size >= 4 && bytes.startsWith("RIFF") -> "image/webp"
        bytes.size >= 2 && bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte() -> "image/bmp"
        else -> "image/png"
    }

    /** The extension that matches a cover's bytes, for storing it on disk. */
    fun extensionFor(mime: String): String = when {
        mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
        mime.contains("gif") -> "gif"
        mime.contains("webp") -> "webp"
        mime.contains("bmp") -> "bmp"
        else -> "png"
    }

    private fun ByteArray.startsWith(prefix: String): Boolean =
        size >= prefix.length && prefix.indices.all { this[it] == prefix[it].code.toByte() }
}
