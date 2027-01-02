package app.strata3d.model

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Turns one face of a CAD model, a surface with a border, into triangles. The border's points are used as they are, so
 * neighbouring faces fit together without gaps.
 *
 * The border is laid out flat in the surface's own two parameters, cut into triangles there, and then triangles are
 * divided wherever the surface bulges too far from them.
 */
internal class FaceMesher(private val s: Surface3, private val fine: Fineness, private val checkpoint: () -> Unit = {}) {
    private class Loop(val p: ArrayList<P3>, val u: ArrayList<Double>, val v: ArrayList<Double>, /** Times it goes around the surface. */ val turns: Int) {
        val area: Double get() { var a = 0.0; for (i in p.indices) { val j = (i + 1) % p.size; a += u[i] * v[j] - u[j] * v[i] }; return a / 2 }
        fun move(du: Double, dv: Double) { for (i in p.indices) { u[i] += du; v[i] += dv } }
    }

    private val px = ArrayList<P3>(); private var us = DoubleArray(64); private var vs = DoubleArray(64)
    private var su = 1.0; private var sv = 1.0
    private fun point(p: P3, u: Double, v: Double): Int {
        if (px.size == us.size) { us = us.copyOf(px.size * 2); vs = vs.copyOf(px.size * 2) }
        us[px.size] = u; vs[px.size] = v; px += p
        return px.size - 1
    }

    /**
     * [loops]: closed borders, each running so that the face lies to its left when seen from the surface's outside. Gives the
     * triangles' corners to [out], counter-clockwise from there. False when the border makes no sense.
     */
    fun mesh(loops: List<List<P3>>, out: (P3, P3, P3) -> Unit): Boolean {
        var flat = loops.mapNotNull(::layOut)
        if (flat.isEmpty()) { flat = listOf(all() ?: return false) }
        val border = regions(flat) ?: return false
        for ((outer, holes) in border) { px.clear(); if (!fill(outer, holes, out)) return false }
        return true
    }

    // ---- The border in the surface's parameters ----

    private fun layOut(points: List<P3>): Loop? {
        if (points.size < 2) return null
        val poles = s.poles.map { it to s.at(0.0, it) }
        val size = points.maxOf { (it - points[0]).length }
        val atPole = { p: P3 -> poles.firstOrNull { (it.second - p).length <= 1e-6 * size }?.first }
        val first = points.indices.firstOrNull { atPole(points[it]) == null } ?: return null
        val p = ArrayList<P3>(); val u = ArrayList<Double>(); val v = ArrayList<Double>()
        val w = DoubleArray(2); var hint: DoubleArray? = null; var pole: Double? = null; var poleAt: P3? = null
        fun step(q: P3, closing: Boolean) {
            val at = atPole(q)
            if (at != null) { pole = at; poleAt = q; return }
            s.where(q, w, hint); hint = w.copyOf()
            var a = w[0]; var b = w[1]
            val around = s.uPeriod
            if (u.isNotEmpty()) {
                if (around != null) a += Math.rint((u.last() - a) / around) * around
                s.vPeriod?.let { b += Math.rint((v.last() - b) / it) * it }
                val over = pole
                if (over != null) {
                    // Along the pole the border turns without moving: against u at the upper one, with u at the lower one.
                    val up = over > (b + v.last()) / 2
                    if (around != null) { var d = (a - u.last()).mod(around); if (d < 1e-6 * around || d > around * (1 - 1e-6)) d = if (up) 0.0 else around; if (up) d -= around; a = u.last() + d }
                    val from = u.last(); val n = (ceil(abs(a - from) / ((around ?: abs(a - from)) / 16 + 1e-300)).toInt()).coerceIn(1, 64)
                    for (i in 0..n) { p += poleAt!!; u += from + (a - from) * i / n; v += over }
                    pole = null
                }
            }
            if (!closing) { p += q; u += a; v += b } else { u += a; v += b }
        }
        for (i in points.indices) step(points[(first + i) % points.size], false)
        step(points[first], true)
        val du = u.removeAt(u.size - 1) - u[0]; val dv = v.removeAt(v.size - 1) - v[0]
        val turns = s.uPeriod?.let { Math.rint(du / it).toInt() } ?: 0
        if (turns == 0 && s.vPeriod?.let { abs(dv) > it / 2 } == true) return Loop(p, u, v, AROUND_V)
        return if (p.size < 3) null else Loop(p, u, v, turns)
    }

