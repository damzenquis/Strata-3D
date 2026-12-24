package app.strata3d.gaps

import app.strata3d.diagnostics.LongIntMap
import app.strata3d.model.Mesh
import kotlin.math.floor

/**
 * A mesh whose triangles share their corners, wound so that the normals point outwards: what [GapFinder] needs to
 * tell the open edges and which side of them is outside. [points] holds x, y, z per corner in model units, [faces]
 * three corner numbers per triangle. A copy: the mesh on screen is never changed.
 *
 * Adapted from Strata-3D-c5.6.mobiscan by Jeu1337 (AGPL-3.0), see NOTICE.
 */
internal class WeldedMesh private constructor(val points: DoubleArray, val faces: IntArray) {
    val pointCount: Int get() = points.size / 3
    val faceCount: Int get() = faces.size / 3

    fun point(corner: Int) = Vec3(points[corner * 3], points[corner * 3 + 1], points[corner * 3 + 2])

    companion object {
        /** Corners closer than this part of the model's size are the same corner. */
        private const val WELD = 1e-6
        private const val MASK = (1L shl 21) - 1
        /** More than two triangles meet at the edge. */
        private const val MANY = -2

        /** The slot after [slot] in its triangle. */
        fun next(slot: Int) = if (slot % 3 == 2) slot - 2 else slot + 1

        fun edgeKey(a: Int, b: Int) = (minOf(a, b).toLong() shl 32) or maxOf(a, b).toLong()

        /** [checkpoint] is called often and may throw to stop. */
        fun of(mesh: Mesh, checkpoint: () -> Unit): WeldedMesh {
            val b = mesh.bounds
            val cell = maxOf(1e-30, 2.0 * b.radius) * WELD
            val v = mesh.vertices
            val corners = mesh.triangleCount * 3
            val ids = LongIntMap(corners / 4)
            var points = DoubleArray(maxOf(48, corners / 2))
            val faces = IntArray(corners)
            for (c in 0 until corners) {
                if (c and 0xFFFF == 0) checkpoint()
                val x = v.get(c * 3); val y = v.get(c * 3 + 1); val z = v.get(c * 3 + 2)
                val kx = floor((x - b.minX) / cell + 0.5).toLong() and MASK
                val ky = floor((y - b.minY) / cell + 0.5).toLong() and MASK
                val kz = floor((z - b.minZ) / cell + 0.5).toLong() and MASK
                val known = ids.size
                val id = ids.getOrAdd((kx shl 42) or (ky shl 21) or kz)
                if (id == known) {
                    if (id * 3 + 3 > points.size) points = points.copyOf(points.size * 2)
                    points[id * 3] = x.toDouble(); points[id * 3 + 1] = y.toDouble(); points[id * 3 + 2] = z.toDouble()
                }
                faces[c] = id
            }
            // Triangles that welding turned into a line or a point have no surface.
            var kept = 0
            for (f in 0 until mesh.triangleCount) {
                val i = faces[f * 3]; val j = faces[f * 3 + 1]; val k = faces[f * 3 + 2]
                if (i == j || j == k || k == i) continue
                faces[kept * 3] = i; faces[kept * 3 + 1] = j; faces[kept * 3 + 2] = k
                kept++
            }
            return WeldedMesh(points.copyOf(ids.size * 3), faces.copyOf(kept * 3)).apply {
                val apex = alignNeighbours(checkpoint)
                if (signedVolume(apex) < 0) for (f in 0 until faceCount) turn(f)
            }
        }
    }

    /**
     * Six times the enclosed volume, signed by the winding. An open mesh is closed towards [apex] for it, which is
     * the middle of its open edges; for a closed one any place gives the same result.
     */
    private fun signedVolume(apex: Vec3): Double {
        var sum = 0.0
        for (f in 0 until faceCount) {
            val a = faces[f * 3] * 3; val b = faces[f * 3 + 1] * 3; val c = faces[f * 3 + 2] * 3
            val ax = points[a] - apex.x; val ay = points[a + 1] - apex.y; val az = points[a + 2] - apex.z
            val bx = points[b] - apex.x; val by = points[b + 1] - apex.y; val bz = points[b + 2] - apex.z
            val cx = points[c] - apex.x; val cy = points[c + 1] - apex.y; val cz = points[c + 2] - apex.z
            sum += ax * (by * cz - bz * cy) + ay * (bz * cx - bx * cz) + az * (bx * cy - by * cx)
        }
        return sum
    }

    private fun turn(f: Int) {
        val t = faces[f * 3 + 1]
        faces[f * 3 + 1] = faces[f * 3 + 2]
        faces[f * 3 + 2] = t
    }

    /**
     * Turns single triangles that face the other way than their neighbours, as scans have them. In every connected
     * piece the larger part by area decides. Returns the middle of the open edges, or a corner when there are none.
     */
    private fun alignNeighbours(checkpoint: () -> Unit): Vec3 {
        val edges = LongIntMap(faces.size / 2)
        val first = IntArray(faces.size)
        val second = IntArray(faces.size) { -1 }
        val edgeOf = IntArray(faces.size)
        for (slot in faces.indices) {
            if (slot and 0xFFFF == 0) checkpoint()
            val known = edges.size
            val e = edges.getOrAdd(edgeKey(faces[slot], faces[next(slot)]))
            edgeOf[slot] = e
            if (e == known) first[e] = slot else second[e] = if (second[e] == -1) slot else MANY
        }
        val side = ByteArray(faceCount)    // 0 not visited, 1 as it is, -1 to be turned
        val queue = IntArray(faceCount)
        for (seed in 0 until faceCount) {
            if (seed and 0xFFF == 0) checkpoint()
            if (side[seed] != 0.toByte()) continue
            side[seed] = 1
            queue[0] = seed
            var end = 1
            var at = 0
            var balance = 0.0
            while (at < end) {
                if (at and 0xFFFF == 0xFFFF) checkpoint()
                val f = queue[at++]
                balance += side[f] * area(f)
                for (slot in f * 3 until f * 3 + 3) {
                    val e = edgeOf[slot]
                    if (second[e] < 0) continue
                    val other = if (first[e] == slot) second[e] else first[e]
                    val g = other / 3
                    if (side[g] != 0.toByte()) continue
                    // Neighbours run along their shared edge in opposite directions.
                    side[g] = if (faces[slot] != faces[other]) side[f] else (-side[f]).toByte()
                    queue[end++] = g
                }
            }
            val turned: Byte = if (balance >= 0) -1 else 1
            for (i in 0 until end) if (side[queue[i]] == turned) turn(queue[i])
        }
        var middle = Vec3.ZERO
        var open = 0
        for (e in 0 until edges.size) {
            if (second[e] != -1) continue
            open++
            middle += point(faces[first[e]]) + point(faces[next(first[e])])
        }
        return if (open > 0) middle * (1 / (2.0 * open)) else if (pointCount > 0) point(0) else middle
    }

    private fun area(f: Int): Double {
        val a = point(faces[f * 3])
        return ((point(faces[f * 3 + 1]) - a) cross (point(faces[f * 3 + 2]) - a)).length / 2
    }
}
