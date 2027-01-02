package app.strata3d.model

import java.io.ByteArrayInputStream
import kotlin.math.PI
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** STEP and DXF files. The sizes to expect come from OpenCASCADE, which also wrote the STEP files in `resources/cad`. */
class StepParserTest {
    private fun bytes(name: String) = javaClass.getResourceAsStream("/cad/$name")!!.use { it.readBytes() }
    private fun parse(b: ByteArray, name: String = "") = ModelParser.parse(ByteArrayInputStream(b), name, b.size.toLong())

    /** Every edge has to be used once in each direction. */
    private fun assertClosed(m: Mesh) {
        val open = HashMap<String, Int>(); val v = m.vertices
        fun key(i: Int) = "${v.get(i * 3)},${v.get(i * 3 + 1)},${v.get(i * 3 + 2)}"
        for (t in 0 until m.triangleCount) for (k in 0 until 3) { val a = key(t * 3 + k); val b = key(t * 3 + (k + 1) % 3); if (a < b) open.merge("$a|$b", 1, Int::plus) else open.merge("$b|$a", -1, Int::plus) }
        assertEquals("open edges", 0, open.values.count { it != 0 })
    }

    private fun check(m: Mesh, volume: Double, area: Double, x: Double, y: Double, z: Double) {
        assertClosed(m)
        assertEquals(volume, m.stats.volume, 0.0025 * volume); assertEquals(area, m.stats.surfaceArea, 0.0025 * area)
        assertEquals(x, m.bounds.sizeX.toDouble(), 0.05); assertEquals(y, m.bounds.sizeY.toDouble(), 0.05); assertEquals(z, m.bounds.sizeZ.toDouble(), 0.05)
        assertEquals(LengthUnit.MILLIMETER, m.unit)
    }

    @Test fun `curved faces`() = check(parse(bytes("mug.step"), "mug.step"), 108416.61, 54443.60, 110.00, 80.00, 90.00)
    @Test fun `splines`() = check(parse(bytes("nurbs-vase.step"), "vase.stp"), 98918.92, 12633.35, 61.42, 61.41, 70.00)
    @Test fun `inches, and known without its name`() = check(parse(bytes("plate-inch.step")), 29430.44, 10367.50, 80.00, 50.00, 8.00)
    @Test fun `an assembly in an assembly`() = check(parse(bytes("assembly.step"), "a.STEP"), 66192.61, 25635.65, 181.19, 99.78, 72.44)

    // ---- As other programs write it ----

    /** A body whose faces are given as (surface, same way, borders); a border is a list of whole circles. */
    private fun round(units: String, surfaces: String, faces: List<Triple<Int, Boolean, List<Pair<Int, Boolean>>>>, circles: List<Triple<Double, Double, Int>>): ByteArray {
        val s = StringBuilder("ISO-10303-21;\nHEADER;\nFILE_NAME('a;b /* #1=','');\nENDSEC;\nDATA;\n/* #5=PLANE(); */\n")
        s.append("#1=CARTESIAN_POINT('',(0.,0.,0.)); #2=DIRECTION('',(0.,0.,1.));\n#3=DIRECTION('',(1.,0.,0.));#4=AXIS2_PLACEMENT_3D('',#1,#2,#3);\n$surfaces\n$units\n")
        for ((i, c) in circles.withIndex()) {
            val n = 100 + i * 10; val (r, z, axis) = c
            s.append("#$n=CARTESIAN_POINT('',(0.,0.,$z));#${n + 1}=AXIS2_PLACEMENT_3D('',#$n,#$axis,#3);#${n + 2}=CIRCLE('',#${n + 1},$r);#${n + 3}=CARTESIAN_POINT('',($r,0.,$z));#${n + 4}=VERTEX_POINT('',#${n + 3});#${n + 5}=EDGE_CURVE('',#${n + 4},#${n + 4},#${n + 2},.T.);\n")
        }
        var n = 1000; val ids = ArrayList<String>()
        for ((surface, same, borders) in faces) {
            val b = borders.map { (c, forward) -> s.append("#$n=ORIENTED_EDGE('',*,*,#${105 + c * 10},${if (forward) ".T." else ".F."});#${n + 1}=EDGE_LOOP('',(#$n));#${n + 2}=FACE_BOUND('',#${n + 1},.T.);\n"); n += 3; "#${n - 1}" }
            s.append("#$n=ADVANCED_FACE('',(${b.joinToString(",")}),#$surface,${if (same) ".T." else ".F."});\n"); ids += "#$n"; n++
        }
        s.append("#$n=CLOSED_SHELL('',(${ids.joinToString(",")}));#${n + 1}=MANIFOLD_SOLID_BREP('',#$n);#${n + 2}=ADVANCED_BREP_SHAPE_REPRESENTATION('',(#4,#${n + 1}),#50);\n#${n + 3}=SHAPE_DEFINITION_REPRESENTATION(#60,#${n + 2});#60=PRODUCT_DEFINITION_SHAPE('','',#61);#61=PRODUCT_DEFINITION('','',\$,\$);\nENDSEC;\nEND-ISO-10303-21;\n")
        return s.toString().toByteArray()
    }

