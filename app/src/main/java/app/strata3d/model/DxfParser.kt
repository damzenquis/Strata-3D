package app.strata3d.model

import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class DxfParseException(message: String, cause: Throwable? = null) : ModelParseException(message, cause)

/**
 * Parser for the surfaces in DXF drawings (`.dxf`, text): `3DFACE`, polyface and polygon meshes (`POLYLINE`), `MESH`, and
 * blocks that are inserted (`INSERT`). Flat drawings have nothing to show in 3D and are refused with a message, and so are
 * ACIS solids (`3DSOLID`), whose contents are AutoCAD's own.
 */
object DxfParser {
    private const val BINARY = "AutoCAD Binary DXF"
    private const val MOST_TRIANGLES = 6_000_000

    fun parse(input: InputStream): Mesh {
        val stream = input as? BufferedInputStream ?: BufferedInputStream(input, 1 shl 16)
        stream.mark(64); val head = ByteArray(BINARY.length); var n = 0
        while (n < head.size) { val c = stream.read(head, n, head.size - n); if (c < 0) break; n += c }
        stream.reset()
        if (String(head, Charsets.ISO_8859_1) == BINARY) throw DxfParseException("This is a binary DXF file. Save it as a text (ASCII) DXF to open it here.")
        return Reader(BufferedReader(InputStreamReader(stream, Charsets.ISO_8859_1), 1 shl 16)).read()
    }

    /** One entity: its name and its codes in order. */
    private class Entity(val type: String) {
        val codes = ArrayList<Int>(); val values = ArrayList<String>()
        fun text(code: Int): String? = codes.indexOf(code).let { if (it < 0) null else values[it] }
        fun num(code: Int, or: Double = 0.0): Double = text(code)?.toDoubleOrNull() ?: or
        fun int(code: Int, or: Int = 0): Int = text(code)?.trim()?.toDoubleOrNull()?.toInt() ?: or
        fun point(k: Int) = P3(num(10 + k), num(20 + k), num(30 + k))
    }

    /** Turns, scales and moves. */
    private class Place(val x: P3, val y: P3, val z: P3, val o: P3) {
        fun at(p: P3) = x * p.x + y * p.y + z * p.z + o
        private fun turn(p: P3) = at(p) - o
        fun after(f: Place) = Place(turn(f.x), turn(f.y), turn(f.z), at(f.o))
    }

    private class Reader(private val lines: BufferedReader) {
        private var unit: LengthUnit? = null
        private val blocks = HashMap<String, Pair<P3, List<Entity>>>()
        private val drawn = ArrayList<Entity>()
        private var solids = 0; private var flat = 0
        private val builder = MeshBuilder(1024)
        private val t = FloatArray(9)

        private var code = 0; private var value = ""
        private fun next(): Boolean {
            while (true) {
                val c = lines.readLine() ?: return false
                if (c.isBlank()) continue
                code = c.trim().toIntOrNull() ?: throw DxfParseException("The DXF file is damaged, or it isn't a DXF file.")
                value = lines.readLine()?.trim() ?: return false
                if (code == 999) { if (Regex("^Strata:(3D|CAD), millimetres").containsMatchIn(value)) unit = LengthUnit.MILLIMETER; continue }
                return true
            }
        }

