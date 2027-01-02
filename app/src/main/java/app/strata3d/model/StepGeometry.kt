package app.strata3d.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/** A point or direction. */
internal class P3(@JvmField val x: Double, @JvmField val y: Double, @JvmField val z: Double) {
    operator fun plus(o: P3) = P3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: P3) = P3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = P3(x * s, y * s, z * s)
    infix fun dot(o: P3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: P3) = P3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    val length get() = sqrt(x * x + y * y + z * z)
    fun unit(): P3? { val l = length; return if (l > 1e-300 && l.isFinite()) this * (1 / l) else null }
}

/** A position with three axes at right angles; also used as a transform from its own coordinates. */
internal class Frame(val o: P3, val x: P3, val y: P3, val z: P3) {
    fun at(a: Double, b: Double, c: Double) = P3(o.x + a * x.x + b * y.x + c * z.x, o.y + a * x.y + b * y.y + c * z.y, o.z + a * x.z + b * y.z + c * z.z)
    fun at(p: P3) = at(p.x, p.y, p.z)
    fun turn(p: P3) = at(p) - o
    fun local(p: P3): P3 { val d = p - o; return P3(d dot x, d dot y, d dot z) }

    companion object {
        val WORLD = Frame(P3(0.0, 0.0, 0.0), P3(1.0, 0.0, 0.0), P3(0.0, 1.0, 0.0), P3(0.0, 0.0, 1.0))

        fun of(o: P3, axis: P3?, ref: P3?): Frame {
            val z = axis?.unit() ?: WORLD.z
            val along = { r: P3 -> (r - z * (r dot z)).takeIf { it.length > 1e-9 * r.length }?.unit() }
            val x = ref?.let(along) ?: along(WORLD.x)?.takeIf { abs(z.x) < 0.9 } ?: along(WORLD.y)!!
            return Frame(o, x, z cross x, z)
        }

        /** The transform that takes [from] to [to]. */
        fun between(from: Frame, to: Frame): Frame {
            val turn = { p: P3 -> to.turn(P3(p dot from.x, p dot from.y, p dot from.z)) }
            return Frame(to.at(from.local(WORLD.o)), turn(WORLD.x), turn(WORLD.y), turn(WORLD.z))
        }
    }

    /** This transform after [first]. */
    fun after(first: Frame) = Frame(at(first.o), turn(first.x), turn(first.y), turn(first.z))
}

// ---- Curves ----

internal abstract class Curve {
    abstract fun at(t: Double): P3
    /** Where the curve begins and ends; infinite for lines and the like. */
    open val from: Double get() = Double.NEGATIVE_INFINITY
    open val to: Double get() = Double.POSITIVE_INFINITY
    /** It closes on itself after this much. */
    open val period: Double? get() = null
    /** How many pieces to begin with when it is looked at point by point. */
    open val pieces: Int get() = 8

    /** Where [p], which lies on the curve, is along it. */
    open fun where(p: P3): Double = closest { at(it) - p }

    /** The place at which [off] is smallest. */
    fun closest(hint: Double? = null, off: (Double) -> P3): Double {
        val bounded = from.isFinite() && to.isFinite()
        val span = if (bounded) to - from else 1.0
        fun refine(start: Double): Double {
            var t = start; var r = off(t); var best = r.length; val h = span * 1e-6
            for (round in 0 until 30) {
                val d = (off(t + h) - off(t - h)) * (0.5 / h)
                val dd = d dot d; if (dd <= 0) break
                var step = -(r dot d) / dd; var moved = false
                for (half in 0 until 12) {
                    var n = t + step
                    if (bounded) n = period?.let { from + (n - from).mod(it) } ?: n.coerceIn(from, to)
                    val q = off(n); val l = q.length
                    if (l < best) { moved = abs(n - t) > 1e-14 * span; t = n; r = q; best = l; break }
                    step /= 2
                }
                if (!moved) break
            }
            return t
        }
        if (hint != null || !bounded) return refine(hint ?: 0.0)
        val n = pieces * 6
        val l = DoubleArray(n + 1) { off(from + span * it / n).length }
        // The two best dips: a curve can pass close to itself.
        val dips = (0..n).filter { (it == 0 || l[it] <= l[it - 1]) && (it == n || l[it] <= l[it + 1]) }.sortedBy { l[it] }.take(3)
        return dips.map { refine(from + span * it / n) }.minBy { off(it).length }
    }
}

