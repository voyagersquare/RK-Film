package com.voyagersquare.rkfilm.core

import java.util.stream.IntStream
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Primjenjuje film na sliku u punoj rezoluciji (koristi se pri snimanju i uvozu fotografija).
 *
 * Redoslijed (približno kao u stvarnosti):
 *  1. mekoća (optika + raspršenje svjetla u emulziji)
 *  2. vinjeta (objektiv)
 *  3. halacija (svjetlo odbijeno od podloge filma)
 *  4. LUT: tonska krivulja, kontrast, boje / C-B pretvorba filma
 *  5. zrno (ovisi o gustoći, tj. svjetlini nakon razvijanja)
 *
 * Pikseli su ARGB_8888 (isti format kao Android Bitmap.getPixels).
 */
class FilmProcessor(
    private val profile: FilmProfile,
    private val lut: CubeLut,
) {
    /** Referentna visina slike za koju su zadane veličine zrna i mekoće. */
    private val referenceHeight = 3000f

    fun process(pixels: IntArray, width: Int, height: Int, seed: Long = System.nanoTime()) {
        require(pixels.size >= width * height)
        val shortSide = min(width, height).toFloat()
        val scale = shortSide / referenceHeight

        // 1. Mekoća
        val softPx = profile.softness * scale
        if (softPx >= 0.15f) gaussianBlurArgb(pixels, width, height, softPx)

        // 3. Halacija se računa na smanjenoj slici (prije LUT-a).
        val halo = if (profile.halation.amount > 0f) HaloMap.build(pixels, width, height, profile.halation) else null

        val grain = GrainField(profile.grain, profile.type == FilmType.BW, max(1f, profile.grain.size * scale), seed)

        val stripeHeight = 64
        val stripes = (height + stripeHeight - 1) / stripeHeight
        IntStream.range(0, stripes).parallel().forEach { s ->
            val y0 = s * stripeHeight
            val y1 = min(height, y0 + stripeHeight)
            processRows(pixels, width, height, y0, y1, halo, grain)
        }
    }

    private fun processRows(
        pixels: IntArray, width: Int, height: Int, y0: Int, y1: Int,
        halo: HaloMap?, grain: GrainField,
    ) {
        val rgb = FloatArray(3)
        val out = FloatArray(3)
        val noise = FloatArray(3)
        val vig = profile.vignette
        val hal = profile.halation
        val halR = hal.color.getOrElse(0) { 1f } * hal.amount
        val halG = hal.color.getOrElse(1) { 0.3f } * hal.amount
        val halB = hal.color.getOrElse(2) { 0.1f } * hal.amount
        val isBw = profile.type == FilmType.BW
        val g = profile.grain
        val cx = (width - 1) / 2f
        val cy = (height - 1) / 2f
        val invHalfDiag = 1f / sqrt(cx * cx + cy * cy).coerceAtLeast(1f)
        val vigInner = 1f - vig.softness.coerceIn(0.01f, 1f)
        val grainRows = grain.rowsFor(y0, y1, width)

        for (y in y0 until y1) {
            val dy = (y - cy) * invHalfDiag
            var idx = y * width
            for (x in 0 until width) {
                val p = pixels[idx]
                var r = ((p shr 16) and 0xFF) * INV255
                var gg = ((p shr 8) and 0xFF) * INV255
                var b = (p and 0xFF) * INV255

                // 2. Vinjeta (množenje u linearnom svjetlu ≈ pow(f, 1/2.2) u sRGB)
                if (vig.amount > 0f) {
                    val dx = (x - cx) * invHalfDiag
                    val rr = sqrt(dx * dx + dy * dy)
                    val t = ((rr - vigInner) / (1f - vigInner)).coerceIn(0f, 1f)
                    val f = 1f - vig.amount * t * t * (3f - 2f * t)
                    val k = f.pow(0.4545f)
                    r *= k; gg *= k; b *= k
                }

                // 3. Halacija (screen blend)
                if (halo != null) {
                    val h = halo.sample(x, y)
                    if (h > 0.0005f) {
                        r = 1f - (1f - r) * (1f - min(1f, h * halR))
                        gg = 1f - (1f - gg) * (1f - min(1f, h * halG))
                        b = 1f - (1f - b) * (1f - min(1f, h * halB))
                    }
                }

                // 4. LUT filma
                lut.lookup(r, gg, b, out)

                // 5. Zrno
                if (g.amount > 0f) {
                    val lum = 0.2126f * out[0] + 0.7152f * out[1] + 0.0722f * out[2]
                    val inv = 1f - lum
                    // Bernsteinove težine: sjene / srednji tonovi / svjetla
                    val w = g.shadows * inv * inv + g.midtones * 2f * lum * inv + g.highlights * lum * lum
                    grainRows.sample(x, y, noise)
                    val a = g.amount * GRAIN_SCALE * w
                    if (isBw) {
                        val d = a * noise[0]
                        out[0] += d; out[1] += d; out[2] += d
                    } else {
                        val c = g.chroma
                        val base = a * noise[0]
                        val ch1 = a * c * noise[1]
                        val ch2 = a * c * noise[2]
                        // dva kromatska smjera (približno crveno-cijan i plavo-žuto)
                        out[0] += base + ch1
                        out[1] += base - 0.5f * ch1 - 0.3f * ch2
                        out[2] += base + ch2
                    }
                }

                pixels[idx] = (p and 0xFF000000.toInt()) or
                    (to8(out[0]) shl 16) or (to8(out[1]) shl 8) or to8(out[2])
                idx++
            }
        }
    }

    companion object {
        private const val INV255 = 1f / 255f

        /** amount = 1 daje standardnu devijaciju zrna ~0.12 (sRGB) u srednjim tonovima. */
        const val GRAIN_SCALE = 0.12f

        private fun to8(v: Float): Int = (clamp01(v) * 255f + 0.5f).toInt()
    }
}

