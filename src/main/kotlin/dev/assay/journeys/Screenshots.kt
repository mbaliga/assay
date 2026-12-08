package dev.assay.journeys

/** The width, height and alpha of a PNG, read from its header without decoding pixels. Null for anything else. */
data class PngInfo(val width: Int, val height: Int, val hasAlpha: Boolean)

object Png {
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    fun read(bytes: ByteArray): PngInfo? {
        if (bytes.size < 33 || !bytes.copyOfRange(0, 8).contentEquals(SIGNATURE)) return null
        if (String(bytes, 12, 4, Charsets.US_ASCII) != "IHDR") return null
        val width = int(bytes, 16)
        val height = int(bytes, 20)
        val colorType = bytes[25].toInt() and 0xFF
        // Colour types 4 and 6 carry an alpha channel; a tRNS chunk adds transparency to the others.
        var alpha = colorType == 4 || colorType == 6
        var offset = 8
        while (!alpha && offset + 8 <= bytes.size) {
            val length = int(bytes, offset)
            val type = String(bytes, offset + 4, 4, Charsets.US_ASCII)
            if (type == "tRNS") alpha = true
            if (type == "IDAT" || type == "IEND" || length < 0) break
            val next = offset.toLong() + 12L + length.toLong()
            if (next > bytes.size) break
            offset = next.toInt()
        }
        if (width <= 0 || height <= 0) return null
        return PngInfo(width, height, alpha)
    }

    private fun int(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
            ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)
}

/**
 * Whether a screenshot can be uploaded to a Google Play phone listing as it is. Flags only; nothing is converted.
 * The rules are Google Play's published phone screenshot limits as Assay understands them (JPEG or 24-bit PNG without
 * alpha, each side 320 to 3,840 px, the long side at most twice the short one). Check the Play Console help before
 * relying on them: Google can change them.
 */
data class PlayCheck(val ready: Boolean, val issues: List<String>)

object PlayStoreScreenshotRules {
    const val MIN_SIDE = 320
    const val MAX_SIDE = 3840

    fun check(info: PngInfo?): PlayCheck {
        if (info == null) return PlayCheck(false, listOf("not a readable PNG"))
        val issues = mutableListOf<String>()
        val short = minOf(info.width, info.height)
        val long = maxOf(info.width, info.height)
        if (short < MIN_SIDE) issues += "shorter side is ${short}px, under ${MIN_SIDE}px"
        if (long > MAX_SIDE) issues += "longer side is ${long}px, over ${MAX_SIDE}px"
        if (long > 2 * short) issues += "aspect ratio ${long}:${short} is longer than 2:1"
        if (info.hasAlpha) issues += "has an alpha channel (Play wants 24-bit PNG or JPEG); flatten before upload"
        return PlayCheck(issues.isEmpty(), issues)
    }
}