internal class LineCurve(val o: P3, val d: P3) : Curve() {
    override fun at(t: Double) = o + d * t
    override fun where(p: P3) = ((p - o) dot d) / (d dot d)
    override val pieces get() = 1
}

internal class EllipseCurve(val f: Frame, val a: Double, val b: Double) : Curve() {
    override fun at(t: Double) = f.at(a * cos(t), b * sin(t), 0.0)
    override fun where(p: P3): Double { val q = f.local(p); return atan2(q.y / b, q.x / a).let { if (it < 0) it + 2 * PI else it } }
    override val from get() = 0.0
    override val to get() = 2 * PI
    override val period get() = 2 * PI
    override val pieces get() = 8
}

internal class ParabolaCurve(val f: Frame, val focal: Double) : Curve() {
    override fun at(t: Double) = f.at(focal * t * t, 2 * focal * t, 0.0)
    override fun where(p: P3) = f.local(p).y / (2 * focal)
}

internal class HyperbolaCurve(val f: Frame, val a: Double, val b: Double) : Curve() {
    override fun at(t: Double) = f.at(a * cosh(t), b * sinh(t), 0.0)
    override fun where(p: P3): Double { val s = f.local(p).y / b; return ln(s + sqrt(s * s + 1)) }
}

internal class PolylineCurve(val p: List<P3>) : Curve() {
    override val from get() = 0.0
    override val to get() = (p.size - 1).toDouble()
    override val pieces get() = p.size - 1
    override fun at(t: Double): P3 { val i = t.toInt().coerceIn(0, p.size - 2); return p[i] + (p[i + 1] - p[i]) * (t - i) }
}

internal class TrimmedCurve(val c: Curve, override val from: Double, override val to: Double) : Curve() {
    override fun at(t: Double) = c.at(t)
    override val pieces get() = c.pieces
}

/** Several curves one after the other, each counted from its number to the next. */
internal class JoinedCurve(val parts: List<Pair<Curve, Boolean>>) : Curve() {
    override val from get() = 0.0
    override val to get() = parts.size.toDouble()
    override val pieces get() = parts.sumOf { it.first.pieces }
    override fun at(t: Double): P3 {
        val i = t.toInt().coerceIn(0, parts.size - 1); val (c, forward) = parts[i]
        val s = if (forward) t - i else 1 - (t - i)
        return c.at(c.from + (c.to - c.from) * s)
    }
}

/** The knots and basis functions of a B-spline in one direction. */
internal class Knots(val degree: Int, val k: DoubleArray, count: Int) {
    val from = k[degree]
    val to = k[count]
    private val last = count - 1
    /** The places where its pieces meet. */
    val joints: List<Double> = k.filter { it in from..to }.distinct()

    fun span(t: Double): Int {
        if (t >= k[last + 1]) { var i = last; while (i > degree && k[i] >= k[i + 1]) i--; return i }
        var lo = degree; var hi = last + 1
        while (hi - lo > 1) { val m = (lo + hi) ushr 1; if (t < k[m]) hi = m else lo = m }
        return lo
    }

    /** The values of the basis functions that count at [t], and how fast they change, into [n] and [d]. */
    fun basis(s: Int, t: Double, n: DoubleArray, d: DoubleArray) {
        n[0] = 1.0; d.fill(0.0)
        for (j in 1..degree) {
            if (j == degree) {
                // The change follows from the functions one degree lower.
                for (r in 0 until j) { val w = k[s + r + 1] - k[s + r + 1 - j]; val q = if (w > 0) j * n[r] / w else 0.0; d[r] -= q; d[r + 1] += q }
            }
            var saved = 0.0
            for (r in 0 until j) {
                val right = k[s + r + 1] - t; val left = t - k[s + 1 - j + r]; val w = right + left
                val q = if (w != 0.0) n[r] / w else 0.0
                n[r] = saved + right * q; saved = left * q
            }
            n[j] = saved
        }
    }

    companion object {
        fun of(degree: Int, knots: DoubleArray, count: Int): Knots {
            if (degree !in 1..25 || count <= degree || knots.size < count + degree + 1) throw StepParseException("The STEP file has a damaged curve.")
            return Knots(degree, knots, count)
        }
    }
}