    private fun all(): Loop? {
        val w = s.whole ?: return null
        val p = ArrayList<P3>(); val u = ArrayList<Double>(); val v = ArrayList<Double>()
        fun side(u0: Double, v0: Double, u1: Double, v1: Double) { for ((a, b) in seam(u0, v0, u1, v1)) { p += s.at(a, b); u += a; v += b } }
        side(w[0], w[2], w[1], w[2]); side(w[1], w[2], w[1], w[3]); side(w[1], w[3], w[0], w[3]); side(w[0], w[3], w[0], w[2])
        // Where the surface meets itself the points have to be the same to the last digit.
        val near = 1e-9 * p.maxOf { (it - p[0]).length }
        for (i in p.indices) for (j in 0 until i) if ((p[i] - p[j]).length <= near) { p[i] = p[j]; break }
        return Loop(p, u, v, 0)
    }

    /** Places on a straight line in the parameters, close enough together for the surface; without the last one. */
    private fun seam(u0: Double, v0: Double, u1: Double, v1: Double): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        fun cut(a: Double, p: P3, b: Double, q: P3, depth: Int) {
            val m = (a + b) / 2; val r = s.at(u0 + (u1 - u0) * m, v0 + (v1 - v0) * m)
            if (depth < 9 && fine.isCoarse((r - (p + q) * 0.5).length, (q - p).length)) { cut(a, p, m, r, depth + 1); cut(m, r, b, q, depth + 1) }
            else out += (u0 + (u1 - u0) * a) to (v0 + (v1 - v0) * a)
        }
        val n = 4; val ps = Array(n + 1) { s.at(u0 + (u1 - u0) * it / n, v0 + (v1 - v0) * it / n) }
        for (i in 0 until n) cut(i.toDouble() / n, ps[i], (i + 1.0) / n, ps[i + 1], 0)
        return out
    }

    /** Sorts the loops into outer borders and the holes in them. Loops that go around the surface are joined along a seam. */
    private fun regions(loops: List<Loop>): List<Pair<Loop, List<Loop>>>? {
        if (loops.any { it.turns == AROUND_V }) return null
        val around = loops.filter { it.turns != 0 }; val others = ArrayList(loops.filter { it.turns == 0 })
        var outer: Loop? = null
        if (around.isNotEmpty()) {
            if (around.any { abs(it.turns) != 1 } || around.size > 2) return null
            val a = around.firstOrNull { it.turns > 0 } ?: around[0]
            val b = around.firstOrNull { it !== a }
            if (b != null && b.turns == a.turns) return null
            outer = if (b == null) cap(a) ?: return null else band(a, b, others)
        }
        if (outer == null) {
            val n = others.indices.maxBy { abs(others[it].area) }
            outer = others.removeAt(n)
            // Files with their borders the wrong way round exist; the surface then tells which side is out.
            if (outer.area < 0) { for (l in others + outer) { l.p.reverse(); l.u.reverse(); l.v.reverse() } }
        }
        // Holes lie inside the outer border, maybe a whole turn further.
        for (h in others) {
            val c = h.u.indices.first()
            search@ for (i in intArrayOf(0, 1, -1, 2, -2)) for (j in intArrayOf(0, 1, -1)) {
                val du = (s.uPeriod ?: if (i == 0) 0.0 else continue) * i; val dv = (s.vPeriod ?: if (j == 0) 0.0 else continue) * j
                if (inside(outer, h.u[c] + du, h.v[c] + dv)) { h.move(du, dv); break@search }
            }
        }
        // A hole that runs the same way as its outer border is another piece of the same face.
        val (pieces, holes) = others.partition { it.area > 0 && !inside(outer, it.u[0], it.v[0]) }
        val out = pieces + outer
        return out.map { o -> o to if (out.size == 1) holes else holes.filter { inside(o, it.u[0], it.v[0]) } }
    }

    private fun inside(l: Loop, x: Double, y: Double): Boolean {
        var r = false; var j = l.p.size - 1
        for (i in l.p.indices) { if ((l.v[i] > y) != (l.v[j] > y) && x < (l.u[j] - l.u[i]) * (y - l.v[i]) / (l.v[j] - l.v[i]) + l.u[i]) r = !r; j = i }
        return r
    }

    /** A loop around a place where the surface ends in a point, such as the top of a sphere. */
    private fun cap(a: Loop): Loop? {
        val mean = a.v.average(); val up = a.turns > 0
        val pole = s.poles.filter { if (up) it > mean else it < mean }.minByOrNull { abs(it - mean) } ?: s.poles.minByOrNull { abs(it - mean) } ?: return null
        return ring(a, 0, null, pole)
    }

    private fun band(a: Loop, b: Loop, holes: List<Loop>): Loop {
        // The seam goes where no hole is.
        val turn = s.uPeriod!!
        val best = a.u.indices.maxBy { i -> holes.minOfOrNull { h -> val lo = h.u.min(); val hi = h.u.max(); val d = (a.u[i] - lo).mod(turn); if (d <= hi - lo) -1.0 else minOf(d - (hi - lo), turn - d) } ?: 0.0 }
        return ring(a, best, b, 0.0)
    }

    private fun ring(a: Loop, start: Int, b: Loop?, pole: Double): Loop {
        val turn = s.uPeriod!! * a.turns
        val p = ArrayList<P3>(); val u = ArrayList<Double>(); val v = ArrayList<Double>()
        fun add(q: P3, x: Double, y: Double) { p += q; u += x; v += y }
        val n = a.p.size
        for (i in 0 until n) { val k = (start + i) % n; add(a.p[k], a.u[k] + if (start + i >= n) turn else 0.0, a.v[k]) }
        val u0 = a.u[start]; val v0 = a.v[start]; val pa = a.p[start]
        val far = ArrayList<Triple<P3, Double, Double>>()   // from u0 to u0 + turn
        if (b == null) { val q = s.at(0.0, pole); for (i in 0..16) far += Triple(q, u0 + turn * i / 16, pole) }
        else {
            // b runs the other way; begin where it is closest to the seam.
            val m = b.p.size; val abs = abs(turn)
            fun off(i: Int) = (b.u[i] - u0).mod(abs).let { if (it > abs / 2) it - abs else it }
            val k = (0 until m).minBy { abs(off(it)) }; val shift = u0 + off(k) - b.u[k]
            for (i in 0..m) { val j = ((k - i) % m + m) % m; val x = b.u[j] + shift; far += Triple(b.p[j], x - Math.rint((x - (u0 + off(k) + turn * i / m)) / abs) * abs, b.v[j]) }
            // Unwrapped step by step rather than by position, for uneven loops.
            for (i in 1..m) { val x = far[i].second; far[i] = far[i].copy(second = x - Math.rint((x - far[i - 1].second) / abs) * abs) }
        }
        val (_, fu, fv) = far[0]
        val seam = seam(u0, v0, fu, fv).drop(1).map { Triple(s.at(it.first, it.second), it.first, it.second) }
        add(pa, u0 + turn, v0)
        for (q in seam) add(q.first, q.second + turn, q.third)
        for (q in far.asReversed()) add(q.first, q.second, q.third)
        for (q in seam.asReversed()) add(q.first, q.second, q.third)
        return Loop(p, u, v, 0)
    }

    // ---- Triangles ----

    private var t = IntArray(0); private var near = IntArray(0); private var count = 0

    private fun fill(outer: Loop, holes: List<Loop>, out: (P3, P3, P3) -> Unit): Boolean {
        scale(outer)
        var ring = IntArray(outer.p.size) { point(outer.p[it], outer.u[it] * su, outer.v[it] * sv) }
        val inner = holes.map { h -> IntArray(h.p.size) { point(h.p[it], h.u[it] * su, h.v[it] * sv) } }.sortedByDescending { h -> h.maxOf { us[it] } }
        reach.clear(); for (h in inner) reach[h] = doubleArrayOf(h.minOf { us[it] }, h.maxOf { us[it] }, h.minOf { vs[it] }, h.maxOf { vs[it] })
        for ((i, h) in inner.withIndex()) ring = bridge(ring, h, inner.subList(i + 1, inner.size)) ?: return false
        val n = ring.size - 2
        if (n < 1) return true
        t = IntArray(n * 3); near = IntArray(n * 3) { -1 }; count = 0
        clip(ring)
        link()
        val queue = IntArray(count * 3) { it }
        flip(queue, queue.size)
        if (!s.isFlat) divide()
        for (i in 0 until count) {
            val a = px[t[i * 3]]; val b = px[t[i * 3 + 1]]; val c = px[t[i * 3 + 2]]
            if (!same(a, b) && !same(b, c) && !same(c, a)) out(a, b, c)     // at a pole two corners are one
        }
        return true
    }

    /** Makes lengths in the parameters comparable with real ones, so that triangles get a good shape. */
    private fun scale(l: Loop) {
        su = 1.0; sv = 1.0
        if (s.isFlat) return
        val u0 = l.u.min(); val u1 = l.u.max(); val v0 = l.v.min(); val v1 = l.v.max()
        var a = 0.0; var b = 0.0; val n = 6
        for (i in 0 until n) for (j in 0 until n) {
            val u = u0 + (u1 - u0) * (i + 0.5) / n; val v = v0 + (v1 - v0) * (j + 0.5) / n; val p = s.at(u, v)
            val hu = (u1 - u0) * 0.02; val hv = (v1 - v0) * 0.02
            if (hu > 0) a += (s.at(u + hu, v) - p).length / hu; if (hv > 0) b += (s.at(u, v + hv) - p).length / hv
        }
        if (a > 0 && a.isFinite()) su = a / (n * n); if (b > 0 && b.isFinite()) sv = b / (n * n)
    }

    private fun turn(a: Int, b: Int, c: Int) = (us[b] - us[a]) * (vs[c] - vs[a]) - (vs[b] - vs[a]) * (us[c] - us[a])

    /** How far each hole reaches. */
    private val reach = java.util.IdentityHashMap<IntArray, DoubleArray>()

    /** Joins a hole to the border by a double edge that crosses nothing. */
    private fun bridge(ring: IntArray, hole: IntArray, rest: List<IntArray>): IntArray? {
        val from = hole.indices.maxBy { us[hole[it]] }; val h = hole[from]
        val far = DoubleArray(ring.size) { val x = us[ring[it]] - us[h]; val y = vs[ring[it]] - vs[h]; x * x + y * y }
        fun crosses(loop: IntArray, o: Int): Boolean {
            for (i in loop.indices) {
                val a = loop[i]; val b = loop[if (i + 1 == loop.size) 0 else i + 1]
                if (max(us[a], us[b]) < minOf(us[h], us[o]) || minOf(us[a], us[b]) > max(us[h], us[o]) || max(vs[a], vs[b]) < minOf(vs[h], vs[o]) || minOf(vs[a], vs[b]) > max(vs[h], vs[o])) continue
                if (same(a, o) || same(b, o) || a == h || b == h) {
                    // Touching at an end is fine, lying on the edge or running over a corner isn't.
                    continue
                }
                val p = turn(h, o, a); val q = turn(h, o, b); val r = turn(a, b, h); val w = turn(a, b, o)
                if ((p > 0) != (q > 0) && (r > 0) != (w > 0) || p == 0.0 && between(h, o, a) || q == 0.0 && between(h, o, b)) return true
            }
            return false
        }
        var chosen = -1
        for (attempt in ring.indices) {
            // The nearest corner that hasn't been tried.
            var i = 0; for (k in far.indices) if (far[k] < far[i]) i = k
            far[i] = Double.POSITIVE_INFINITY
            val o = ring[i]
            // Of the copies of a corner, the one that looks towards the hole.
            val prev = ring[(i + ring.size - 1) % ring.size]; val next = ring[(i + 1) % ring.size]
            val sees = if (turn(prev, o, next) >= 0) turn(o, next, h) > 0 && turn(prev, o, h) > 0 else !(turn(o, next, h) <= 0 && turn(prev, o, h) <= 0)
            if (sees && !crosses(ring, o) && !crosses(hole, o) && rest.none { (reach[it]?.let { b -> b[1] < minOf(us[h], us[o]) || b[0] > max(us[h], us[o]) || b[3] < minOf(vs[h], vs[o]) || b[2] > max(vs[h], vs[o]) } != true) && crosses(it, o) }) { chosen = i; break }
        }
        if (chosen < 0) return null
        val r = IntArray(ring.size + hole.size + 2); var n = 0
        for (i in 0..chosen) r[n++] = ring[i]
        for (i in 0..hole.size) r[n++] = hole[(from + i) % hole.size]
        for (i in chosen until ring.size) r[n++] = ring[i]
        return r
    }

    private fun same(a: P3, b: P3) = a.x == b.x && a.y == b.y && a.z == b.z
    private fun same(a: Int, b: Int) = us[a] == us[b] && vs[a] == vs[b]
    private fun between(a: Int, b: Int, p: Int) = (us[p] - us[a]) * (us[b] - us[a]) + (vs[p] - vs[a]) * (vs[b] - vs[a]) > 0 && (us[p] - us[b]) * (us[a] - us[b]) + (vs[p] - vs[b]) * (vs[a] - vs[b]) > 0

    private fun clip(ring: IntArray) {
        var n = ring.size
        val next = IntArray(n) { (it + 1) % n }; val prev = IntArray(n) { (it + n - 1) % n }
        fun isHollow(i: Int) = turn(ring[prev[i]], ring[i], ring[next[i]]) <= 0
        val hollow = BooleanArray(n) { isHollow(it) }
        // The corners by place, so that only those near a triangle have to be looked at.
        val side = sqrt(n / 2.0).toInt().coerceIn(1, 256)
        val left = ring.minOf { us[it] }; val low = ring.minOf { vs[it] }
        val wide = max(ring.maxOf { us[it] } - left, ring.maxOf { vs[it] } - low).let { if (it > 0) it / side else 1.0 }
        fun cell(d: Double) = (d / wide).toInt().coerceIn(0, side - 1)
        val first = IntArray(side * side) { -1 }; val more = IntArray(n); val gone = BooleanArray(n)
        for (k in 0 until n) { val c = cell(vs[ring[k]] - low) * side + cell(us[ring[k]] - left); more[k] = first[c]; first[c] = k }
        fun isEar(i: Int): Boolean {
            if (hollow[i]) return false
            val a = ring[prev[i]]; val b = ring[i]; val c = ring[next[i]]
            val x0 = minOf(us[a], us[b], us[c]); val x1 = maxOf(us[a], us[b], us[c]); val y0 = minOf(vs[a], vs[b], vs[c]); val y1 = maxOf(vs[a], vs[b], vs[c])
            val cx0 = cell(x0 - left); val cx1 = cell(x1 - left); val cy0 = cell(y0 - low); val cy1 = cell(y1 - low)
            for (cy in cy0..cy1) for (cx in cx0..cx1) { var k = first[cy * side + cx]; while (k >= 0) {
                val q = ring[k]
                if (hollow[k] && !gone[k] && us[q] in x0..x1 && vs[q] in y0..y1 && !same(q, a) && !same(q, b) && !same(q, c) && turn(a, b, q) >= 0 && turn(b, c, q) >= 0 && turn(c, a, q) >= 0) return false
                k = more[k]
            } }
            return true
        }
        var i = 0; var missed = 0
        while (n > 3) {
            if (n and 0x3FF == 0) checkpoint()
            val ear = if (missed < n) isEar(i) else {
                // A border that touches itself: take the smallest corner and go on.
                var k = i; var best = Double.POSITIVE_INFINITY
                var j = i; repeat(n) { val a = abs(turn(ring[prev[j]], ring[j], ring[next[j]])); if (a < best) { best = a; k = j }; j = next[j] }
                i = k; true
            }
            if (!ear) { i = next[i]; missed++; continue }
            missed = 0
            t[count * 3] = ring[prev[i]]; t[count * 3 + 1] = ring[i]; t[count * 3 + 2] = ring[next[i]]; count++
            val a = prev[i]; val b = next[i]
            next[a] = b; prev[b] = a; gone[i] = true; n--
            hollow[a] = isHollow(a); hollow[b] = isHollow(b)
            i = next[b]
        }
        t[count * 3] = ring[prev[i]]; t[count * 3 + 1] = ring[i]; t[count * 3 + 2] = ring[next[i]]; count++
    }

    /** near[k]: the same edge in the neighbouring triangle; edge k runs from corner k to the next one. */
    private fun link() {
        val open = HashMap<Long, Int>(count * 3)
        for (k in 0 until count * 3) {
            val a = t[k]; val b = t[after(k)]
            val other = open.remove((b.toLong() shl 32) or a.toLong())
            if (other != null) { near[k] = other; near[other] = k } else open[(a.toLong() shl 32) or b.toLong()] = k
        }
    }

    private fun after(k: Int) = if (k % 3 == 2) k - 2 else k + 1
    private fun before(k: Int) = if (k % 3 == 0) k + 2 else k - 1
    private fun tie(a: Int, b: Int) { near[a] = b; if (b >= 0) near[b] = a }

    /** Turns edges between two triangles wherever that makes the triangles rounder (Delaunay). */
    private fun flip(start: IntArray, size: Int) {
        var q = start; var n = size; var left = 40L * size + minOf(size.toLong() * size, 4_000_000L)
        while (n > 0 && left-- > 0) {
            val e = q[--n]; val f = near[e]; if (f < 0) continue
            val a = t[e]; val b = t[after(e)]; val c = t[before(e)]; val d = t[before(f)]
            // a-b is shared; c and d are across from it.
            val abc = turn(a, b, c); val bad = turn(b, a, d)
            val cad = turn(c, a, d); val cdb = turn(c, d, b)
            if (cad <= 0 || cdb <= 0) continue
            val eps = 1e-12 * (abs(abc) + abs(bad))
            if (minOf(cad, cdb) <= eps) continue
            if (abc > 0 && bad > 0 && !inCircle(a, b, c, d)) continue
            val ea = after(e); val eb = before(e); val fa = after(f); val fb = before(f)
            val nbc = near[ea]; val nca = near[eb]; val nad = near[fa]; val ndb = near[fb]
            // Triangle of e becomes c, a, d; that of f becomes d, b, c.
            t[e] = c; t[ea] = a; t[eb] = d; t[f] = d; t[fa] = b; t[fb] = c
            tie(e, nca); tie(ea, nad); tie(f, ndb); tie(fa, nbc); tie(eb, fb)
            if (n + 4 > q.size) q = q.copyOf(q.size * 2 + 8)
            q[n++] = e; q[n++] = ea; q[n++] = f; q[n++] = fa
        }
    }

    private fun inCircle(a: Int, b: Int, c: Int, d: Int): Boolean {
        val ax = us[a] - us[d]; val ay = vs[a] - vs[d]; val bx = us[b] - us[d]; val by = vs[b] - vs[d]; val cx = us[c] - us[d]; val cy = vs[c] - vs[d]
        val aa = ax * ax + ay * ay; val bb = bx * bx + by * by; val cc = cx * cx + cy * cy
        val det = ax * (by * cc - bb * cy) - ay * (bx * cc - bb * cx) + aa * (bx * cy - by * cx)
        return det > 1e-9 * sqrt(aa * bb) * cc
    }

    private fun divide() {
        val most = count * 2 + 60_000
        for (round in 0 until 14) {
            var cut = 0
            val edges = count * 3
            for (e in 0 until edges) {
                if (e and 0xFFF == 0) checkpoint()
                val f = near[e]; if (f < e) continue       // the border stays; each other edge once
                val a = t[e]; val b = t[after(e)]
                val u = (us[a] + us[b]) / 2; val v = (vs[a] + vs[b]) / 2
                val m = s.at(u / su, v / sv)
                if (!fine.isCoarse((m - (px[a] + px[b]) * 0.5).length, (px[b] - px[a]).length)) continue
                split(e, f, point(m, u, v)); cut++
                if (count > most) return
            }
            if (cut == 0) return
        }
    }

    private fun split(e: Int, f: Int, m: Int) {
        if (count * 3 + 6 > t.size) { val n = max(t.size * 2, count * 3 + 60); val o = near.size; t = t.copyOf(n); near = near.copyOf(n); near.fill(-1, o, n) }
        val a = t[e]; val b = t[after(e)]; val c = t[before(e)]; val d = t[before(f)]
        val ea = after(e); val fa = after(f); val nbc = near[ea]; val nad = near[fa]
        val g = count * 3; val h = g + 3; count += 2
        // e: a m c, g: m b c, f: b m d, h: m a d
        t[ea] = m; t[g] = m; t[g + 1] = b; t[g + 2] = c
        t[fa] = m; t[h] = m; t[h + 1] = a; t[h + 2] = d
        tie(e, h); tie(g, f); tie(ea, g + 2); tie(g + 1, nbc); tie(fa, h + 2); tie(h + 1, nad)
        flip(intArrayOf(before(e), g + 1, before(f), h + 1), 4)
    }

    private companion object { const val AROUND_V = Int.MAX_VALUE }
}
