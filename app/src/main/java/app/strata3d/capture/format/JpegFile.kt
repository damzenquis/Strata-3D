package app.strata3d.capture.format

import java.io.File
import java.io.InputStream

/**
 * Tells whether a JPEG is all there. Android's decoder accepts a file that was cut short and fills the rest with grey,
 * so this follows the file's own structure to the end-of-image marker. Pure java.io (unit-tested).
 */
object JpegFile {

    fun isJpeg(file: File): Boolean = file.inputStream().use { it.read() == 0xFF && it.read() == 0xD8 }

    fun isComplete(file: File): Boolean = file.inputStream().buffered(BUFFER).use { isComplete(it) }

    /** Data after the end-of-image marker (the clip of a motion photo, a second picture) is fine. */
    fun isComplete(input: InputStream): Boolean {
        if (input.read() != 0xFF || input.read() != SOI) return false
        var hasImage = false
        var marker = nextMarker(input)
        while (true) {
            when (marker) {
                -1 -> return false
                EOI -> return hasImage
                in 0xD0..0xD7, 0x01 -> marker = nextMarker(input)   // no content
                else -> {
                    val hi = input.read(); val lo = input.read()
                    if (hi < 0 || lo < 0) return false
                    if (!skip(input, ((hi shl 8) or lo) - 2)) return false
                    if (marker == SOS) hasImage = true
                    // After a scan header come the picture's bytes, up to the next real marker.
                    marker = if (marker == SOS) endOfScan(input) else nextMarker(input)
                }
            }
        }
    }

    /** The next marker's code, or -1 at the end. Decoders skip stray bytes between segments, and so does this. */
    private fun nextMarker(input: InputStream): Int {
        while (true) {
            var b = input.read()
            if (b < 0) return -1
            if (b != 0xFF) continue
            while (b == 0xFF) b = input.read()
            if (b != 0x00) return b
        }
    }

    private fun endOfScan(input: InputStream): Int {
        while (true) {
            var b = input.read()
            if (b < 0) return -1
            if (b != 0xFF) continue
            while (b == 0xFF) b = input.read()
            // 0xFF00 stands for a plain 0xFF in the data, and restart markers belong to the scan.
            if (b != 0x00 && b !in 0xD0..0xD7) return b
        }
    }

    private fun skip(input: InputStream, count: Int): Boolean {
        if (count < 0) return false
        var left = count.toLong()
        while (left > 0) {
            val n = input.skip(left)
            if (n > 0) left -= n else if (input.read() < 0) return false else left--
        }
        return true
    }

    private const val SOI = 0xD8
    private const val EOI = 0xD9
    private const val SOS = 0xDA
    private const val BUFFER = 64 * 1024
}
