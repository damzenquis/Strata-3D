package app.strata3d.capture.quality

/** A small colour picture in memory (0xRRGGBB, row by row), for the checks that run while scanning. */
class Picture(val width: Int, val height: Int, val rgb: IntArray) {
    init { require(width > 0 && height > 0 && rgb.size >= width * height) }

    val shortSide: Int get() = minOf(width, height)

    /** This picture made smaller so that its short side is [side] pixels, each the mean of the area it covers. */
    fun shrunk(side: Int): Picture {
        if (shortSide <= side) return this
        val w = maxOf(1, (width.toLong() * side / shortSide).toInt()); val h = maxOf(1, (height.toLong() * side / shortSide).toInt())
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val y0 = (y.toLong() * height / h).toInt(); val y1 = maxOf(y0 + 1, ((y + 1L) * height / h).toInt())
            for (x in 0 until w) {
                val x0 = (x.toLong() * width / w).toInt(); val x1 = maxOf(x0 + 1, ((x + 1L) * width / w).toInt())
                var r = 0; var g = 0; var b = 0
                for (yy in y0 until y1) for (xx in x0 until x1) {
                    val p = rgb[yy * width + xx]; r += p shr 16 and 0xFF; g += p shr 8 and 0xFF; b += p and 0xFF
                }
                val n = (y1 - y0) * (x1 - x0)
                out[y * w + x] = (r / n shl 16) or (g / n shl 8) or (b / n)
            }
        }
        return Picture(w, h, out)
    }

    /** Brightness 0..255 of every pixel. */
    fun luma() = FloatArray(width * height) { i ->
        val p = rgb[i]; 0.299f * (p shr 16 and 0xFF) + 0.587f * (p shr 8 and 0xFF) + 0.114f * (p and 0xFF)
    }
}
