package app.strata3d.gaps

import app.strata3d.diagnostics.LongIntMap
import app.strata3d.gaps.WeldedMesh.Companion.next
import app.strata3d.model.Mesh
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A place where the surface of a scan is missing, in model units.
 *
 * @property centre the middle of its rim.
 * @property outward unit vector away from the object: a photo that fills the gap is taken from there.
 * @property width the largest distance across the rim.
 * @property rims the corners around it, x, y, z each; the last one joins the first. The first rim is the outer one,
 *   any others go round what stands in the gap, such as the end of a hole in a missing underside.
 */
class Gap internal constructor(
    val centre: Vec3,
    val outward: Vec3,
    val width: Double,
    val rims: List<FloatArray>,
    /** How far the surface at the rim runs along [outward]: 0 around a gap in a flat side, 1 at the end of a hole. */
    internal val rise: Double,
) {
    /** It faces the ground: no photo reaches it while the object stands the way it was scanned. */
    val underneath: Boolean get() = outward.z < UNDERNEATH

    internal fun with(more: Gap) = Gap(centre, outward, width, rims + more.rims, rise)

    /** The rims as line segments (two points each), for drawing. */
    fun lines(): FloatArray {
        val out = FloatArray(rims.sumOf { it.size } * 2)
        var at = 0
        for (rim in rims) for (i in rim.indices step 3) {
            rim.copyInto(out, at, i, i + 3)
            val next = (i + 3) % rim.size
            rim.copyInto(out, at + 3, next, next + 3)
            at += 6
        }
        return out
    }

    /** Whether [end], the end of a hole, opens into this gap: in the same plane, inside the rim, and facing back. */
    internal fun surrounds(end: Gap): Boolean {
        if ((outward dot end.outward) > -0.5) return false
        val offset = end.centre - centre
        if (abs(offset dot outward) > end.width / 4) return false
        val (u, v) = outward.perpendiculars()
        val x = offset dot u; val y = offset dot v
        val rim = rims.first()
        fun corner(i: Int) = Vec3(rim[i].toDouble(), rim[i + 1].toDouble(), rim[i + 2].toDouble()) - centre
        var inside = false
        var before = corner(rim.size - 3)
        for (i in rim.indices step 3) {
            val here = corner(i)
            val ax = before dot u; val ay = before dot v; val bx = here dot u; val by = here dot v
            if ((ay > y) != (by > y) && x < ax + (y - ay) / (by - ay) * (bx - ax)) inside = !inside
            before = here
        }
        return inside
    }

    private companion object {
        /** 45° below the horizon. */
        const val UNDERNEATH = -0.707
    }
}

/** [gaps] are worth a photo, largest first and those [Gap.underneath] last; [small] counts the ones too small for that. */
class GapReport(val gaps: List<Gap>, val small: Int)

/**
 * Finds what the photos of a scan didn't show. The reconstruction leaves out every surface that no photo saw, so each
 * closed line of open edges is the rim of such a place. Pure, and it never changes the mesh.
 *
 * Adapted from Strata-3D-c5.6.mobiscan by Jeu1337 (AGPL-3.0), see NOTICE.
 */
object GapFinder {
    /** Smaller gaps than this part of the model's diagonal are only counted. */
    const val MIN_WIDTH = 0.02

    /** A rim whose surface runs further than this along its direction is the end of a hole, not a gap in a side. */
    private const val HOLE_RISE = 0.5

    /** Corners used to measure a rim's width: a rim of thousands would take their square. */
    private const val WIDTH_SAMPLES = 200

    /** [checkpoint] is called often, in every part of the search, and may throw to stop it. */
    fun find(mesh: Mesh, checkpoint: () -> Unit = {}): GapReport {
        val welded = WeldedMesh.of(mesh, checkpoint)
        val b = mesh.bounds
        val diagonal = Vec3((b.maxX - b.minX).toDouble(), (b.maxY - b.minY).toDouble(), (b.maxZ - b.minZ).toDouble()).length
        var small = 0
        val large = ArrayList<Gap>()
        val holeEnds = ArrayList<Gap>()
        for ((i, rim) in rims(welded, checkpoint).withIndex()) {
            if (i and 0xFF == 0) checkpoint()
            val gap = gap(welded, rim) ?: continue
            when {
                gap.rise >= HOLE_RISE -> holeEnds += gap
                gap.width >= MIN_WIDTH * diagonal -> large += gap
                else -> small++
            }
        }
        // The end of a hole may only be an edge inside a larger gap. Just these few are compared with the others, so
        // that a model of many loose pieces doesn't take the square of their number.
        large.sortByDescending { it.width }
        for (end in holeEnds.sortedByDescending { it.width }) {
            checkpoint()
            val around = large.indexOfFirst { it.width >= end.width && it.surrounds(end) }
            when {
                around >= 0 -> large[around] = large[around].with(end)
                end.width >= MIN_WIDTH * diagonal -> large += end
                else -> small++
            }
        }
        return GapReport(large.sortedWith(compareBy<Gap> { it.underneath }.thenByDescending { it.width }), small)
    }

