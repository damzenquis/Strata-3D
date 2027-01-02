package app.strata3d.model

import java.io.InputStream
import kotlin.math.PI
import kotlin.math.tan

/**
 * Parser for STEP files (`.step`, `.stp`; ISO 10303-21: AP203, AP214, AP242).
 *
 * STEP describes exact shapes, not triangles: faces on planes, cylinders, cones, spheres, tori, B-splines and swept
 * surfaces, each with a border of curves. They are turned into triangles here, closely enough for viewing and measuring.
 * Assemblies are put together, and everything comes out in millimetres. Ready-made triangles (AP242) are read as well.
 */
object StepParser {
    fun parse(input: InputStream, knownLength: Long = -1L): Mesh {
        val file = StepFile.read(input, knownLength)
        if (file.isEmpty) throw StepParseException("The STEP file has no contents.")
        return try { Reader(file).read() } catch (e: StackOverflowError) { throw StepParseException("The STEP file refers to itself.", e) }
    }

    /** The units of a part of the file. */
    private class Units(val mm: Double, val angle: Double)

    /** Triangles in millimetres, nine numbers each. */
    private class Soup {
        var v = FloatArray(9 * 256); var n = 0
        fun add(a: P3, b: P3, c: P3) { if (n + 9 > v.size) v = v.copyOf(v.size * 2); for (p in arrayOf(a, b, c)) { v[n++] = p.x.toFloat(); v[n++] = p.y.toFloat(); v[n++] = p.z.toFloat() } }
    }

    private class Reader(private val file: StepFile) {
        private var faces = 0; private var failed = 0
        private val builder = MeshBuilder(1024)

        // ---- Reading values ----

        private fun parts(id: Int) = file.parts(id)
        private fun rec(id: Int): StepRecord = parts(id)[0]
        private fun Any?.ref(): Int = (this as? StepRef)?.id ?: throw StepParseException("The STEP file is damaged: a reference is missing.")
        private fun Any?.num(): Double = when (this) { is Double -> this; is StepRecord -> args.getOrNull(0).num(); else -> throw StepParseException("The STEP file is damaged: a number is missing.") }
        private fun Any?.items(): List<Any?> = this as? List<*> ?: emptyList<Any?>()
        private fun Any?.yes(): Boolean = (this as? StepEnum)?.name != "F"
        private fun List<StepRecord>.part(type: String) = firstOrNull { it.type == type }

        private fun triple(id: Int): P3 { val l = rec(id).args.getOrNull(1).items(); return P3(l.getOrNull(0).num(), l.getOrNull(1).num(), if (l.size > 2) l[2].num() else 0.0) }
        private fun vector(id: Int): P3 { val r = rec(id); return if (r.type == "VECTOR") (triple(r.args[1].ref()).unit() ?: P3(0.0, 0.0, 0.0)) * r.args[2].num() else triple(id) }
        private fun frame(id: Int): Frame {
            val a = rec(id).args
            return Frame.of(triple(a.getOrNull(1).ref()), (a.getOrNull(2) as? StepRef)?.let { triple(it.id) }, (a.getOrNull(3) as? StepRef)?.let { triple(it.id) })
        }

        // ---- The file as a whole ----

        fun read(): Mesh {
            shapes()
            if (builder.triangleCount == 0) {
                // Without a structure to follow, every shell in the file.
                val soup = Soup(); val units = Units(1.0, 1.0)
                for (type in listOf("CLOSED_SHELL", "OPEN_SHELL")) for (id in file.ids(type)) body(StepRef(id), units, soup, false)
                put(soup, null)
            }
            if (builder.triangleCount == 0) {
                throw StepParseException(if (faces > 0) "The shapes in this STEP file couldn't be shown." else "This STEP file has no solid or surface in it, only lines or data.")
            }
            if (failed * 10 > faces) throw StepParseException("$failed of the $faces faces in this STEP file use shapes that can't be shown yet.")
            return builder.build(LengthUnit.MILLIMETER)
        }

