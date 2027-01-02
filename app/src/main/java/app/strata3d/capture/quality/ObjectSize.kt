package app.strata3d.capture.quality

import kotlin.math.abs
import kotlin.math.hypot

/**
 * How large the object is in the picture, to say "move closer". It is found by its colour: from the tapped spot (or,
 * in later photos, from the spot of that colour nearest the middle) as far as the colour goes on.
 *
 * It only answers when it can be sure that it found a whole object: with a clear edge, inside the picture, with the
 * same surroundings right next to it as further away, and not itself on something that ends inside the picture (a label
 * on a bottle). Otherwise null.
 */
object ObjectSize {

    /** Shares of the picture's short side below this are too small. */
    const val TOO_SMALL_BELOW = 0.22

    private const val SIDE = 240
    private const val ALIKE = 60.0        // colour distance to the tapped colour within the object
    private const val STEP = 26.0         // between neighbouring pixels within the object
    private const val CONTRAST = 55.0     // between the object and what is next to it
    private const val SURROUNDINGS = 26   // per colour channel, between what is next to it and what is further away

    class Seen(
        /** The object's longer side as a share of the picture's short side. */
        val share: Double,
        /** Its colour, to find it again in the next photo. */
        val color: Int,
    )

    /** The object tapped at ([u], [v]) (0..1), or null when it can't be told from its surroundings. */
    fun at(picture: Picture, u: Double, v: Double): Seen? {
        val p = picture.shrunk(SIDE)
        val x = (u * p.width).toInt().coerceIn(3, p.width - 4); val y = (v * p.height).toInt().coerceIn(3, p.height - 4)
        return measure(p, x, y, median(p, x, y))
    }

    /** The object seen [before], near the middle of a later photo; null when nothing of its colour and about its size is there. */
    fun find(picture: Picture, before: Seen): Seen? {
        val p = picture.shrunk(SIDE)
        val cx = p.width / 2; val cy = p.height / 2; val reach = (0.3 * p.shortSide).toInt()
        var r = 0
        while (r <= reach) {
            for (dy in -r..r step 4) for (dx in -r..r step 4) {
                if (maxOf(abs(dx), abs(dy)) != r) continue
                val here = median(p, cx + dx, cy + dy)
                if (distance(here, before.color) >= ALIKE / 2) continue
                val seen = measure(p, cx + dx, cy + dy, here) ?: continue
                if (seen.share > before.share / 2 && seen.share < before.share * 3) return seen
            }
            r += 4
        }
        return null
    }

    private class Region(val inside: BooleanArray, val x0: Int, val x1: Int, val y0: Int, val y1: Int, val pixels: Int) {
        val size get() = maxOf(x1 - x0, y1 - y0) + 1
        val filled get() = pixels.toDouble() / ((x1 - x0 + 1) * (y1 - y0 + 1))
    }

    /** As far as [color] goes on from ([sx], [sy]); null when that is beyond the picture. */
    private fun grow(p: Picture, sx: Int, sy: Int, color: Int): Region? {
        val w = p.width; val h = p.height
        val inside = BooleanArray(w * h); val queue = IntArray(w * h)
        var head = 0; var tail = 0
        inside[sy * w + sx] = true; queue[tail++] = sy * w + sx
        var x0 = sx; var x1 = sx; var y0 = sy; var y1 = sy
        while (head < tail) {
            val i = queue[head++]; val x = i % w; val y = i / w
            if (x == 0 || y == 0 || x == w - 1 || y == h - 1) return null
            x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y)
            for (n in intArrayOf(i - 1, i + 1, i - w, i + w)) {
                if (!inside[n] && distance(p.rgb[n], color) < ALIKE && distance(p.rgb[n], p.rgb[i]) < STEP) { inside[n] = true; queue[tail++] = n }
            }
        }
        return Region(inside, x0, x1, y0, y1, tail)
    }

    private fun measure(p: Picture, sx: Int, sy: Int, color: Int): Seen? {
        val w = p.width; val h = p.height
        val found = grow(p, sx, sy, color) ?: return null
        val inside = found.inside; val size = found.size
        val x0 = found.x0; val x1 = found.x1; val y0 = found.y0; val y1 = found.y1
        if (size < 6 || found.filled < 0.4) return null
        val cx = (x0 + x1) / 2; val cy = (y0 + y1) / 2
        // Right next to it, and two to three times as far from its middle as its edge, in 16 directions.
        val near = ArrayList<Int>(); val nearAt = ArrayList<Pair<Int, Int>>(); val far = ArrayList<Int>()
        for (k in 0 until 16) {
            val a = 2 * Math.PI * k / 16; val dx = Math.cos(a); val dy = Math.sin(a)
            var d = 0
            fun inBounds(q: Double) = (cx + dx * q).toInt() in 1 until w - 1 && (cy + dy * q).toInt() in 1 until h - 1
            fun pixel(q: Double) = p.rgb[(cy + dy * q).toInt() * w + (cx + dx * q).toInt()]
            var edge = 0
            while (inBounds(d.toDouble()) && d < size) { if (inside[(cy + dy * d).toInt() * w + (cx + dx * d).toInt()]) edge = d; d++ }
            if (inBounds(edge + 5.0)) { near += pixel(edge + 5.0); nearAt += (cx + dx * (edge + 5)).toInt() to (cy + dy * (edge + 5)).toInt() }
            for (m in doubleArrayOf(1.0, 1.3, 1.6)) if (inBounds(m * size)) far += pixel(m * size)
        }
        if (near.size < 10 || far.size < 16) return null
        // What is next to it must differ from the object, and be within the colours found further away: on a printed
        // page that is ink, paper or any grey between them.
        val ranges = intArrayOf(16, 8, 0).map { shift ->
            val c = far.map { it shr shift and 0xFF }.sorted(); val cut = c.size * 15 / 100
            shift to c[cut] - SURROUNDINGS..c[c.size - 1 - cut] + SURROUNDINGS
        }
        val contrast = near.count { distance(it, color) > CONTRAST }.toDouble() / near.size
        val same = near.count { n -> ranges.all { (shift, range) -> (n shr shift and 0xFF) in range } }.toDouble() / near.size
        if (contrast < 0.7 || same < 0.6) return null
        // A label or a logo: what is around it ends inside the picture too, so that is the object, or part of it.
        for (i in nearAt.indices step 4) {
            val around = grow(p, nearAt[i].first, nearAt[i].second, near[i]) ?: continue
            if (around.x0 <= x0 && around.x1 >= x1 && around.y0 <= y0 && around.y1 >= y1) return null
        }
        return Seen(size.toDouble() / p.shortSide, color)
    }

    private fun median(p: Picture, x: Int, y: Int): Int {
        val r = IntArray(9); val g = IntArray(9); val b = IntArray(9); var i = 0
        for (dy in -1..1) for (dx in -1..1) {
            val q = p.rgb[(y + dy).coerceIn(0, p.height - 1) * p.width + (x + dx).coerceIn(0, p.width - 1)]
            r[i] = q shr 16 and 0xFF; g[i] = q shr 8 and 0xFF; b[i++] = q and 0xFF
        }
        r.sort(); g.sort(); b.sort()
        return (r[4] shl 16) or (g[4] shl 8) or b[4]
    }

    private fun distance(a: Int, b: Int): Double {
        val dr = (a shr 16 and 0xFF) - (b shr 16 and 0xFF); val dg = (a shr 8 and 0xFF) - (b shr 8 and 0xFF); val db = (a and 0xFF) - (b and 0xFF)
        return hypot(hypot(dr.toDouble(), dg.toDouble()), db.toDouble())
    }
}