        fun read(): Mesh {
            var section = ""; var block: Pair<String, P3>? = null; var inBlock = ArrayList<Entity>(); var variable = ""; var any = false
            if (!next()) throw DxfParseException("The DXF file is empty.")
            while (true) {
                if (code != 0) { // header variables
                    if (section == "HEADER") { if (code == 9) variable = value else if (variable == "\$INSUNITS" && code == 70) UNITS[value.toIntOrNull()]?.let { unit = it } }
                    if (code == 2 && section == "?") section = value.uppercase()
                    if (!next()) break
                    continue
                }
                any = true
                val name = value.uppercase()
                when (name) {
                    "SECTION" -> { section = "?"; if (!next()) break; continue }
                    "ENDSEC" -> { section = ""; if (!next()) break; continue }
                    "EOF" -> break
                }
                if (section != "ENTITIES" && section != "BLOCKS") { if (!next()) break; continue }
                val e = Entity(name); var more = false
                while (next()) { if (code == 0) { more = true; break }; if (name in WANTED) { e.codes += code; e.values += value } }
                when (name) {
                    "BLOCK" -> { block = (e.text(2) ?: "").uppercase() to e.point(0); inBlock = ArrayList() }
                    "ENDBLK" -> { block?.let { blocks[it.first] = it.second to inBlock }; block = null }
                    else -> if (name in WANTED) { if (section == "ENTITIES") drawn += e else if (block != null) inBlock += e } else if (name in SOLIDS) solids++ else flat++
                }
                if (!more) break
            }
            if (!any) throw DxfParseException("The DXF file is damaged, or it isn't a DXF file.")
            show(drawn, null, 0)
            if (builder.triangleCount == 0) throw DxfParseException(
                if (solids > 0) "The solids in this DXF file are stored in AutoCAD's own form, which can't be read. Export it as STEP or STL instead."
                else "This DXF file is a flat drawing. Strata:3D opens DXF files with 3D faces or meshes."
            )
            return builder.build(unit)
        }

        private fun triangle(a: P3, b: P3, c: P3, at: Place?) {
            var i = 0
            for (p in arrayOf(a, b, c)) { val q = at?.at(p) ?: p; t[i++] = q.x.toFloat(); t[i++] = q.y.toFloat(); t[i++] = q.z.toFloat() }
            if (builder.triangleCount >= MOST_TRIANGLES) throw DxfParseException("This DXF file has too many parts to open on a phone.")
            builder.addTriangle(t)
        }

        /** A flat outline of any shape. */
        private fun outline(p: List<P3>, at: Place?) {
            if (p.size < 3) return
            if (p.size == 3) { if (!same(p[0], p[1]) && !same(p[1], p[2]) && !same(p[2], p[0])) triangle(p[0], p[1], p[2], at); return }
            var n = P3(0.0, 0.0, 0.0); for (i in 1 until p.size - 1) n += (p[i] - p[0]) cross (p[i + 1] - p[0])
            val up = n.unit() ?: return
            if (p.size == 4) {
                // The shorter way across, unless the corner there points inwards.
                val a = ((p[1] - p[0]) cross (p[2] - p[0]) dot up) > 0 && ((p[2] - p[0]) cross (p[3] - p[0]) dot up) > 0
                val b = ((p[2] - p[1]) cross (p[3] - p[1]) dot up) > 0 && ((p[3] - p[1]) cross (p[0] - p[1]) dot up) > 0
                if (a) { triangle(p[0], p[1], p[2], at); triangle(p[0], p[2], p[3], at); return }
                if (b) { triangle(p[1], p[2], p[3], at); triangle(p[1], p[3], p[0], at); return }
            }
            FaceMesher(PlaneSurface(Frame.of(p[0], up, null)), Fineness(1.0, 10.0)).mesh(listOf(p)) { a, b, c -> triangle(a, b, c, at) }
        }

        private fun same(a: P3, b: P3) = a.x == b.x && a.y == b.y && a.z == b.z

        private fun show(list: List<Entity>, at: Place?, depth: Int) {
            if (depth > 24) throw DxfParseException("The blocks in this DXF file are nested too deeply.")
            var i = 0
            while (i < list.size) {
                val e = list[i++]
                when (e.type) {
                    "3DFACE" -> { val p = (0..3).map(e::point); if (e.text(13) == null || same(p[2], p[3])) outline(p.take(3), at) else if (same(p[0], p[3])) outline(p.take(3), at) else outline(p, at) }
                    "POLYLINE" -> { val from = i; while (i < list.size && list[i].type == "VERTEX") i++; polyline(e, list.subList(from, i), at); if (i < list.size && list[i].type == "SEQEND") i++ }
                    "MESH" -> mesh(e, at)
                    "INSERT" -> insert(e, at, depth)
                }
            }
        }