        private fun put(soup: Soup, at: Frame?) {
            val t = FloatArray(9); var i = 0
            while (i < soup.n) {
                if (at == null) System.arraycopy(soup.v, i, t, 0, 9)
                else for (k in 0 until 3) { val p = at.at(soup.v[i + k * 3].toDouble(), soup.v[i + k * 3 + 1].toDouble(), soup.v[i + k * 3 + 2].toDouble()); t[k * 3] = p.x.toFloat(); t[k * 3 + 1] = p.y.toFloat(); t[k * 3 + 2] = p.z.toFloat() }
                if (builder.triangleCount >= MOST_TRIANGLES) throw StepParseException("This STEP file has too many parts to open on a phone.")
                builder.addTriangle(t); i += 9
            }
        }

        /** [s] has u and v exchanged, so its outside is the inside. */
        private class Turned(val s: Surface3) : Surface3() {
            override fun at(u: Double, v: Double) = s.at(v, u)
            override fun where(p: P3, out: DoubleArray, hint: DoubleArray?) { s.where(p, out, hint?.let { doubleArrayOf(it[1], it[0]) }); val t = out[0]; out[0] = out[1]; out[1] = t }
        }

        private class Link(val child: Int, val at: Frame)

        /** Follows the file's structure: which shapes there are, and where in an assembly each one goes. */
        private fun shapes() {
            val group = HashMap<Int, Int>()
            fun find(i: Int): Int { var r = i; while (true) { val p = group[r] ?: return r; r = p }; }
            fun join(a: Int, b: Int) { val x = find(a); val y = find(b); if (x != y) group[x] = y }
            val reps = LinkedHashSet<Int>()
            val ofProduct = HashMap<Int, MutableList<Int>>()
            for (id in file.ids("SHAPE_DEFINITION_REPRESENTATION")) {
                val a = rec(id).args; val rep = a.getOrNull(1).ref(); reps += rep
                val of = rec(a.getOrNull(0).ref())
                if (of.type == "PRODUCT_DEFINITION_SHAPE") (of.args.getOrNull(2) as? StepRef)?.let { ofProduct.getOrPut(it.id) { ArrayList() } += rep }
            }
            for (type in listOf("SHAPE_REPRESENTATION_RELATIONSHIP", "REPRESENTATION_RELATIONSHIP")) for (id in file.ids(type)) { val a = rec(id).args; val x = a.getOrNull(2).ref(); val y = a.getOrNull(3).ref(); reps += x; reps += y; join(x, y) }
            val placed = ArrayList<Triple<Int, Int, Frame>>()
            val seen = HashSet<Int>()
            fun placing(id: Int, childFirst: Boolean?) {
                if (!seen.add(id)) return
                val r = parts(id); val rel = r.part("REPRESENTATION_RELATIONSHIP") ?: return; val how = r.part("REPRESENTATION_RELATIONSHIP_WITH_TRANSFORMATION") ?: return
                val a = rel.args.getOrNull(2).ref(); val b = rel.args.getOrNull(3).ref(); reps += a; reps += b
                val d = parts(how.args.getOrNull(0).ref()).part("ITEM_DEFINED_TRANSFORMATION") ?: return
                fun at(item: Any?, rep: Int): Frame { val f = frame(item.ref()); return Frame(f.o * units(rep).mm, f.x, f.y, f.z) }
                val one = at(d.args.getOrNull(2), a); val two = at(d.args.getOrNull(3), b)
                placed += if (childFirst != false) Triple(a, b, Frame.between(one, two)) else Triple(b, a, Frame.between(two, one))
            }
            for (id in file.ids("CONTEXT_DEPENDENT_SHAPE_REPRESENTATION")) {
                val a = rec(id).args; val rel = a.getOrNull(0).ref()
                // The product structure says which of the two is the part and which the assembly.
                val use = (rec(a.getOrNull(1).ref()).args.getOrNull(2) as? StepRef)?.let { rec(it.id) }?.takeIf { it.type == "NEXT_ASSEMBLY_USAGE_OCCURRENCE" }
                val parent = (use?.args?.getOrNull(3) as? StepRef)?.id; val child = (use?.args?.getOrNull(4) as? StepRef)?.id
                val first = parts(rel).part("REPRESENTATION_RELATIONSHIP")?.args?.getOrNull(2)?.let { find(it.ref()) }
                val isChild = ofProduct[child]?.any { find(it) == first } == true; val isParent = ofProduct[parent]?.any { find(it) == first } == true
                placing(rel, if (isChild == isParent) null else isChild)
            }
            for (id in file.ids(StepFile.COMBINED)) if (parts(id).part("REPRESENTATION_RELATIONSHIP_WITH_TRANSFORMATION") != null) placing(id, null)
            if (reps.isEmpty()) for (type in listOf("SHAPE_REPRESENTATION", "ADVANCED_BREP_SHAPE_REPRESENTATION", "MANIFOLD_SURFACE_SHAPE_REPRESENTATION", "FACETED_BREP_SHAPE_REPRESENTATION", "GEOMETRICALLY_BOUNDED_SURFACE_SHAPE_REPRESENTATION", "TESSELLATED_SHAPE_REPRESENTATION")) reps += file.ids(type)

            val members = reps.groupBy(::find)
            val below = HashMap<Int, MutableList<Link>>(); val isPart = HashSet<Int>()
            for ((c, p, f) in placed) { below.getOrPut(find(p)) { ArrayList() } += Link(find(c), f); isPart += find(c) }
            val made = HashMap<Int, Soup>()
            fun soup(g: Int) = made.getOrPut(g) { Soup().also { s -> val all = members[g].orEmpty(); for (exact in listOf(true, false)) if (s.n == 0) for (rep in all) items(rep, s, exact) } }
            fun visit(g: Int, at: Frame?, depth: Int) {
                if (depth > 40) throw StepParseException("The parts of this STEP file are nested too deeply.")
                put(soup(g), at)
                for (l in below[g].orEmpty()) visit(l.child, if (at == null) l.at else at.after(l.at), depth + 1)
            }
            val tops = members.keys.filter { it !in isPart }
            for (g in tops.ifEmpty { members.keys }) visit(g, null, 0)
        }

