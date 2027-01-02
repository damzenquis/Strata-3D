package app.strata3d.model

import java.io.InputStream

class StepParseException(message: String, cause: Throwable? = null) : ModelParseException(message, cause)

/** A reference to another entity (`#12`). */
internal class StepRef(val id: Int)

/** One STEP record, `TYPE(arguments)`. Arguments are Double, String, [StepRef], [StepEnum], [StepRecord], List or null. */
internal class StepRecord(val type: String, val args: List<Any?>)

/** `.NAME.` */
internal class StepEnum(val name: String)

/**
 * The data of a STEP file (ISO 10303-21). Only where each entity starts is remembered; entities are read when they are
 * asked for, so that a large file doesn't have to fit in memory twice.
 */
internal class StepFile(private val b: ByteArray, private val length: Int) {
    private val starts = IntTable()
    private val byType = HashMap<String, MutableList<Int>>()

    init { index() }

    val isEmpty: Boolean get() = starts.size == 0

    /** The entities of the types in [LISTED], in file order. */
    fun ids(type: String): List<Int> = byType[type].orEmpty()

    /** The parts of an entity: one, or several for a combined one such as `(LENGTH_UNIT() NAMED_UNIT(*) ...)`. */
    fun parts(id: Int): List<StepRecord> {
        val at = starts[id]
        if (at < 0) throw StepParseException("The STEP file refers to #$id, which isn't in it. It may be damaged or cut off.")
        return Reader(at).entity()
    }

    private fun index() {
        var i = 0
        while (i < length) {
            when (val c = b[i].toInt()) {
                '\''.code -> i = afterString(i)
                '/'.code -> i = if (i + 1 < length && b[i + 1].toInt() == '*'.code) afterComment(i) else i + 1
                '#'.code -> {
                    var id = 0L; var k = i + 1
                    while (k < length && b[k] in DIGITS) { id = id * 10 + (b[k] - ZERO); k++; if (id > Int.MAX_VALUE) throw StepParseException("The STEP file has entity numbers that are too large.") }
                    k = blank(k)
                    if (k < length && b[k].toInt() == '='.code) {
                        k = blank(k + 1)
                        starts[id.toInt()] = k
                        if (k < length && b[k].toInt() == '('.code) byType.getOrPut(COMBINED) { ArrayList() } += id.toInt()
                        else { val e = nameEnd(k); LISTED[name(k, e)]?.let { byType.getOrPut(it) { ArrayList() } += id.toInt() }; k = e }
                        // On to the end of the statement.
                        while (k < length && b[k].toInt() != ';'.code) k = when (b[k].toInt()) {
                            '\''.code -> afterString(k)
                            '/'.code -> if (k + 1 < length && b[k + 1].toInt() == '*'.code) afterComment(k) else k + 1
                            else -> k + 1
                        }
                    }
                    i = k
                }
                else -> i++
            }
        }
    }

    private fun afterString(at: Int): Int { var i = at + 1; while (i < length && b[i].toInt() != '\''.code) i++; return i + 1 }
    private fun afterComment(at: Int): Int { var i = at + 2; while (i + 1 < length && !(b[i].toInt() == '*'.code && b[i + 1].toInt() == '/'.code)) i++; return i + 2 }
    private fun blank(at: Int): Int {
        var i = at
        while (i < length) i = if (b[i] <= 32) i + 1 else if (b[i].toInt() == '/'.code && i + 1 < length && b[i + 1].toInt() == '*'.code) afterComment(i) else return i
        return i
    }
    private fun nameEnd(at: Int): Int { var i = at; while (i < length) { val c = b[i].toInt().toChar(); if (c in 'A'..'Z' || c in 'a'..'z' || c == '_' || c in '0'..'9') i++ else break }; return i }
    private fun name(from: Int, to: Int) = String(b, from, to - from, Charsets.ISO_8859_1).uppercase()