/**
 * Polje zrna: Gaussov šum na mreži razmaka `size` piksela, interpoliran kubnim B-splineom
 * (daje mekane "mrlje" poput zrna srebra), pomiješan s finim pikselnim šumom.
 * Vrijednosti ovise samo o (x, y, seed), pa obrada po trakama daje bešavne rezultate.
 */
internal class GrainField(
    private val params: GrainParams,
    private val mono: Boolean,
    private val size: Float,
    private val seed: Long,
) {
    private val channels = if (mono || params.chroma <= 0f) 1 else 3
    private val inv = 1f / size
    private val rough = params.roughness.coerceIn(0f, 1f)
    private val smoothWeight = sqrt(1f - rough * rough)

    inner class Rows(private val gx0: Int, private val gy0: Int, private val gw: Int, private val gh: Int) {
        private val grid = Array(channels) { c ->
            FloatArray(gw * gh).also { arr ->
                for (j in 0 until gh) for (i in 0 until gw) {
                    arr[j * gw + i] = gaussian(gx0 + i, gy0 + j, c + 1)
                }
            }
        }
        private val wx = FloatArray(4)
        private val wy = FloatArray(4)

        fun sample(x: Int, y: Int, out: FloatArray) {
            val fx = x * inv
            val fy = y * inv
            val ix = fx.toInt()
            val iy = fy.toInt()
            bspline(fx - ix, wx)
            bspline(fy - iy, wy)
            val bx = ix - 1 - gx0
            val by = iy - 1 - gy0
            for (c in 0 until channels) {
                val arr = grid[c]
                var sum = 0f
                for (j in 0 until 4) {
                    val row = (by + j) * gw + bx
                    sum += wy[j] * (wx[0] * arr[row] + wx[1] * arr[row + 1] + wx[2] * arr[row + 2] + wx[3] * arr[row + 3])
                }
                val smooth = sum * BSPLINE_NORM
                val fine = if (rough > 0f) gaussian(x, y, 100 + c) else 0f
                out[c] = smoothWeight * smooth + rough * fine
            }
            if (channels == 1) {
                out[1] = 0f; out[2] = 0f
            }
        }
    }

    fun rowsFor(y0: Int, y1: Int, width: Int): Rows {
        val gy0 = (y0 * inv).toInt() - 1
        val gy1 = ((y1 - 1) * inv).toInt() + 3
        val gw = ((width - 1) * inv).toInt() + 4
        return Rows(-1, gy0, gw + 1, gy1 - gy0 + 1)
    }

    /** Približno N(0,1) iz hasha (Irwin–Hall s 4 uniformne varijable). */
    private fun gaussian(x: Int, y: Int, c: Int): Float {
        var h = seed xor (x.toLong() * -0x61c8864680b583ebL) xor (y.toLong() * -0x3d4d51c2d82b14b1L) xor (c.toLong() shl 56)
        h = mix(h)
        val u1 = (h and 0xFFFF).toFloat()
        val u2 = ((h ushr 16) and 0xFFFF).toFloat()
        val u3 = ((h ushr 32) and 0xFFFF).toFloat()
        val u4 = ((h ushr 48) and 0xFFFF).toFloat()
        // zbroj 4 U(0,1): srednja 2, varijanca 1/3
        return ((u1 + u2 + u3 + u4) * (1f / 65535f) - 2f) * 1.7320508f
    }

    companion object {
        /** 1 / std interpoliranog bijelog šuma za 2D kubni B-spline (≈ 1/0.479). */
        const val BSPLINE_NORM = 2.087f

        fun mix(z0: Long): Long {
            var z = z0
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return z xor (z ushr 31)
        }

        fun bspline(t: Float, w: FloatArray) {
            val t2 = t * t
            val t3 = t2 * t
            val it = 1f - t
            w[0] = it * it * it / 6f
            w[1] = (3f * t3 - 6f * t2 + 4f) / 6f
            w[2] = (-3f * t3 + 3f * t2 + 3f * t + 1f) / 6f
            w[3] = t3 / 6f
        }
    }
}