        private val unitsOf = HashMap<Int, Units>()
        private fun units(rep: Int): Units = unitsOf.getOrPut(rep) {
            var mm = 1.0; var angle = 1.0
            try {
                val context = parts(parts(rep)[0].args.getOrNull(2).ref())
                for (u in context.part("GLOBAL_UNIT_ASSIGNED_CONTEXT")?.args?.getOrNull(0).items()) {
                    val p = parts(u.ref())
                    if (p.part("LENGTH_UNIT") != null) mm = size(p) * 1000 else if (p.part("PLANE_ANGLE_UNIT") != null) angle = size(p)
                }
            } catch (_: StepParseException) { /* without units it is taken as millimetres */ }
            Units(mm, angle)
        }

        private fun size(unit: List<StepRecord>, depth: Int = 0): Double {
            unit.part("SI_UNIT")?.let { return PREFIX[(it.args.getOrNull(0) as? StepEnum)?.name] ?: 1.0 }
            val c = unit.part("CONVERSION_BASED_UNIT") ?: return if (unit.part("LENGTH_UNIT") != null) 0.001 else 1.0
            val m = parts(c.args.getOrNull(1).ref()); val r = m.firstOrNull { it.args.size >= 2 } ?: return 1.0
            return r.args[0].num() * if (depth < 8) size(parts(r.args[1].ref()), depth + 1) else 1.0
        }

        /** The bodies of a representation. [exact]: real faces; otherwise ready-made triangles. */
        private fun items(rep: Int, soup: Soup, exact: Boolean) {
            val u = units(rep)
            for (i in parts(rep)[0].args.getOrNull(1).items()) if (i is StepRef) if (exact) body(i, u, soup, false) else tessellated(i.id, u, soup)
        }