internal class SplineCurve(private val k: Knots, private val p: List<P3>, private val w: DoubleArray?) : Curve() {
    override val from get() = k.from
    override val to get() = k.to
    override val pieces get() = ((k.joints.size - 1) * if (k.degree == 1) 1 else 2).coerceIn(1, 400)
    /** Where it may have a corner; the points there are kept. */
    val joints get() = k.joints
    private val n = DoubleArray(k.degree + 1); private val d = DoubleArray(k.degree + 1)
    override val period: Double? = (to - from).takeIf { val a = at(from); val b = at(to); (a - b).length <= 1e-7 * p.maxOf { (it - a).length } }

    override fun at(t: Double): P3 {
        // A closed one goes on past its end.
        val turn = period
        val c = if (turn != null && (t < from || t > to)) from + (t - from).mod(turn) else t.coerceIn(from, to)
        val s = k.span(c); k.basis(s, c, n, d)
        var x = 0.0; var y = 0.0; var z = 0.0; var sum = 0.0
        for (i in 0..k.degree) { val j = s - k.degree + i; val f = n[i] * (w?.get(j) ?: 1.0); val q = p[j]; x += f * q.x; y += f * q.y; z += f * q.z; sum += f }
        return if (w == null) P3(x, y, z) else P3(x / sum, y / sum, z / sum)
    }
}

// ---- Surfaces ----

/** A surface over two parameters. Its outside is where (along u) x (along v) points. */
internal abstract class Surface3 {
    abstract fun at(u: Double, v: Double): P3
    /** The parameters of a point on the surface, into [out]. [hint]: those of a point nearby. */
    abstract fun where(p: P3, out: DoubleArray, hint: DoubleArray?)
    open val uPeriod: Double? get() = null
    open val vPeriod: Double? get() = null
    /** Values of v at which the whole line along u is one point, such as the poles of a sphere. */
    open val poles: List<Double> get() = emptyList()
    /** All of it, as u from, u to, v from, v to; for faces without an edge. */
    open val whole: DoubleArray? get() = null
    open val isFlat: Boolean get() = false
}

internal class PlaneSurface(val f: Frame) : Surface3() {
    override fun at(u: Double, v: Double) = f.at(u, v, 0.0)
    override fun where(p: P3, out: DoubleArray, hint: DoubleArray?) { val q = f.local(p); out[0] = q.x; out[1] = q.y }
    override val isFlat get() = true
}

/** A cone, or a cylinder when [slope] is 0. */
internal class ConeSurface(val f: Frame, val r: Double, val slope: Double) : Surface3() {
    override fun at(u: Double, v: Double): P3 { val q = r + v * slope; return f.at(q * cos(u), q * sin(u), v) }
    override fun where(p: P3, out: DoubleArray, hint: DoubleArray?) {
        val q = f.local(p); val s = if (r + q.z * slope < 0) -1.0 else 1.0
        out[0] = atan2(s * q.y, s * q.x); out[1] = q.z
    }
    override val uPeriod get() = 2 * PI
    override val poles = if (slope == 0.0) emptyList() else listOf(-r / slope)
}

internal class SphereSurface(val f: Frame, val r: Double) : Surface3() {
    override fun at(u: Double, v: Double) = f.at(r * cos(v) * cos(u), r * cos(v) * sin(u), r * sin(v))
    override fun where(p: P3, out: DoubleArray, hint: DoubleArray?) { val q = f.local(p); out[0] = atan2(q.y, q.x); out[1] = atan2(q.z, hypot(q.x, q.y)) }
    override val uPeriod get() = 2 * PI
    override val poles get() = listOf(-PI / 2, PI / 2)
    override val whole get() = doubleArrayOf(0.0, 2 * PI, -PI / 2, PI / 2)
}

internal class TorusSurface(val f: Frame, val big: Double, val small: Double) : Surface3() {
    override fun at(u: Double, v: Double): P3 { val q = big + small * cos(v); return f.at(q * cos(u), q * sin(u), small * sin(v)) }
    override fun where(p: P3, out: DoubleArray, hint: DoubleArray?) {
        val q = f.local(p)
        out[0] = atan2(q.y, q.x); out[1] = atan2(q.z, hypot(q.x, q.y) - big)
    }
    override val uPeriod get() = 2 * PI
    override val vPeriod get() = 2 * PI
    override val whole get() = doubleArrayOf(0.0, 2 * PI, 0.0, 2 * PI)
}

