package app.strata3d.capture.quality

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.sin

class ScanChecksTest {
    private val noise = Random(3)
    private fun grey(v: Double): Int { val g = (v + noise.nextGaussian() * 2).toInt().coerceIn(0, 255); return g * 0x010101 }
    private fun picture(w: Int = 360, h: Int = 480, f: (Int, Int) -> Double) = Picture(w, h, IntArray(w * h) { grey(f(it % w, it / w)) })

    /** Irregular blocks of ink, like printed pages. */
    private fun page(): (Int, Int) -> Double {
        val r = Random(5); val ink = Array(200) { DoubleArray(200) { if (r.nextInt(3) == 0) 40.0 else 220.0 } }
        return { x, y -> ink[y / 5 % 200][x / 5 % 200] }
    }

    private fun withObject(back: (Int, Int) -> Double, side: Int, value: Double = 235.0): (Int, Int) -> Double =
        { x, y -> if (x in 180 - side / 2 until 180 + side / 2 && y in 240 - side / 2 until 240 + side / 2) value else back(x, y) }

    @Test fun plainStripedAndRepeatingSurfacesAreHard() {
        val hard = mapOf<String, (Int, Int) -> Double>(
            "plain" to { _, _ -> 90.0 }, "shaded" to { x, _ -> 80 + x / 4.0 },
            "stripes" to { x, y -> 100 + 40 * sin((x + 0.4 * y) / 2.5) }, "tiles" to { x, y -> if ((x / 20 + y / 20) % 2 == 0) 60.0 else 180.0 },
        )
        for ((name, f) in hard) assertTrue(name, SurfaceCheck.isHard(picture(f = withObject(f, 60)), 0.5, 0.5))
    }

    @Test fun printedPagesAreFineWhereverTheTapIs() {
        val p = picture(f = withObject(page(), 60))
        for ((u, v) in listOf(0.5 to 0.5, 0.2 to 0.7, 0.99 to 0.99)) assertFalse("$u $v", SurfaceCheck.isHard(p, u, v))
    }

    @Test fun aLargePrintedObjectOnAPlainTableIsFine() {
        val print = page()
        assertFalse(SurfaceCheck.isHard(picture { x, y -> if (x in 80..280 && y in 120..360) print(x, y) else 90.0 }, 0.5, 0.5))
    }

    @Test fun theSizeOfAPlainObjectIsMeasuredOnAnySurface() {
        for (back in listOf<(Int, Int) -> Double>({ _, _ -> 90.0 }, { x, y -> page()(x, y) * 0.6 })) {
            assertEquals(60.0 / 360, ObjectSize.at(picture(f = withObject(back, 60)), 0.5, 0.5)!!.share, 0.03)
        }
    }

    @Test fun theGreysBetweenInkAndPaperAreStillTheSurface() {
        // Bands of ink and paper with every grey between them, as small print looks from further away.
        val print: (Int, Int) -> Double = { x, y -> 110 + 85 * kotlin.math.sin(x / 9.0) * kotlin.math.cos(y / 7.0) }
        assertEquals(70.0 / 360, ObjectSize.at(picture { x, y -> if (x in 145..214 && y in 205..274) 255.0 else print(x, y) }, 0.5, 0.5)!!.share, 0.03)
    }

    @Test fun aLabelIsNotTakenForTheObject() {
        // A white label on a grey bottle that fills the picture, on a dark table.
        assertNull(ObjectSize.at(picture { x, y -> if (x in 155..205 && y in 215..265) 235.0 else if (x in 100..260 && y in 60..440) 130.0 else 40.0 }, 0.5, 0.5))
        // An object that goes on outside the picture has no size.
        assertNull(ObjectSize.at(picture { x, _ -> if (x in 100..260) 200.0 else 40.0 }, 0.5, 0.5))
    }

    @Test fun theObjectIsFoundAgainButNotASpeck() {
        val dark: (Int, Int) -> Double = { _, _ -> 60.0 }
        val before = ObjectSize.at(picture(f = withObject(dark, 90)), 0.5, 0.5)!!
        assertNotNull(ObjectSize.find(picture { x, y -> withObject(dark, 70)(x - 40, y + 30) }, before))
        assertNull(ObjectSize.find(picture(f = withObject(dark, 12)), before))
        assertNull(ObjectSize.find(picture(f = dark), before))
    }

    @Test fun blurredPhotosAreToldFromSharpAndPlainOnes() {
        val print = page()
        fun photo(blur: Int) = picture(640, 640) { x, y -> (-blur..blur).sumOf { print((x + it).coerceAtLeast(0) / 6, y / 6) } / (2 * blur + 1) }
        val check = BlurCheck()
        repeat(4) { assertFalse(check.isBlurred(photo(0))) }
        assertTrue(check.isBlurred(photo(14)))
        assertFalse(check.isBlurred(photo(0)))
        assertFalse(check.isBlurred(picture(640, 640) { _, _ -> 120.0 }))   // a plain side: only noise
        assertTrue(BlurCheck().isBlurred(photo(14)))
    }

    @Test fun shrinkingAveragesAndKeepsSmallPictures() {
        val p = Picture(4, 4, IntArray(16) { if (it % 2 == 0) 0 else 0xC8C8C8 })
        assertEquals(0x646464, p.shrunk(2).rgb[0]); assertEquals(p, p.shrunk(8))
    }
}
