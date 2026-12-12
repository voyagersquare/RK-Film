package com.voyagersquare.rkfilm.core

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FilmProcessorTest {

    private fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    @Test
    fun identityLutWithoutEffectsKeepsPixels() {
        val profile = FilmProfile(id = "t", name = "t", grain = GrainParams(amount = 0f))
        val pixels = IntArray(64 * 48) { (0xFF shl 24) or ((it * 7919) and 0xFFFFFF) }
        val copy = pixels.copyOf()
        FilmProcessor(profile, CubeLut.identity(17)).process(pixels, 64, 48)
        for (i in pixels.indices) {
            val a = pixels[i]; val b = copy[i]
            for (sh in intArrayOf(0, 8, 16)) {
                assertTrue(abs(((a shr sh) and 0xFF) - ((b shr sh) and 0xFF)) <= 1, "pixel $i differs")
            }
        }
    }

    @Test
    fun cubeParsingRoundTrip() {
        val sb = StringBuilder("TITLE \"t\"\nLUT_3D_SIZE 2\n")
        for (b in 0..1) for (g in 0..1) for (r in 0..1) sb.append("$r $g $b\n")
        val lut = CubeLut.parse(sb.toString())
        val out = FloatArray(3)
        lut.lookup(0.25f, 0.5f, 0.75f, out)
        assertEquals(0.25f, out[0], 1e-5f)
        assertEquals(0.5f, out[1], 1e-5f)
        assertEquals(0.75f, out[2], 1e-5f)
    }

    @Test
    fun grainIsZeroMeanAndScaledByAmount() {
        val w = 400; val h = 300
        val profile = FilmProfile(
            id = "t", name = "t", type = FilmType.BW,
            grain = GrainParams(amount = 0.3f, size = 1.5f, shadows = 1f, midtones = 1f, highlights = 1f),
        )
        val pixels = IntArray(w * h) { gray(128) }
        FilmProcessor(profile, CubeLut.identity()).process(pixels, w, h, seed = 42)
        var sum = 0.0; var sq = 0.0
        for (p in pixels) { val v = (p and 0xFF) / 255.0; sum += v; sq += v * v }
        val mean = sum / pixels.size
        val std = sqrt(sq / pixels.size - mean * mean)
        assertEquals(128 / 255.0, mean, 0.01)
        val expected = 0.3 * FilmProcessor.GRAIN_SCALE
        assertTrue(abs(std - expected) < expected * 0.25, "std=$std expected≈$expected")
        // C/B zrno ne smije dodati boju
        assertTrue(pixels.all { ((it shr 16) and 0xFF) == (it and 0xFF) })
    }

    @Test
    fun stripesAreSeamless() {
        // isti seed => isti rezultat bez obzira na paralelnu obradu
        val w = 300; val h = 260
        val profile = FilmProfile(id = "t", name = "t", grain = GrainParams(amount = 0.5f, size = 2.3f))
        val a = IntArray(w * h) { gray(100) }
        val b = IntArray(w * h) { gray(100) }
        FilmProcessor(profile, CubeLut.identity()).process(a, w, h, seed = 7)
        FilmProcessor(profile, CubeLut.identity()).process(b, w, h, seed = 7)
        assertTrue(a.contentEquals(b))
    }

    @Test
    fun halationBrightensAroundHighlight() {
        val w = 200; val h = 200
        val profile = FilmProfile(
            id = "t", name = "t", grain = GrainParams(amount = 0f),
            halation = HalationParams(amount = 1f, threshold = 0.5f, radius = 0.05f),
        )
        val pixels = IntArray(w * h) { gray(20) }
        for (y in 95..105) for (x in 95..105) pixels[y * w + x] = gray(255)
        FilmProcessor(profile, CubeLut.identity()).process(pixels, w, h)
        val near = pixels[100 * w + 112]
        assertTrue(((near shr 16) and 0xFF) > 20 + 3, "red glow expected near highlight")
        assertTrue(((near shr 16) and 0xFF) > (near and 0xFF), "glow should be reddish")
    }
}