    private inner class Reader(var i: Int) {
        private fun fail(): Nothing = throw StepParseException("The STEP file is damaged or cut off.")
        private fun peek(): Int { i = blank(i); if (i >= length) fail(); return b[i].toInt() }

        fun entity(): List<StepRecord> {
            if (peek() != '('.code) return listOf(record())
            i++
            val out = ArrayList<StepRecord>(6)
            while (peek() != ')'.code) out += record()
            return out
        }

        private fun record(): StepRecord {
            peek()
            val e = nameEnd(i); if (e == i) fail()
            val n = name(i, e); i = e
            if (peek() != '('.code) fail()
            return StepRecord(n, list(0))
        }

        private fun list(depth: Int): List<Any?> {
            if (depth > 32) fail()
            i++
            val out = ArrayList<Any?>(4)
            while (true) {
                when (peek()) {
                    ')'.code -> { i++; return out }
                    ','.code -> i++
                    else -> out += value(depth)
                }
            }
        }

        private fun value(depth: Int): Any? {
            val c = b[i].toInt()
            return when {
                c == '$'.code || c == '*'.code -> { i++; null }
                c == '('.code -> list(depth + 1)
                c == '#'.code -> { i++; var id = 0; while (i < length && b[i] in DIGITS) { id = id * 10 + (b[i] - ZERO); i++ }; StepRef(id) }
                c == '\''.code -> { val from = i + 1; i = afterString(i); while (i < length && b[i].toInt() == '\''.code) i = afterString(i); String(b, from, (i - 1 - from).coerceAtLeast(0), Charsets.ISO_8859_1) }
                c == '"'.code -> { i++; while (i < length && b[i].toInt() != '"'.code) i++; i++; null }
                c == '.'.code && i + 1 < length && b[i + 1] !in DIGITS -> { val from = ++i; while (i < length && b[i].toInt() != '.'.code) i++; StepEnum(name(from, minOf(i, length)).also { i++ }) }
                b[i] in DIGITS || c == '-'.code || c == '+'.code || c == '.'.code -> number()
                else -> record()
            }
        }

        private fun number(): Double {
            val from = i
            while (i < length) { val c = b[i].toInt().toChar(); if (c in '0'..'9' || c == '.' || c == '-' || c == '+' || c == 'E' || c == 'e' || c == 'D' || c == 'd') i++ else break }
            return String(b, from, i - from, Charsets.ISO_8859_1).replace('D', 'E').replace('d', 'e').toDoubleOrNull() ?: fail()
        }
    }

    companion object {
        const val COMBINED = "()"
        private const val ZERO = '0'.code.toByte()
        private val DIGITS = ZERO..'9'.code.toByte()
        private const val MOST_BYTES = 120 shl 20

        /** The types that are looked up by type; everything else is reached by reference. */
        private val LISTED = listOf(
            "SHAPE_DEFINITION_REPRESENTATION", "CONTEXT_DEPENDENT_SHAPE_REPRESENTATION", "SHAPE_REPRESENTATION_RELATIONSHIP", "REPRESENTATION_RELATIONSHIP",
            "SHAPE_REPRESENTATION", "ADVANCED_BREP_SHAPE_REPRESENTATION", "MANIFOLD_SURFACE_SHAPE_REPRESENTATION", "FACETED_BREP_SHAPE_REPRESENTATION",
            "GEOMETRICALLY_BOUNDED_SURFACE_SHAPE_REPRESENTATION", "TESSELLATED_SHAPE_REPRESENTATION", "CLOSED_SHELL", "OPEN_SHELL",
            "TRIANGULATED_FACE", "COMPLEX_TRIANGULATED_FACE", "TRIANGULATED_SURFACE_SET", "COMPLEX_TRIANGULATED_SURFACE_SET",
        ).associateWith { it }

        fun read(input: InputStream, knownLength: Long): StepFile {
            val tooLarge = "This STEP file is too large to open on a phone."
            if (knownLength > MOST_BYTES) throw StepParseException(tooLarge)
            var buffer = ByteArray(if (knownLength > 0) knownLength.toInt() + 1 else 1 shl 20)
            var n = 0
            while (true) {
                if (n == buffer.size) { if (n >= MOST_BYTES) throw StepParseException(tooLarge); buffer = buffer.copyOf(minOf(n * 2L, MOST_BYTES.toLong() + 1).toInt()) }
                val c = input.read(buffer, n, buffer.size - n)
                if (c < 0) break
                n += c
            }
            return StepFile(buffer, n)
        }
    }
}

/** From entity numbers to numbers from 0 up. */
internal class IntTable {
    private var keys = IntArray(1 shl 12)
    private var values = IntArray(1 shl 12)
    var size = 0
        private set

    private fun slot(k: IntArray, key: Int): Int { var i = (key * -0x61c88647 ushr 7) and (k.size - 1); while (k[i] != 0 && k[i] != key + 1) i = (i + 1) and (k.size - 1); return i }

    operator fun get(key: Int): Int { val i = slot(keys, key); return if (keys[i] == 0) -1 else values[i] }

    operator fun set(key: Int, value: Int) {
        val i = slot(keys, key)
        if (keys[i] == 0) { keys[i] = key + 1; size++ }
        values[i] = value
        if (size * 2 > keys.size) {
            val k = IntArray(keys.size * 2); val v = IntArray(k.size)
            for (j in keys.indices) if (keys[j] != 0) { val s = slot(k, keys[j] - 1); k[s] = keys[j]; v[s] = values[j] }
            keys = k; values = v
        }
    }
}