        private fun body(at: Any?, u: Units, soup: Soup, flip: Boolean) {
            val id = (at as? StepRef)?.id ?: return
            val r = rec(id); val a = r.args
            when (r.type) {
                "MANIFOLD_SOLID_BREP", "FACETED_BREP" -> body(a.getOrNull(1), u, soup, flip)
                "BREP_WITH_VOIDS" -> { body(a.getOrNull(1), u, soup, flip); for (v in a.getOrNull(2).items()) body(v, u, soup, flip) }
                "SHELL_BASED_SURFACE_MODEL", "FACE_BASED_SURFACE_MODEL" -> for (s in a.getOrNull(1).items()) body(s, u, soup, flip)
                "ORIENTED_CLOSED_SHELL", "ORIENTED_OPEN_SHELL" -> body(a.getOrNull(2), u, soup, flip != !a.getOrNull(3).yes())
                "CLOSED_SHELL", "OPEN_SHELL", "CONNECTED_FACE_SET" -> shell(a.getOrNull(1).items(), u, soup, flip)
                "MAPPED_ITEM" -> {
                    val map = rec(a.getOrNull(1).ref()).args; val rep = map.getOrNull(1).ref(); val s = Soup(); items(rep, s, true)
                    if (s.n == 0) items(rep, s, false)
                    val to = parts(a.getOrNull(2).ref())[0]
                    val from = frame(map.getOrNull(0).ref()); val target = if (to.type == "AXIS2_PLACEMENT_3D") frame(a[2].ref()) else return
                    val k = units(rep).mm; val move = Frame.between(Frame(from.o * k, from.x, from.y, from.z), Frame(target.o * u.mm, target.x, target.y, target.z))
                    fun p(i: Int) = move.at(s.v[i].toDouble(), s.v[i + 1].toDouble(), s.v[i + 2].toDouble())
                    for (i in 0 until s.n step 9) soup.add(p(i), p(i + 3), p(i + 6))
                }
            }
        }

        // ---- Faces ----

        private fun shell(list: List<Any?>, u: Units, soup: Soup, flip: Boolean) {
            val shape = Shape(u, list)
            for (f in list) {
                faces++
                try { if (!shape.face(f.ref(), flip, soup)) failed++ } catch (_: StepParseException) { failed++ } catch (_: IndexOutOfBoundsException) { failed++ } catch (_: NoSuchElementException) { failed++ }
            }
        }