/** Mapa sjaja halacije, izračunata na smanjenoj slici i bilinearno uzorkovana. */
internal class HaloMap private constructor(
    private val data: FloatArray,
    private val w: Int,
    private val h: Int,
    private val factor: Int,
) {
    fun sample(x: Int, y: Int): Float {
        val fx = ((x + 0.5f) / factor - 0.5f).coerceIn(0f, (w - 1).toFloat())
        val fy = ((y + 0.5f) / factor - 0.5f).coerceIn(0f, (h - 1).toFloat())
        val x0 = min(fx.toInt(), w - 2).coerceAtLeast(0)
        val y0 = min(fy.toInt(), h - 2).coerceAtLeast(0)
        val dx = fx - x0
        val dy = fy - y0
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val a = data[y0 * w + x0] + (data[y0 * w + x1] - data[y0 * w + x0]) * dx
        val b = data[y1 * w + x0] + (data[y1 * w + x1] - data[y1 * w + x0]) * dx
        return a + (b - a) * dy
    }

    companion object {
        fun build(pixels: IntArray, width: Int, height: Int, p: HalationParams): HaloMap {
            val factor = max(1, (min(width, height) / 600f).roundToInt())
            val w = max(1, width / factor)
            val h = max(1, height / factor)
            val mask = FloatArray(w * h)
            val thr = p.threshold.coerceIn(0f, 0.999f)
            val lin = FloatArray(256) { (it / 255f).toDouble().pow(2.2).toFloat() }
            for (y in 0 until h) for (x in 0 until w) {
                var sum = 0f
                for (yy in 0 until factor) {
                    val row = (y * factor + yy) * width + x * factor
                    for (xx in 0 until factor) {
                        val q = pixels[row + xx]
                        val l = 0.2126f * lin[(q shr 16) and 0xFF] + 0.7152f * lin[(q shr 8) and 0xFF] + 0.0722f * lin[q and 0xFF]
                        sum += l
                    }
                }
                val l = sum / (factor * factor)
                val t = ((l - thr) / (1f - thr)).coerceIn(0f, 1f)
                mask[y * w + x] = t * t
            }
            val sigma = max(0.5f, p.radius * min(width, height) / factor)
            gaussianBlurFloat(mask, w, h, sigma)
            return HaloMap(mask, w, h, factor)
        }
    }
}

