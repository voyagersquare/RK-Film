package com.voyagersquare.rkfilm.core

/**
 * 3D LUT u formatu Adobe/Resolve `.cube`.
 * Podaci su poredani tako da se R mijenja najbrže, zatim G, pa B (standard za .cube).
 * Ulaz i izlaz su sRGB vrijednosti 0..1.
 */
class CubeLut(val size: Int, val data: FloatArray) {

    init {
        require(size >= 2) { "LUT size must be >= 2" }
        require(data.size == size * size * size * 3) { "LUT data has wrong length" }
    }

    private val maxIndex = (size - 1).toFloat()

    /** Trilinearna interpolacija (isto kao linearno filtriranje 3D teksture na GPU-u). */
    fun lookup(r: Float, g: Float, b: Float, out: FloatArray) {
        val fr = clamp01(r) * maxIndex
        val fg = clamp01(g) * maxIndex
        val fb = clamp01(b) * maxIndex
        val r0 = minOf(fr.toInt(), size - 2)
        val g0 = minOf(fg.toInt(), size - 2)
        val b0 = minOf(fb.toInt(), size - 2)
        val dr = fr - r0
        val dg = fg - g0
        val db = fb - b0

        val s = size
        val i000 = ((b0 * s + g0) * s + r0) * 3
        val i100 = i000 + 3
        val i010 = i000 + s * 3
        val i110 = i010 + 3
        val i001 = i000 + s * s * 3
        val i101 = i001 + 3
        val i011 = i001 + s * 3
        val i111 = i011 + 3
        val d = data
        for (c in 0 until 3) {
            val c00 = d[i000 + c] + (d[i100 + c] - d[i000 + c]) * dr
            val c10 = d[i010 + c] + (d[i110 + c] - d[i010 + c]) * dr
            val c01 = d[i001 + c] + (d[i101 + c] - d[i001 + c]) * dr
            val c11 = d[i011 + c] + (d[i111 + c] - d[i011 + c]) * dr
            val c0 = c00 + (c10 - c00) * dg
            val c1 = c01 + (c11 - c01) * dg
            out[c] = c0 + (c1 - c0) * db
        }
    }

    /** RGBA8 podaci za upload kao GL 3D tekstura (x = R, y = G, z = B). */
    fun toRgba8(): ByteArray {
        val n = size * size * size
        val out = ByteArray(n * 4)
        for (i in 0 until n) {
            out[i * 4] = to8(data[i * 3])
            out[i * 4 + 1] = to8(data[i * 3 + 1])
            out[i * 4 + 2] = to8(data[i * 3 + 2])
            out[i * 4 + 3] = 0xFF.toByte()
        }
        return out
    }

    companion object {
        fun identity(size: Int = 17): CubeLut {
            val data = FloatArray(size * size * size * 3)
            var i = 0
            for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                data[i++] = r / (size - 1f)
                data[i++] = g / (size - 1f)
                data[i++] = b / (size - 1f)
            }
            return CubeLut(size, data)
        }

        fun parse(text: String): CubeLut {
            var size = -1
            var domainMin = floatArrayOf(0f, 0f, 0f)
            var domainMax = floatArrayOf(1f, 1f, 1f)
            val values = ArrayList<Float>()
            for (rawLine in text.lineSequence()) {
                val line = rawLine.substringBefore('#').trim()
                if (line.isEmpty()) continue
                val first = line[0]
                if (first.isLetter()) {
                    val parts = line.split(Regex("\\s+"))
                    when (parts[0].uppercase()) {
                        "LUT_3D_SIZE" -> size = parts[1].toInt()
                        "DOMAIN_MIN" -> domainMin = floatArrayOf(parts[1].toFloat(), parts[2].toFloat(), parts[3].toFloat())
                        "DOMAIN_MAX" -> domainMax = floatArrayOf(parts[1].toFloat(), parts[2].toFloat(), parts[3].toFloat())
                        "LUT_1D_SIZE" -> throw IllegalArgumentException("1D LUT is not supported")
                        else -> Unit // TITLE, LUT_3D_INPUT_RANGE...
                    }
                    continue
                }
                val parts = line.split(Regex("\\s+"))
                if (parts.size < 3) continue
                values.add(parts[0].toFloat())
                values.add(parts[1].toFloat())
                values.add(parts[2].toFloat())
            }
            require(size > 0) { "LUT_3D_SIZE missing" }
            require(values.size == size * size * size * 3) {
                "Expected ${size * size * size} entries, got ${values.size / 3}"
            }
            require(domainMin.all { it == 0f } && domainMax.all { it == 1f }) {
                "Only DOMAIN 0..1 is supported"
            }
            return CubeLut(size, values.toFloatArray())
        }

        private fun to8(v: Float): Byte = (clamp01(v) * 255f + 0.5f).toInt().toByte()
    }
}

internal fun clamp01(v: Float): Float = if (v < 0f) 0f else if (v > 1f) 1f else v