/** A curve moved along a direction. */
internal class ExtrudedSurface(val c: Curve, val d: P3) : Surface3() {
    private val axis = d.unit() ?: Frame.WORLD.z
    override fun at(u: Double, v: Double) = c.at(u) + d * v
    override fun where(p: P3, out: DoubleArray, hint: DoubleArray?) {
        val across = { u: Double -> (c.at(u) - p).let { it - axis * (it dot axis) } }
        var u = c.closest(hint?.let { c.period?.let { q -> c.from + (it[0] - c.from).mod(q) } ?: it[0] }, across)
        if (hint != null && across(u).length > 1e-5 * (1 + (p - c.at(u)).length)) u = c.closest(null, across)
        out[0] = u; out[1] = ((p - c.at(u)) dot d) / (d dot d)
    }
    override val uPeriod get() = c.period
}

/** A curve turned around an axis: u is the angle, v goes along the curve. */
internal class TurnedSurface(val c: Curve, o: P3, axis: P3) : Surface3() {
    private val f = Frame.of(o, axis, null)
    override fun at(u: Double, v: Double): P3 { val q = f.local(c.at(v)); val s = sin(u); val k = cos(u); return f.at(q.x * k - q.y * s, q.x * s + q.y * k, q.z) }
    private fun flat(p: P3): P3 { val q = f.local(p); return P3(hypot(q.x, q.y), q.z, 0.0) }
    override fun where(p: P3, out: DoubleArray, hint: DoubleArray?) {
        val w = flat(p); val off = { v: Double -> flat(c.at(v)) - w }
        var v = c.closest(hint?.let { c.period?.let { q -> c.from + (it[1] - c.from).mod(q) } ?: it[1] }, off)
        if (hint != null && off(v).length > 1e-5 * (1 + w.length)) v = c.closest(null, off)
        val a = f.local(p); val b = f.local(c.at(v))
        out[0] = atan2(a.y, a.x) - atan2(b.y, b.x); out[1] = v
    }
    override val uPeriod get() = 2 * PI
    override val vPeriod get() = c.period
    override val poles: List<Double> = run {
        val size = if (c.from.isFinite()) (c.at(c.from) - c.at((c.from + c.to) / 2)).length else 1.0
        val at = if (c.from.isFinite() && c.to.isFinite()) listOf(c.from, c.to) else listOf(c.closest { v -> flat(c.at(v)).let { P3(it.x, 0.0, 0.0) } })
        if (c.period != null && c !is EllipseCurve) emptyList() else at.filter { flat(c.at(it)).x <= 1e-7 * (1 + size) }
    }
}

internal class SplineSurface(private val ku: Knots, private val kv: Knots, private val p: Array<Array<P3>>, private val w: Array<DoubleArray>?) : Surface3() {
    private val nu = DoubleArray(ku.degree + 1); private val du = DoubleArray(ku.degree + 1)
    private val nv = DoubleArray(kv.degree + 1); private val dv = DoubleArray(kv.degree + 1)
    private val size: Double = p[0][0].let { a -> p.maxOf { row -> row.maxOf { (it - a).length } } }.coerceAtLeast(1e-12)
    private val su = ku.to - ku.from; private val sv = kv.to - kv.from
    private fun same(a: P3, b: P3) = (a - b).length <= 1e-6 * size

    override val uPeriod: Double? = su.takeIf { (0..8).all { i -> val v = kv.from + sv * i / 8; same(at(ku.from, v), at(ku.to, v)) } && !(0..8).all { i -> same(at(ku.from + su * i / 8, kv.from), at(ku.from, kv.from)) && same(at(ku.from + su * i / 8, kv.to), at(ku.from, kv.to)) } }
    override val vPeriod: Double? = sv.takeIf { (0..8).all { i -> val u = ku.from + su * i / 8; same(at(u, kv.from), at(u, kv.to)) } }
    override val poles: List<Double> = listOf(kv.from, kv.to).filter { v -> (1..8).all { i -> same(at(ku.from + su * i / 8, v), at(ku.from, v)) } }
    /** A line along v that is one point; then u and v have to change places. */
    val hasSidePoles: Boolean = listOf(ku.from, ku.to).any { u -> (1..8).all { i -> same(at(u, kv.from + sv * i / 8), at(u, kv.from)) } }
    override val whole get() = doubleArrayOf(ku.from, ku.to, kv.from, kv.to)

