package app.strata3d.capture.quality

import kotlin.math.sqrt

/**
 * Whether a photo is blurred, from the middle of the photo at its full resolution.
 *
 * It compares how strongly the brightness changes from one pixel to the next with how strongly it changes over [WIDE]
 * pixels, where the picture has the most detail, along and across. The changes are squared, so that it matters whether
 * an edge happens within one pixel (sharp) or over many (blurred), not how many edges there are. A plain picture is
 * only noise, which looks sharp. After the first photos, one is only called blurred when it is also clearly weaker than
 * the ones before it.
 *
 * On 24 sharp photos of a real scan the ratio was 0.30 or more; the same photos blurred mostly gave 0.19–0.24.
 */
class BlurCheck {
    private val strengths = ArrayList<Double>()

    /** Adds the next photo's [middle] (a crop at full resolution) and says whether it is blurred. */
    fun isBlurred(middle: Picture): Boolean {
        val m = measure(middle)
        val usual = strengths.sorted().getOrNull(strengths.size / 2)
        strengths += m.strength
        if (usual == null || strengths.size <= FEW) return m.ratio < SURE
        return m.ratio < BLURRED && m.strength < 0.5 * usual
    }

    class Measured(val ratio: Double, val strength: Double)

    companion object {
        /** Side of the crop, in photo pixels. */
        const val CROP = 1024
        private const val BLURRED = 0.25
        /** While there is nothing to compare with yet. */
        private const val SURE = 0.22
        private const val FEW = 3
        private const val WIDE = 6
        private const val BLOCKS = 10

        fun measure(middle: Picture): Measured {
            // Half size: averages away noise and the camera's sharpening.
            val p = middle.shrunk(middle.shortSide / 2); val g = p.luma(); val w = p.width; val h = p.height
            if (w < 8 * WIDE || h < 8 * WIDE) return Measured(1.0, 0.0)
            var ratio = 1.0
            for (step in intArrayOf(1, w)) {
                val fine = DoubleArray(BLOCKS * BLOCKS); val wide = DoubleArray(BLOCKS * BLOCKS)
                for (y in 0 until h - WIDE) for (x in 0 until w - WIDE) {
                    val i = y * w + x; val b = y * BLOCKS / (h - WIDE) * BLOCKS + x * BLOCKS / (w - WIDE)
                    val a = (g[i + step] - g[i]).toDouble(); val c = (g[i + WIDE * step] - g[i]).toDouble()
                    fine[b] += a * a; wide[b] += c * c
                }
                val most = wide.indices.sortedByDescending { wide[it] }.take(BLOCKS * BLOCKS / 5).filter { wide[it] > 0 }
                if (most.isNotEmpty()) ratio = minOf(ratio, sqrt(most.sumOf { fine[it] } / most.sumOf { wide[it] }))
            }
            var n = 0; var sum = 0.0; var sq = 0.0
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val i = y * w + x; val l = (g[i - 1] + g[i + 1] + g[i - w] + g[i + w] - 4 * g[i]).toDouble(); sum += l; sq += l * l; n++
            }
            return Measured(ratio, sq / n - (sum / n) * (sum / n))
        }
    }
}