        private inner class Shape(private val u: Units, list: List<Any?>) {
            private val edges = HashMap<Int, List<P3>>()
            private val surfaces = HashMap<Int, Surface3>()
            private val fine: Fineness

            init {
                // How large it is, from some of its corners.
                var lo = P3(1e300, 1e300, 1e300); var hi = P3(-1e300, -1e300, -1e300)
                val step = (list.size / 200).coerceAtLeast(1)
                for (i in list.indices step step) try {
                    for (b in rec(list[i].ref()).args.getOrNull(1).items()) for (p in corners(b.ref())) { lo = P3(minOf(lo.x, p.x), minOf(lo.y, p.y), minOf(lo.z, p.z)); hi = P3(maxOf(hi.x, p.x), maxOf(hi.y, p.y), maxOf(hi.z, p.z)) }
                } catch (_: StepParseException) { }
                // A closed edge has one corner, and a whole ball has none: then the shapes themselves tell.
                for (i in list.indices step step) try {
                    val f = rec(list[i].ref()); val points = ArrayList<P3>()
                    for (b in f.args.getOrNull(1).items()) { val l = rec(rec(b.ref()).args.getOrNull(1).ref()); if (l.type == "EDGE_LOOP" && l.args.getOrNull(1).items().size <= 4) for (e in l.args[1].items()) {
                        val a = rec(rec(e.ref()).args.getOrNull(3).ref()).args
                        if (a.getOrNull(1).ref() == a.getOrNull(2).ref()) { val c = curve(a.getOrNull(3).ref(), u); if (c.from.isFinite() && c.to.isFinite()) for (k in 0..7) points += c.at(c.from + (c.to - c.from) * k / 8) }
                    } }
                    if (list.size <= 4) (f.args.getOrNull(2) as? StepRef)?.let { s -> surface(s.id, u, 0) }?.let { s -> s.whole?.let { w -> for (k in 0..4) for (j in 0..4) points += s.at(w[0] + (w[1] - w[0]) * k / 5, w[2] + (w[3] - w[2]) * j / 4) } }
                    for (p in points) { lo = P3(minOf(lo.x, p.x), minOf(lo.y, p.y), minOf(lo.z, p.z)); hi = P3(maxOf(hi.x, p.x), maxOf(hi.y, p.y), maxOf(hi.z, p.z)) }
                } catch (_: StepParseException) { }
                val size = if (hi.x >= lo.x) (hi - lo).length else 0.0
                fine = Fineness(if (size > 0) size else 1e6, if (list.size > 6000) 15.0 else 7.5)
            }

            private fun corners(bound: Int): List<P3> {
                val l = rec(rec(bound).args.getOrNull(1).ref())
                return when (l.type) {
                    "EDGE_LOOP" -> l.args.getOrNull(1).items().flatMap { e -> rec(rec(e.ref()).args.getOrNull(3).ref()).args.let { listOf(vertex(it.getOrNull(1).ref()), vertex(it.getOrNull(2).ref())) } }
                    "POLY_LOOP" -> l.args.getOrNull(1).items().map { triple(it.ref()) }
                    else -> emptyList()
                }
            }

            private fun vertex(id: Int) = triple(rec(id).args.getOrNull(1).ref())

            fun face(id: Int, flipped: Boolean, soup: Soup): Boolean {
                val r = rec(id); val a = r.args
                if (r.type == "ORIENTED_FACE") return face(a.getOrNull(2).ref(), flipped != !a.getOrNull(3).yes(), soup)
                // The border runs around the face's own outside; the surface may face the other way.
                val loops = a.getOrNull(1).items().mapNotNull { b -> val q = rec(b.ref()).args; loop(q.getOrNull(1).ref(), q.getOrNull(2).yes()) }
                val k = u.mm
                fun put(p: P3, q: P3, w: P3, turn: Boolean) { if (turn) soup.add(p * k, w * k, q * k) else soup.add(p * k, q * k, w * k) }
                val single = loops.singleOrNull()
                if (single != null && single.size == 3 && (a.getOrNull(2) as? StepRef)?.let { rec(it.id).type == "PLANE" } != false) { put(single[0], single[1], single[2], flipped); return true }
                val named = (a.getOrNull(2) as? StepRef)?.let { surfaces.getOrPut(it.id) { surface(it.id, u, 0) } }
                val sameWay = if (r.type == "FACE") true else a.getOrNull(3).yes()
                // A surface whose u and v were exchanged faces the other way.
                val s = (named as? Turned)?.s ?: named ?: flat(loops) ?: return false
                val turned = sameWay == (named is Turned)
                val border = if (turned) loops.map { it.asReversed() } else loops
                return FaceMesher(s, fine).mesh(border) { p, q, w -> put(p, q, w, turned != flipped) }
            }

            /** The plane of a face that names none. */
            private fun flat(loops: List<List<P3>>): Surface3? {
                val l = loops.maxByOrNull { it.size } ?: return null; if (l.size < 3) return null
                var n = P3(0.0, 0.0, 0.0); for (i in 1 until l.size - 1) n += (l[i] - l[0]) cross (l[i + 1] - l[0])
                return PlaneSurface(Frame.of(l[0], n.unit() ?: return null, null))
            }

            private fun loop(id: Int, forward: Boolean): List<P3>? {
                val l = rec(id)
                val p: List<P3> = when (l.type) {
                    "POLY_LOOP" -> l.args.getOrNull(1).items().map { triple(it.ref()) }
                    "EDGE_LOOP" -> {
                        val out = ArrayList<P3>()
                        for (e in l.args.getOrNull(1).items()) {
                            val o = rec(e.ref()).args; val id2 = o.getOrNull(3).ref(); val c = edges.getOrPut(id2) { edge(id2) }
                            // Every edge gives its points but for the last, which is the next one's first.
                            if (o.getOrNull(4).yes()) for (i in 0 until c.size - 1) out += c[i] else for (i in c.size - 1 downTo 1) out += c[i]
                        }
                        out
                    }
                    else -> return null     // VERTEX_LOOP: a face without a border
                }
                return if (forward) p else p.asReversed()
            }

            private fun edge(id: Int): List<P3> {
                val a = rec(id).args; val p = vertex(a.getOrNull(1).ref()); val q = vertex(a.getOrNull(2).ref())
                val c = curve(a.getOrNull(3).ref(), u)
                if (c is LineCurve) return listOf(p, q)
                val forward = a.getOrNull(4).yes()
                var t0 = c.where(p); var t1 = c.where(q); val turn = c.period
                val closed = a[1].ref() == a[2].ref() || (p - q).length == 0.0
                if (closed && turn == null && c.from.isFinite()) { t0 = if (forward) c.from else c.to; t1 = if (forward) c.to else c.from }
                else if (turn != null) { if (closed) t1 = t0; if (forward && t1 <= t0 + 1e-9 * turn) t1 += turn; if (!forward && t1 >= t0 - 1e-9 * turn) t1 -= turn }
                val w = if (turn != null && c !is EllipseCurve) Wrapped(c, turn) else c
                val out = ArrayList(fine.along(w, t0, t1)); out[0] = p; out += q
                return out
            }
        }