    private val mm = "#50=(GEOMETRIC_REPRESENTATION_CONTEXT(3)GLOBAL_UNIT_ASSIGNED_CONTEXT((#51))REPRESENTATION_CONTEXT('',''));#51=(LENGTH_UNIT()NAMED_UNIT(*)SI_UNIT(.MILLI.,.METRE.));"
    private val cmAndDegrees = "#50=(GEOMETRIC_REPRESENTATION_CONTEXT(3)GLOBAL_UNIT_ASSIGNED_CONTEXT((#51,#52))REPRESENTATION_CONTEXT('',''));#51=(LENGTH_UNIT()NAMED_UNIT(*)SI_UNIT(.CENTI.,.METRE.));" +
        "#52=(CONVERSION_BASED_UNIT('DEGREE',#53)NAMED_UNIT(#54)PLANE_ANGLE_UNIT());#53=PLANE_ANGLE_MEASURE_WITH_UNIT(PLANE_ANGLE_MEASURE(0.0174532925199433),#55);#54=DIMENSIONAL_EXPONENTS(0.,0.,0.,0.,0.,0.,0.);#55=(NAMED_UNIT(*)PLANE_ANGLE_UNIT()SI_UNIT(\$,.RADIAN.));"

    private fun plane(id: Int, z: Double) = "#$id=PLANE('',#${id + 1});#${id + 1}=AXIS2_PLACEMENT_3D('',#${id + 2},#2,#3);#${id + 2}=CARTESIAN_POINT('',(0.,0.,$z));"

    @Test fun `a tube without seams`() {
        val b = round(mm, "#10=CYLINDRICAL_SURFACE('',#4,10.);#11=CYLINDRICAL_SURFACE('',#4,8.);" + plane(12, 0.0) + plane(16, 50.0), listOf(
            Triple(10, true, listOf(0 to true, 1 to false)), Triple(11, false, listOf(2 to false, 3 to true)),
            Triple(12, false, listOf(0 to false, 2 to true)), Triple(16, true, listOf(1 to true, 3 to false)),
        ), listOf(Triple(10.0, 0.0, 2), Triple(10.0, 50.0, 2), Triple(8.0, 0.0, 2), Triple(8.0, 50.0, 2)))
        check(parse(b, "tube.step"), PI * 36 * 50, 2 * PI * 18 * 50 + 2 * PI * 36, 20.0, 20.0, 50.0)
    }

    @Test fun `a cone with a tip, in centimetres and degrees`() {
        val b = round(cmAndDegrees, "#10=CONICAL_SURFACE('',#4,2.,135.);" + plane(12, 0.0), listOf(Triple(10, true, listOf(0 to true)), Triple(12, false, listOf(0 to false))), listOf(Triple(2.0, 0.0, 2)))
        check(parse(b), PI * 400 * 20 / 3, PI * 400 + PI * 20 * 20 * Math.sqrt(2.0), 40.0, 40.0, 20.0)
    }

    @Test fun `a cap of a ball, and a whole ball`() {
        val cap = round(mm, "#10=SPHERICAL_SURFACE('',#4,10.);" + plane(12, 6.0), listOf(Triple(10, true, listOf(0 to true)), Triple(12, false, listOf(0 to false))), listOf(Triple(8.0, 6.0, 2)))
        check(parse(cap), PI * 16 * (30 - 4) / 3, 2 * PI * 10 * 4 + PI * 64, 16.0, 16.0, 4.0)
        val rest = round(mm, "#10=SPHERICAL_SURFACE('',#4,10.);" + plane(12, 6.0), listOf(Triple(10, true, listOf(0 to false)), Triple(12, true, listOf(0 to true))), listOf(Triple(8.0, 6.0, 2)))
        check(parse(rest), 4 * PI * 1000 / 3 - PI * 16 * 26 / 3, 2 * PI * 10 * 16 + PI * 64, 20.0, 20.0, 16.0)
        val ball = round(mm, "#10=SPHERICAL_SURFACE('',#4,10.);", listOf(Triple(10, true, emptyList())), emptyList())
        check(parse(ball), 4 * PI * 1000 / 3, 400 * PI, 20.0, 20.0, 20.0)
    }

    // ---- Files that aren't right ----

    @Test fun `a file without a solid says so`() {
        val e = assertThrows(ModelParseException::class.java) { parse("ISO-10303-21;\nDATA;\n#1=CARTESIAN_POINT('',(0.,0.,0.));\nENDSEC;".toByteArray(), "a.step") }
        assertTrue(e.message, e.message!!.contains("no solid"))
        assertThrows(ModelParseException::class.java) { parse(ByteArray(0), "a.step") }
        assertThrows(ModelParseException::class.java) { parse("hello".toByteArray(), "a.step") }
    }

    @Test(timeout = 60_000) fun `damaged files never crash the app`() {
        val random = Random(4)
        for (name in listOf("mug.step", "nurbs-vase.step", "assembly.step", "mix.dxf")) {
            val good = bytes(name); var shown = 0
            for (round in 0 until 60) {
                val b = if (round % 3 == 0) good.copyOf(random.nextInt(good.size)) else good.copyOf().also { c -> repeat(1 + random.nextInt(12)) { c[random.nextInt(c.size)] = "0123456789.,()#'-E; *$"[random.nextInt(22)].code.toByte() } }
                try { parse(b, name); shown++ } catch (_: ModelParseException) { }
            }
            assertTrue("$name $shown", shown > 0)
        }
    }

    // ---- DXF ----

    @Test fun `meshes, faces and turned blocks of a drawing`() {
        for (name in listOf("mix.dxf", "")) {
            val m = parse(bytes("mix.dxf"), name)
            assertEquals(LengthUnit.INCH, m.unit); assertEquals(72.307, m.stats.volume, 0.01)
        }
    }

    @Test fun `a flat drawing says so`() {
        val e = assertThrows(ModelParseException::class.java) { parse(bytes("flat.dxf"), "flat.dxf") }
        assertTrue(e.message, e.message!!.contains("flat drawing"))
        assertThrows(ModelParseException::class.java) { parse("AutoCAD Binary DXF\r\n".toByteArray() + ByteArray(40), "b.dxf") }
        assertThrows(ModelParseException::class.java) { parse("hello\nworld".toByteArray(), "c.dxf") }
    }
}
