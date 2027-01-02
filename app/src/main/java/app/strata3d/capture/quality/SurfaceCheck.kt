package app.strata3d.capture.quality

import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Whether the object and what it stands on give the reconstruction anything to recognise.
 *
 * Photos are placed by finding the same spots again in other photos. A plain surface has no spots, stripes have none
 * along their length, and a repeating pattern has many that look the same. So this counts, in a circle around the
 * tapped object, the places that have a corner ([MIN_CORNER]) *and* look different from everything near them
 * ([SAME]). The object counts too: a large printed box on a plain table is fine. What is behind the object doesn't.
 *
 * Tuned on a failed scan of a white cube on a glossy striped desk (0–9 %) against drawn newspaper (from 14 %).
 */
object SurfaceCheck {

    /** Percentage of distinct places below which the surface is reported as hard to scan. */
    const val HARD_BELOW = 10.0

    private const val SIDE = 360          // short side the picture is examined at
    private const val RADIUS = 0.42       // of the short side, around the object
    private const val ABOVE = 0.25        // of that circle, how far up from the tapped spot
    private const val CELL = 12
    private const val MIN_CORNER = 4f
    private const val SAME = 0.8f         // correlation from which two places look the same
    private const val EVERY = 4           // corners compared: one in this many
    // The comparison runs at half size:
    private const val HALF = 7            // patch of 15 × 15
    private const val REACH = 25          // how far around a place look-alikes are searched
    private const val OWN = 4             // closer than this it is the place itself

    fun isHard(picture: Picture, u: Double, v: Double) = distinctPercent(picture, u, v) < HARD_BELOW

    /** Percentage of the places around ([u], [v]) (0..1 in the picture) that can be recognised again. */
    fun distinctPercent(picture: Picture, u: Double, v: Double): Double {
        val p = picture.shrunk(SIDE)
        val w = p.width; val h = p.height
        val g = smooth(p.luma(), w, h)
        val corner = corners(g, w, h)
        val hw = w / 2; val hh = h / 2
        val half = FloatArray(hw * hh) { i ->
            val x = i % hw * 2; val y = i / hw * 2
            (g[y * w + x] + g[y * w + x + 1] + g[(y + 1) * w + x] + g[(y + 1) * w + x + 1]) / 4
        }
        val cx = u * w; val cy = v * h; val r = RADIUS * p.shortSide
        var places = 0; var withCorner = 0; var compared = 0; var distinct = 0
        // Not above the object: from a low angle that is the room behind it, which hides a plain table.
        var y = maxOf(0, (cy - ABOVE * r).toInt())
        while (y + CELL <= minOf(h.toDouble(), cy + r)) {
            var x = maxOf(0, (cx - r).toInt())
            while (x + CELL <= minOf(w.toDouble(), cx + r)) {
                val dx = x + CELL / 2 - cx; val dy = y + CELL / 2 - cy
                if (dx * dx + dy * dy <= r * r) {
                    places++
                    var best = 0f; var bx = 0; var by = 0
                    for (yy in y until y + CELL) for (xx in x until x + CELL) if (corner[yy * w + xx] > best) { best = corner[yy * w + xx]; bx = xx; by = yy }
                    if (best >= MIN_CORNER) {
                        if (withCorner % EVERY == 0) looksUnique(half, hw, hh, bx / 2, by / 2)?.let { compared++; if (it) distinct++ }
                        withCorner++
                    }
                }
                x += CELL
            }
            y += CELL
        }
        if (places == 0 || compared == 0) return 0.0
        return 100.0 * withCorner / places * distinct / compared
    }

    /** True when nothing near ([x], [y]) looks like it; null too close to the edge to tell. */
    private fun looksUnique(g: FloatArray, w: Int, h: Int, x: Int, y: Int): Boolean? {
        if (x < HALF || y < HALF || x + HALF >= w || y + HALF >= h) return null
        val size = 2 * HALF + 1; val n = size * size
        val patch = FloatArray(n); var mean = 0f
        for (i in 0 until n) { patch[i] = g[(y - HALF + i / size) * w + x - HALF + i % size]; mean += patch[i] }
        mean /= n
        var own = 0f
        for (i in 0 until n) { patch[i] -= mean; own += patch[i] * patch[i] }
        if (own <= 0f) return false
        for (qy in maxOf(HALF, y - REACH)..minOf(h - 1 - HALF, y + REACH)) for (qx in maxOf(HALF, x - REACH)..minOf(w - 1 - HALF, x + REACH)) {
            if ((qx - x) * (qx - x) + (qy - y) * (qy - y) <= OWN * OWN) continue
            var sum = 0f; var sq = 0f; var dot = 0f; var i = 0
            for (yy in qy - HALF..qy + HALF) {
                var k = yy * w + qx - HALF
                for (c in 0 until size) { val q = g[k++]; sum += q; sq += q * q; dot += q * patch[i++] }
            }
            val energy = sq - sum * sum / n
            if (energy > 0f && dot >= SAME * sqrt(energy * own)) return false
        }
        return true
    }

    /** Shi–Tomasi corner strength: the change of brightness in the direction it changes least, over 7 × 7 pixels. */
    private fun corners(g: FloatArray, w: Int, h: Int): FloatArray {
        val xx = FloatArray(w * h); val xy = FloatArray(w * h); val yy = FloatArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val gx = (g[i - w + 1] - g[i - w - 1] + 2 * (g[i + 1] - g[i - 1]) + g[i + w + 1] - g[i + w - 1]) / 8
            val gy = (g[i + w - 1] - g[i - w - 1] + 2 * (g[i + w] - g[i - w]) + g[i + w + 1] - g[i - w + 1]) / 8
            xx[i] = gx * gx; xy[i] = gx * gy; yy[i] = gy * gy
        }
        val out = FloatArray(w * h)
        for (y in 4 until h - 4) for (x in 4 until w - 4) {
            var a = 0f; var b = 0f; var c = 0f
            for (dy in -3..3) { var k = (y + dy) * w + x - 3; for (dx in 0..6) { a += xx[k]; b += xy[k]; c += yy[k]; k++ } }
            a /= 49; b /= 49; c /= 49
            out[y * w + x] = (a + c) / 2 - sqrt((a - c) * (a - c) / 4 + b * b)
        }
        return out
    }

    /** Gaussian, 1 pixel. */
    private fun smooth(g: FloatArray, w: Int, h: Int): FloatArray {
        val k = FloatArray(4) { exp(-it * it / 2f) }.also { val s = it[0] + 2 * (it[1] + it[2] + it[3]); for (i in it.indices) it[i] /= s }
        fun pass(src: FloatArray, dx: Int, dy: Int) = FloatArray(w * h) { i ->
            val x = i % w; val y = i / w; var s = k[0] * src[i]
            for (d in 1..3) {
                s += k[d] * (src[(y - d * dy).coerceAtLeast(0) * w + (x - d * dx).coerceAtLeast(0)] + src[(y + d * dy).coerceAtMost(h - 1) * w + (x + d * dx).coerceAtMost(w - 1)])
            }
            s
        }
        return pass(pass(g, 1, 0), 0, 1)
    }
}