    fun turned() = SplineSurface(kv, ku, Array(p[0].size) { j -> Array(p.size) { i -> p[i][j] } }, w?.let { q -> Array(p[0].size) { j -> DoubleArray(p.size) { i -> q[i][j] } } })

    private fun inU(u: Double) = uPeriod?.let { ku.from + (u - ku.from).let { d -> if (d == it) d else d.mod(it) } } ?: u.coerceIn(ku.from, ku.to)
    private fun inV(v: Double) = vPeriod?.let { kv.from + (v - kv.from).let { d -> if (d == it) d else d.mod(it) } } ?: v.coerceIn(kv.from, kv.to)

    override fun at(u: Double, v: Double): P3 = look(u, v, null)

    private fun look(u0: Double, v0: Double, along: Array<P3?>?): P3 {
        val u = inU(u0); val v = inV(v0)
        val i0 = ku.span(u); val j0 = kv.span(v); ku.basis(i0, u, nu, du); kv.basis(j0, v, nv, dv)
        var x = 0.0; var y = 0.0; var z = 0.0; var s = 0.0
        var xu = 0.0; var yu = 0.0; var zu = 0.0; var wu = 0.0; var xv = 0.0; var yv = 0.0; var zv = 0.0; var wv = 0.0
        for (i in 0..ku.degree) for (j in 0..kv.degree) {
            val a = i0 - ku.degree + i; val b = j0 - kv.degree + j; val q = p[a][b]; val g = w?.get(a)?.get(b) ?: 1.0
            var f = nu[i] * nv[j] * g; x += f * q.x; y += f * q.y; z += f * q.z; s += f
            if (along != null) {
                f = du[i] * nv[j] * g; xu += f * q.x; yu += f * q.y; zu += f * q.z; wu += f
                f = nu[i] * dv[j] * g; xv += f * q.x; yv += f * q.y; zv += f * q.z; wv += f
            }
        }
        val r = P3(x / s, y / s, z / s)
        if (along != null) { along[0] = (P3(xu, yu, zu) - r * wu) * (1 / s); along[1] = (P3(xv, yv, zv) - r * wv) * (1 / s) }
        return r
    }

    private val gu = ((ku.joints.size - 1) * 4).coerceIn(8, 48); private val gv = ((kv.joints.size - 1) * 4).coerceIn(8, 48)
    private val grid: Array<P3> by lazy { Array((gu + 1) * (gv + 1)) { at(ku.from + su * (it % (gu + 1)) / gu, kv.from + sv * (it / (gu + 1)) / gv) } }
    private val along = arrayOfNulls<P3>(2)

    override fun where(p: P3, out: DoubleArray, hint: DoubleArray?) {
        val near = 1e-6 * size
        var best = Double.POSITIVE_INFINITY
        fun tryFrom(u: Double, v: Double) { val q = refine(p, u, v); if (q[2] < best) { best = q[2]; out[0] = q[0]; out[1] = q[1] } }
        if (hint != null) { tryFrom(hint[0], hint[1]); if (best <= near) return }
        val l = DoubleArray(grid.size) { (grid[it] - p).length }
        val first = l.indices.minBy { l[it] }
        tryFrom(ku.from + su * (first % (gu + 1)) / gu, kv.from + sv * (first / (gu + 1)) / gv)
        if (best <= near * 10) return
        // The closest grid point can be on another fold of the surface: also try the other dips.
        val dips = l.indices.filter { i ->
            val a = i % (gu + 1); val b = i / (gu + 1)
            i != first && (a == 0 || l[i] <= l[i - 1]) && (a == gu || l[i] <= l[i + 1]) && (b == 0 || l[i] <= l[i - gu - 1]) && (b == gv || l[i] <= l[i + gu + 1])
        }.sortedBy { l[it] }.take(4)
        for (i in dips) { tryFrom(ku.from + su * (i % (gu + 1)) / gu, kv.from + sv * (i / (gu + 1)) / gv); if (best <= near * 10) return }
    }