        /** A closed curve that can be followed past its end. */
        private class Wrapped(val c: Curve, val turn: Double) : Curve() {
            override fun at(t: Double) = c.at(c.from + (t - c.from).let { if (it == turn) it else it.mod(turn) })
            override val from get() = c.from
            override val to get() = c.to
            override val pieces get() = c.pieces
        }

        // ---- Curves and surfaces ----

        private fun knots(counts: Any?, values: Any?): DoubleArray {
            val m = counts.items().map { it.num().toInt() }; val v = values.items().map { it.num() }
            if (m.size != v.size || m.any { it !in 1..64 }) throw StepParseException("The STEP file has a damaged curve.")
            return DoubleArray(m.sum()).also { var i = 0; for (k in m.indices) repeat(m[k]) { _ -> it[i++] = v[k] } }
        }

        /** The knots of the kinds that don't list them. */
        private fun knots(type: String, degree: Int, count: Int): DoubleArray = when {
            type.startsWith("BEZIER") -> DoubleArray(count + degree + 1) { ((it + degree - 1) / degree - 1).coerceIn(0, (count - 1) / degree).toDouble() }
            type.startsWith("UNIFORM") -> DoubleArray(count + degree + 1) { it.toDouble() - degree }
            else -> DoubleArray(count + degree + 1) { (it - degree).coerceIn(0, count - degree).toDouble() }
        }

        private fun curve(id: Int, u: Units? = null, depth: Int = 0): Curve {
            if (depth > 16) throw StepParseException("The STEP file refers to itself.")
            val all = parts(id); val r = all[0]; val a = r.args
            fun n(i: Int) = a.getOrNull(i).num()
            all.part("B_SPLINE_CURVE")?.takeIf { all.size > 1 }?.let { b ->
                val degree = b.args[0].num().toInt(); val p = b.args[1].items().map { triple(it.ref()) }
                val k = all.part("B_SPLINE_CURVE_WITH_KNOTS")?.let { knots(it.args[0], it.args[1]) } ?: knots(all.firstOrNull { it.type in PLAIN_CURVES }?.type ?: "", degree, p.size)
                return SplineCurve(Knots.of(degree, k, p.size), p, all.part("RATIONAL_B_SPLINE_CURVE")?.args?.get(0)?.items()?.map { it.num() }?.toDoubleArray()?.takeIf { it.size == p.size })
            }
            return when (r.type) {
                "LINE" -> LineCurve(triple(a.getOrNull(1).ref()), vector(a.getOrNull(2).ref())).also { if (it.d.length == 0.0) throw StepParseException("The STEP file has a line without a direction.") }
                "CIRCLE" -> EllipseCurve(frame(a.getOrNull(1).ref()), n(2), n(2))
                "ELLIPSE" -> EllipseCurve(frame(a.getOrNull(1).ref()), n(2), n(3))
                "PARABOLA" -> ParabolaCurve(frame(a.getOrNull(1).ref()), n(2))
                "HYPERBOLA" -> HyperbolaCurve(frame(a.getOrNull(1).ref()), n(2), n(3))
                "B_SPLINE_CURVE_WITH_KNOTS", "BEZIER_CURVE", "UNIFORM_CURVE", "QUASI_UNIFORM_CURVE" -> {
                    val degree = n(1).toInt(); val p = a.getOrNull(2).items().map { triple(it.ref()) }
                    SplineCurve(Knots.of(degree, if (r.type == "B_SPLINE_CURVE_WITH_KNOTS") knots(a.getOrNull(6), a.getOrNull(7)) else knots(r.type, degree, p.size), p.size), p, null)
                }
                "POLYLINE" -> { val p = a.getOrNull(1).items().map { triple(it.ref()) }; if (p.size < 2) throw StepParseException("The STEP file has a damaged line."); PolylineCurve(p) }
                "SURFACE_CURVE", "SEAM_CURVE", "INTERSECTION_CURVE", "BOUNDED_SURFACE_CURVE" -> curve(a.getOrNull(1).ref(), u, depth + 1)
                "TRIMMED_CURVE" -> {
                    val c = curve(a.getOrNull(1).ref(), u, depth + 1)
                    fun end(v: Any?): Double { val l = v.items(); l.firstOrNull { it is StepRef }?.let { return c.where(triple(it.ref())) }; val t = l.firstOrNull().num(); return if (c is EllipseCurve) t * (u?.angle ?: 1.0) else t }
                    val same = a.getOrNull(4).yes(); var t0 = end(a.getOrNull(2)); var t1 = end(a.getOrNull(3)); if (!same) { val t = t0; t0 = t1; t1 = t }
                    c.period?.let { if (t1 <= t0 + 1e-12) t1 += it }
                    TrimmedCurve(c, minOf(t0, t1), maxOf(t0, t1))
                }
                "COMPOSITE_CURVE" -> JoinedCurve(a.getOrNull(1).items().map { val s = rec(it.ref()).args; curve(s.getOrNull(2).ref(), u, depth + 1).also { c -> if (!c.from.isFinite()) throw StepParseException("The STEP file has an endless curve.") } to s.getOrNull(1).yes() })
                else -> throw StepParseException("${r.type} curves can't be shown yet.")
            }
        }