        private fun polyline(e: Entity, v: List<Entity>, at: Place?) {
            val flags = e.int(70)
            if (flags and 64 != 0) {
                val p = v.filter { it.int(70) and 64 != 0 }.map { it.point(0) }
                for (f in v) if (f.int(70) and 128 != 0 && f.int(70) and 64 == 0) {
                    val c = (71..74).map { kotlin.math.abs(f.int(it)) }.filter { it != 0 }
                    if (c.all { it <= p.size }) outline(c.map { p[it - 1] }, at)
                }
            } else if (flags and 16 != 0) {
                // A grid. A smoothed one also lists its control points, which are left out.
                val smooth = flags and 4 != 0; val p = v.filter { it.int(70) and 16 == 0 }.map { it.point(0) }
                val m = e.int(if (smooth) 73 else 71); val n = e.int(if (smooth) 74 else 72)
                if (m < 2 || n < 2 || m.toLong() * n > p.size) return
                for (a in 0 until if (flags and 1 != 0) m else m - 1) for (b in 0 until if (flags and 32 != 0) n else n - 1) {
                    val c = (a + 1) % m; val d = (b + 1) % n
                    triangle(p[a * n + b], p[c * n + b], p[c * n + d], at); triangle(p[a * n + b], p[c * n + d], p[a * n + d], at)
                }
            } else flat++
        }

        private fun mesh(e: Entity, at: Place?) {
            // 92: points, then 10/20/30 each; 93: size of the face list, then 90 each: a count, then that many points.
            val p = ArrayList<P3>(); val list = ArrayList<Int>(); var i = e.codes.indexOf(92); if (i < 0) return
            var x = 0.0; var y = 0.0
            while (++i < e.codes.size && e.codes[i] != 93) { val n = e.values[i].toDoubleOrNull() ?: 0.0; when (e.codes[i]) { 10 -> x = n; 20 -> y = n; 30 -> p += P3(x, y, n) } }
            while (++i < e.codes.size && e.codes[i] == 90) list += e.values[i].toIntOrNull() ?: return
            var k = 0
            while (k < list.size) { val n = list[k]; if (n < 0 || k + n >= list.size) return; val c = list.subList(k + 1, k + 1 + n); if (c.all { it in p.indices }) outline(c.map { p[it] }, at); k += n + 1 }
        }

        private fun insert(e: Entity, at: Place?, depth: Int) {
            val (base, inside) = blocks[(e.text(2) ?: "").uppercase()] ?: return
            // Its own axes, from the direction it is drawn in.
            val z = P3(e.num(210), e.num(220), e.num(230, 1.0)).unit() ?: Frame.WORLD.z
            val x = ((if (kotlin.math.abs(z.x) < 1.0 / 64 && kotlin.math.abs(z.y) < 1.0 / 64) P3(0.0, 1.0, 0.0) else Frame.WORLD.z) cross z).unit() ?: Frame.WORLD.x
            val y = z cross x
            val a = e.num(50) * PI / 180; val sx = e.num(41, 1.0); val sy = e.num(42, 1.0); val sz = e.num(43, 1.0)
            val right = x * cos(a) + y * sin(a); val up = y * cos(a) - x * sin(a); val o = e.point(0); val origin = x * o.x + y * o.y + z * o.z
            for (row in 0 until e.int(71, 1).coerceIn(1, 1000)) for (column in 0 until e.int(70, 1).coerceIn(1, 1000)) {
                val move = Place(right * sx, up * sy, z * sz, origin + right * (column * e.num(44)) + up * (row * e.num(45)))
                val own = Place(move.x, move.y, move.z, move.at(base * -1.0))
                show(inside, at?.after(own) ?: own, depth + 1)
            }
        }
    }

    private val WANTED = setOf("3DFACE", "POLYLINE", "VERTEX", "SEQEND", "MESH", "INSERT", "BLOCK")
    private val SOLIDS = setOf("3DSOLID", "REGION", "BODY", "SURFACE", "EXTRUDEDSURFACE", "LOFTEDSURFACE", "REVOLVEDSURFACE", "SWEPTSURFACE", "PLANESURFACE")
    private val UNITS = mapOf(1 to LengthUnit.INCH, 2 to LengthUnit.FOOT, 4 to LengthUnit.MILLIMETER, 5 to LengthUnit.CENTIMETER, 6 to LengthUnit.METER, 13 to LengthUnit.MICRON)
}