    private fun refine(p: P3, u0: Double, v0: Double): DoubleArray {
        var u = inU(u0); var v = inV(v0); var r = look(u, v, along) - p; var l = r.length; var damp = 1e-9
        for (round in 0 until 40) {
            if (l <= 1e-10 * size) break
            val a = along[0]!!; val b = along[1]!!
            val aa = (a dot a); val bb = (b dot b); val ab = a dot b; val ra = r dot a; val rb = r dot b
            var moved = false
            for (attempt in 0 until 10) {
                val m = aa * (1 + damp) + 1e-30; val n = bb * (1 + damp) + 1e-30; val det = m * n - ab * ab
                val nuu = inU(u + (-ra * n + rb * ab) / det); val nvv = inV(v + (-rb * m + ra * ab) / det)
                val q = at(nuu, nvv) - p
                if (q.length < l) { moved = l - q.length > 1e-12 * size; u = nuu; v = nvv; damp = (damp / 10).coerceAtLeast(1e-12); break }
                damp = (damp * 20).coerceAtLeast(1e-6)
            }
            r = look(u, v, along) - p; l = r.length
            if (!moved) break
        }
        return doubleArrayOf(u, v, l)
    }
}

/** A surface at a fixed distance from another one. */
internal class OffsetSurface(val s: Surface3, val by: Double) : Surface3() {
    override fun at(u: Double, v: Double): P3 {
        val h = 1e-5
        val a = s.at(u + h, v) - s.at(u - h, v); val b = s.at(u, v + h) - s.at(u, v - h)
        return s.at(u, v) + ((a cross b).unit() ?: P3(0.0, 0.0, 0.0)) * by
    }
    override fun where(p: P3, out: DoubleArray, hint: DoubleArray?) = s.where(p, out, hint)
    override val uPeriod get() = s.uPeriod
    override val vPeriod get() = s.vPeriod
    override val whole get() = s.whole
}

/** How closely curved shapes are followed with straight pieces. */
internal class Fineness(size: Double, degrees: Double) {
    private val most = size / 2500
    private val least = size * 1e-6
    private val bend = tan(degrees * PI / 180 / 4) / 2

    /** True when the curve is too far ([off]) from the straight piece of length [chord]. */
    fun isCoarse(off: Double, chord: Double) = off > least && (off > most || off > bend * 1.02 * chord)

    /** The points of [c] between [a] and [b], without the last one. */
    fun along(c: Curve, a: Double, b: Double): List<P3> {
        if (c is LineCurve) return listOf(c.at(a))
        val stops = ArrayList<Double>(); stops += a
        when (c) {
            is PolylineCurve -> { if (b > a) for (i in ceil(a + 1e-9).toInt()..(ceil(b - 1e-9).toInt() - 1)) stops += i.toDouble() else for (i in (ceil(a - 1e-9).toInt() - 1) downTo ceil(b + 1e-9).toInt()) stops += i.toDouble() }
            is EllipseCurve -> { val n = ceil(abs(b - a) / (PI / 4) - 1e-9).toInt().coerceAtLeast(1); for (i in 1 until n) stops += a + (b - a) * i / n }
            else -> {
                val n = ((c.pieces * abs(b - a) / (if (c.from.isFinite() && c.to.isFinite()) c.to - c.from else abs(b - a))).let(::ceil).toInt()).coerceIn(2, 800)
                for (i in 1 until n) stops += a + (b - a) * i / n
            }
        }
        stops += b
        val out = ArrayList<P3>()
        fun cut(t0: Double, p0: P3, t1: Double, p1: P3, depth: Int) {
            val m = (t0 + t1) / 2; val pm = c.at(m)
            if (depth < 10 && isCoarse((pm - (p0 + p1) * 0.5).length, (p1 - p0).length)) { cut(t0, p0, m, pm, depth + 1); cut(m, pm, t1, p1, depth + 1) } else out += p0
        }
        for (i in 0 until stops.size - 1) cut(stops[i], c.at(stops[i]), stops[i + 1], c.at(stops[i + 1]), if (c is PolylineCurve) 99 else 0)
        return out
    }
}