        private fun surface(id: Int, u: Units, depth: Int): Surface3 {
            if (depth > 16) throw StepParseException("The STEP file refers to itself.")
            val all = parts(id); val r = all[0]; val a = r.args
            fun n(i: Int) = a.getOrNull(i).num()
            fun spline(nu: Int, nv: Int, net: Any?, ku: (Int) -> DoubleArray, kv: (Int) -> DoubleArray, weights: Any?): Surface3 {
                val p = net.items().map { row -> row.items().map { triple(it.ref()) }.toTypedArray() }.toTypedArray()
                if (p.isEmpty() || p.any { it.size != p[0].size }) throw StepParseException("The STEP file has a damaged surface.")
                val w = weights?.items()?.map { row -> row.items().map { it.num() }.toDoubleArray() }?.toTypedArray()?.takeIf { it.size == p.size && it.all { q -> q.size == p[0].size } }
                val s = SplineSurface(Knots.of(nu, ku(p.size), p.size), Knots.of(nv, kv(p[0].size), p[0].size), p, w)
                return if (s.hasSidePoles && s.poles.isEmpty() || s.vPeriod != null && s.uPeriod == null) Turned(s.turned()) else s
            }
            all.part("B_SPLINE_SURFACE")?.takeIf { all.size > 1 }?.let { b ->
                val nu = b.args[0].num().toInt(); val nv = b.args[1].num().toInt(); val k = all.part("B_SPLINE_SURFACE_WITH_KNOTS"); val kind = all.firstOrNull { it.type in PLAIN_SURFACES }?.type ?: ""
                return spline(nu, nv, b.args[2], { if (k != null) knots(k.args[0], k.args[2]) else knots(kind, nu, it) }, { if (k != null) knots(k.args[1], k.args[3]) else knots(kind, nv, it) }, all.part("RATIONAL_B_SPLINE_SURFACE")?.args?.get(0))
            }
            return when (r.type) {
                "PLANE" -> PlaneSurface(frame(a.getOrNull(1).ref()))
                "CYLINDRICAL_SURFACE" -> ConeSurface(frame(a.getOrNull(1).ref()), n(2), 0.0)
                "CONICAL_SURFACE" -> ConeSurface(frame(a.getOrNull(1).ref()), n(2), tan(n(3) * u.angle))
                "SPHERICAL_SURFACE" -> SphereSurface(frame(a.getOrNull(1).ref()), n(2))
                "TOROIDAL_SURFACE", "DEGENERATE_TOROIDAL_SURFACE" -> TorusSurface(frame(a.getOrNull(1).ref()), n(2), n(3))
                "SURFACE_OF_LINEAR_EXTRUSION" -> ExtrudedSurface(curve(a.getOrNull(1).ref(), u), vector(a.getOrNull(2).ref()))
                "SURFACE_OF_REVOLUTION" -> { val x = rec(a.getOrNull(2).ref()).args; TurnedSurface(curve(a.getOrNull(1).ref(), u), triple(x.getOrNull(1).ref()), (x.getOrNull(2) as? StepRef)?.let { triple(it.id) } ?: Frame.WORLD.z) }
                "B_SPLINE_SURFACE_WITH_KNOTS", "BEZIER_SURFACE", "UNIFORM_SURFACE", "QUASI_UNIFORM_SURFACE" -> {
                    val nu = n(1).toInt(); val nv = n(2).toInt(); val own = r.type == "B_SPLINE_SURFACE_WITH_KNOTS"
                    spline(nu, nv, a.getOrNull(3), { if (own) knots(a.getOrNull(8), a.getOrNull(10)) else knots(r.type, nu, it) }, { if (own) knots(a.getOrNull(9), a.getOrNull(11)) else knots(r.type, nv, it) }, null)
                }
                "OFFSET_SURFACE" -> OffsetSurface(surface(a.getOrNull(1).ref(), u, depth + 1), n(2))
                "RECTANGULAR_TRIMMED_SURFACE", "CURVE_BOUNDED_SURFACE" -> surface(a.getOrNull(1).ref(), u, depth + 1)
                else -> throw StepParseException("${r.type} can't be shown yet.")
            }
        }

