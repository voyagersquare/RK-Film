package com.voyagersquare.rkfilm.cli

import com.voyagersquare.rkfilm.core.Film
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.system.exitProcess

/**
 * Primjena filma na fotografiju na računalu – isti kod kao u aplikaciji.
 *
 *   ./gradlew :filmcli:run --args="app/src/main/assets/films/potsdam_kino_100 ulaz.jpg izlaz.jpg"
 */
fun main(args: Array<String>) {
    if (args.size < 3) {
        System.err.println("Upotreba: filmcli <mapa-filma> <ulaz.jpg> <izlaz.jpg> [seed]")
        exitProcess(1)
    }
    val root = System.getProperty("rkfilm.root")?.let(::File)
    fun resolve(p: String): File = File(p).let { if (it.isAbsolute || root == null) it else File(root, p) }

    val filmDir = resolve(args[0])
    val film = Film.load { name -> File(filmDir, name).readText() }
    val src = ImageIO.read(resolve(args[1])) ?: error("Ne mogu pročitati ${args[1]}")
    val w = src.width
    val h = src.height
    val pixels = src.getRGB(0, 0, w, h, null, 0, w)
    val seed = args.getOrNull(3)?.toLong() ?: 1234L

    val t0 = System.nanoTime()
    film.newProcessor().process(pixels, w, h, seed)
    val ms = (System.nanoTime() - t0) / 1_000_000

    val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    out.setRGB(0, 0, w, h, pixels, 0, w)
    val outFile = resolve(args[2])
    outFile.parentFile?.mkdirs()
    if (outFile.extension.lowercase() == "png") {
        ImageIO.write(out, "png", outFile)
    } else {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val param = writer.defaultWriteParam.apply {
            compressionMode = ImageWriteParam.MODE_EXPLICIT
            compressionQuality = 0.95f
        }
        ImageIO.createImageOutputStream(outFile).use { ios ->
            writer.output = ios
            writer.write(null, IIOImage(out, null, null), param)
        }
        writer.dispose()
    }
    println("${film.name}: ${w}x$h obrađeno za $ms ms -> $outFile")
}