/** Približni Gaussov blur s 3 prolaza box blura (O(n) bez obzira na polumjer). */
internal fun gaussianBlurFloat(data: FloatArray, w: Int, h: Int, sigma: Float) {
    val boxes = boxesForGauss(sigma, 3)
    val tmp = FloatArray(data.size)
    for (r in boxes) {
        boxBlurH(data, tmp, w, h, r)
        boxBlurV(tmp, data, w, h, r)
    }
}

private fun boxesForGauss(sigma: Float, n: Int): IntArray {
    val wIdeal = sqrt(12f * sigma * sigma / n + 1f)
    var wl = wIdeal.toInt()
    if (wl % 2 == 0) wl--
    val wu = wl + 2
    val mIdeal = (12f * sigma * sigma - n * wl * wl - 4f * n * wl - 3f * n) / (-4f * wl - 4f)
    val m = mIdeal.roundToInt()
    return IntArray(n) { i -> ((if (i < m) wl else wu) - 1) / 2 }
}

private fun boxBlurH(src: FloatArray, dst: FloatArray, w: Int, h: Int, r: Int) {
    if (r <= 0) { src.copyInto(dst); return }
    val norm = 1f / (2 * r + 1)
    for (y in 0 until h) {
        val row = y * w
        var acc = 0f
        for (i in -r..r) acc += src[row + i.coerceIn(0, w - 1)]
        for (x in 0 until w) {
            dst[row + x] = acc * norm
            acc += src[row + (x + r + 1).coerceAtMost(w - 1)] - src[row + (x - r).coerceAtLeast(0)]
        }
    }
}

private fun boxBlurV(src: FloatArray, dst: FloatArray, w: Int, h: Int, r: Int) {
    if (r <= 0) { src.copyInto(dst); return }
    val norm = 1f / (2 * r + 1)
    for (x in 0 until w) {
        var acc = 0f
        for (i in -r..r) acc += src[i.coerceIn(0, h - 1) * w + x]
        for (y in 0 until h) {
            dst[y * w + x] = acc * norm
            acc += src[(y + r + 1).coerceAtMost(h - 1) * w + x] - src[(y - r).coerceAtLeast(0) * w + x]
        }
    }
}

/** Mali Gaussov blur ARGB slike (separabilan), za "mekoću" filma. */
internal fun gaussianBlurArgb(pixels: IntArray, w: Int, h: Int, sigma: Float) {
    val radius = max(1, (sigma * 2.5f).toInt() + 1)
    val kernel = FloatArray(2 * radius + 1) { i ->
        val d = (i - radius).toFloat()
        exp(-(d * d) / (2f * sigma * sigma))
    }
    val sum = kernel.sum()
    for (i in kernel.indices) kernel[i] /= sum
    val tmp = IntArray(w * h)

    IntStream.range(0, h).parallel().forEach { y ->
        val row = y * w
        for (x in 0 until w) {
            var r = 0f; var g = 0f; var b = 0f
            for (k in -radius..radius) {
                val q = pixels[row + (x + k).coerceIn(0, w - 1)]
                val wt = kernel[k + radius]
                r += wt * ((q shr 16) and 0xFF); g += wt * ((q shr 8) and 0xFF); b += wt * (q and 0xFF)
            }
            tmp[row + x] = (pixels[row + x] and 0xFF000000.toInt()) or
                ((r + 0.5f).toInt() shl 16) or ((g + 0.5f).toInt() shl 8) or (b + 0.5f).toInt()
        }
    }
    IntStream.range(0, h).parallel().forEach { y ->
        for (x in 0 until w) {
            var r = 0f; var g = 0f; var b = 0f
            for (k in -radius..radius) {
                val q = tmp[(y + k).coerceIn(0, h - 1) * w + x]
                val wt = kernel[k + radius]
                r += wt * ((q shr 16) and 0xFF); g += wt * ((q shr 8) and 0xFF); b += wt * (q and 0xFF)
            }
            pixels[y * w + x] = (tmp[y * w + x] and 0xFF000000.toInt()) or
                ((r + 0.5f).toInt() shl 16) or ((g + 0.5f).toInt() shl 8) or (b + 0.5f).toInt()
        }
    }
}