        // ---- Ready-made triangles (AP242) ----

        private fun tessellated(id: Int, u: Units, soup: Soup, depth: Int = 0) {
            val r = rec(id); val a = r.args
            when (r.type) {
                "TESSELLATED_SOLID", "TESSELLATED_SHELL", "TESSELLATED_GEOMETRIC_SET" -> if (depth < 8) for (i in a.getOrNull(1).items()) tessellated(i.ref(), u, soup, depth + 1)
                "TRIANGULATED_FACE", "COMPLEX_TRIANGULATED_FACE", "TRIANGULATED_SURFACE_SET", "COMPLEX_TRIANGULATED_SURFACE_SET" -> {
                    faces++
                    val p = rec(a.getOrNull(1).ref()).args.getOrNull(2).items().map { q -> val l = q.items(); P3(l[0].num(), l[1].num(), l[2].num()) * u.mm }
                    val at = if (r.type.endsWith("FACE")) 5 else 4
                    val own = a.getOrNull(at).items().map { it.num().toInt() }
                    fun corner(i: Any?): P3 { val k = i.num().toInt(); return p[(if (own.isEmpty()) k else own[k - 1]) - 1] }
                    try {
                        if (!r.type.startsWith("COMPLEX")) for (t in a.getOrNull(at + 1).items()) { val l = t.items(); soup.add(corner(l[0]), corner(l[1]), corner(l[2])) }
                        else {
                            for (strip in a.getOrNull(at + 1).items()) { val l = strip.items(); for (i in 2 until l.size) if (i % 2 == 0) soup.add(corner(l[i - 2]), corner(l[i - 1]), corner(l[i])) else soup.add(corner(l[i - 1]), corner(l[i - 2]), corner(l[i])) }
                            for (fan in a.getOrNull(at + 2).items()) { val l = fan.items(); for (i in 2 until l.size) soup.add(corner(l[0]), corner(l[i - 1]), corner(l[i])) }
                        }
                    } catch (_: IndexOutOfBoundsException) { failed++ }
                }
            }
        }
    }

    private const val MOST_TRIANGLES = 6_000_000
    private val PLAIN_CURVES = setOf("BEZIER_CURVE", "UNIFORM_CURVE", "QUASI_UNIFORM_CURVE")
    private val PLAIN_SURFACES = setOf("BEZIER_SURFACE", "UNIFORM_SURFACE", "QUASI_UNIFORM_SURFACE")
    private val PREFIX = mapOf("EXA" to 1e18, "PETA" to 1e15, "TERA" to 1e12, "GIGA" to 1e9, "MEGA" to 1e6, "KILO" to 1e3, "HECTO" to 1e2, "DECA" to 1e1, "DECI" to 1e-1, "CENTI" to 1e-2, "MILLI" to 1e-3, "MICRO" to 1e-6, "NANO" to 1e-9, "PICO" to 1e-12)
}