    /**
     * Every closed line of edges that belong to one triangle only. An edge is given by the slot of its triangle it
     * starts at there; the line runs the other way.
     */
    private fun rims(m: WeldedMesh, checkpoint: () -> Unit): List<IntArray> {
        val faces = m.faces
        val edges = LongIntMap(faces.size / 2)
        val uses = IntArray(faces.size)
        val slotOf = IntArray(faces.size)
        for (slot in faces.indices) {
            if (slot and 0xFFFF == 0) checkpoint()
            val e = edges.getOrAdd(WeldedMesh.edgeKey(faces[slot], faces[next(slot)]))
            uses[e]++
            slotOf[e] = slot
        }
        // A triangle runs along the rim with the gap on its right; turned round, the gap is on the left, and a loop
        // seen from outside goes counter-clockwise.
        var count = 0
        for (e in 0 until edges.size) if (uses[e] == 1) slotOf[count++] = slotOf[e]
        val open = slotOf.copyOf(count)
        // The open edges that leave each corner, as linked lists: taking the next one never searches.
        val head = IntArray(m.pointCount) { -1 }
        val following = IntArray(count)
        for (i in count - 1 downTo 0) {
            val corner = faces[next(open[i])]
            following[i] = head[corner]
            head[corner] = i
        }
        val used = BooleanArray(count)
        fun leaving(corner: Int): Int {
            while (head[corner] >= 0 && used[head[corner]]) head[corner] = following[head[corner]]
            return head[corner]
        }

        val rims = ArrayList<IntArray>()
        val path = IntArray(count)              // slots; the line reached the start of each
        val place = IntArray(m.pointCount) { -1 } // corner -> where on the path the line leaves it
        for (first in 0 until count) {
            if (first and 0xFFF == 0) checkpoint()
            if (used[first]) continue
            var size = 0
            var edge = first
            while (edge >= 0) {
                used[edge] = true
                place[faces[next(open[edge])]] = size
                path[size++] = open[edge]
                val to = faces[open[edge]]
                val back = place[to]
                if (back >= 0) {
                    // At a corner of the path again: what lies between is a rim of its own. Two gaps can touch there.
                    if (size - back >= 3) rims += path.copyOfRange(back, size)
                    for (i in back until size) place[faces[next(path[i])]] = -1
                    size = back
                }
                edge = leaving(to)
            }
            for (i in 0 until size) place[faces[next(path[i])]] = -1
        }
        return rims
    }

    private fun gap(m: WeldedMesh, rim: IntArray): Gap? {
        val points = Array(rim.size) { m.point(m.faces[next(rim[it])]) }
        fun point(i: Int) = points[i % points.size]
        var centre = Vec3.ZERO
        var around = 0.0
        for (i in rim.indices) {
            val length = (point(i + 1) - point(i)).length
            centre += (point(i) + point(i + 1)) * (length / 2)
            around += length
        }
        if (!(around > 0)) return null
        centre *= 1 / around
        // Twice the area the rim encloses, pointing away from the object.
        var area = Vec3.ZERO
        for (i in rim.indices) area += (point(i) - centre) cross (point(i + 1) - centre)
        val outward = area.normalizedOrNull() ?: return null
        var rise = 0.0
        for (i in rim.indices) {
            val edge = point(i + 1) - point(i)
            val along = edge.normalizedOrNull() ?: continue
            val side = m.point(m.faces[next(next(rim[i]))]) - point(i)
            val away = (side - along * (side dot along)).normalizedOrNull() ?: continue
            rise += edge.length * (away dot outward)
        }
        val step = maxOf(1, rim.size / WIDTH_SAMPLES)
        var width2 = 0.0
        for (i in points.indices step step) for (j in i + step until points.size step step) {
            val d = points[i] - points[j]
            width2 = maxOf(width2, d dot d)
        }
        val line = FloatArray(points.size * 3)
        points.forEachIndexed { i, p -> p.toFloatArray().copyInto(line, i * 3) }
        return Gap(centre, outward, sqrt(width2), listOf(line), rise / around)
    }
}
