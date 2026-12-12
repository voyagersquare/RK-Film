package com.voyagersquare.rkfilm.film

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.voyagersquare.rkfilm.core.Film
import com.voyagersquare.rkfilm.core.FilmProcessor
import com.voyagersquare.rkfilm.core.FilmProfile
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Učitavanje filmova iz assets/films/<id>/. */
object FilmLibrary {
    fun load(context: Context): List<Film> {
        val dirs = context.assets.list("films") ?: return emptyList()
        return dirs.mapNotNull { dir ->
            runCatching {
                Film.load { name -> context.assets.open("films/$dir/$name").bufferedReader().use { it.readText() } }
            }.onFailure { Log.e("FilmLibrary", "Ne mogu učitati film $dir", it) }.getOrNull()
        }.sortedWith(compareBy({ it.profile.order }, { it.profile.name }))
    }
}

class SavedPhoto(val uri: Uri, val thumbnail: Bitmap)

/** Razvijanje: dekodiranje -> film -> spremanje u galeriju (Pictures/RK Film). */
object PhotoPipeline {
    private const val TAG = "PhotoPipeline"
    private const val MAX_PIXELS = 26_000_000L
    private const val ALBUM = "Pictures/RK Film"

    /** @param cropRatio omjer duže i kraće stranice (npr. 1.5 za 3:2); null = bez izrezivanja */
    fun processJpeg(
        context: Context, jpeg: ByteArray, film: Film, profile: FilmProfile, saveOriginal: Boolean,
        cropRatio: Float? = null,
    ): SavedPhoto {
        val stamp = timestamp()
        if (saveOriginal) {
            runCatching { saveBytes(context, jpeg, "RKFILM_${stamp}_original.jpg", "$ALBUM/Original") }
                .onFailure { Log.w(TAG, "original", it) }
        }
        val bitmap = decode(ImageDecoder.createSource(ByteBuffer.wrap(jpeg)))
        return develop(context, bitmap, film, profile, "RKFILM_${stamp}_${film.id}.jpg", cropRatio) {
            ExifInterface(ByteArrayInputStream(jpeg))
        }
    }

    fun processUri(context: Context, uri: Uri, film: Film, profile: FilmProfile): SavedPhoto {
        val bitmap = decode(ImageDecoder.createSource(context.contentResolver, uri))
        return develop(context, bitmap, film, profile, "RKFILM_${timestamp()}_${film.id}.jpg", null) {
            context.contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
        }
    }

    private fun develop(
        context: Context, source: Bitmap, film: Film, profile: FilmProfile, name: String, cropRatio: Float?,
        exifSource: () -> ExifInterface?,
    ): SavedPhoto {
        // Izrezivanje na zadani omjer (centralno): skraćuje se kraća stranica,
        // pa uspravna fotografija postaje 2:3, a položena 3:2.
        val sw = source.width
        val sh = source.height
        var w = sw
        var h = sh
        if (cropRatio != null) {
            val long = maxOf(sw, sh)
            val short = minOf(sw, sh)
            val targetShort = (long / cropRatio).roundToInt()
            if (targetShort < short) {
                if (sw >= sh) h = targetShort else w = targetShort
            } else {
                val targetLong = (short * cropRatio).roundToInt()
                if (targetLong < long) {
                    if (sw >= sh) w = targetLong else h = targetLong
                }
            }
        }
        val x0 = (sw - w) / 2
        val y0 = (sh - h) / 2

        var pixels: IntArray? = IntArray(w * h)
        source.getPixels(pixels!!, 0, w, x0, y0, w, h)
        val bitmap = if (w == sw && h == sh) {
            source
        } else {
            source.recycle()
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        FilmProcessor(profile, film.lut).process(pixels, w, h)
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        @Suppress("UNUSED_VALUE")
        pixels = null

        val uri = saveBitmap(context, bitmap, name) { exif ->
            runCatching { exifSource()?.let { copyExif(it, exif) } }.onFailure { Log.w(TAG, "exif", it) }
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "RK Film")
            exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, "${film.name} (ISO ${film.profile.iso})")
        }
        val tw = 240
        val thumb = Bitmap.createScaledBitmap(bitmap, tw, maxOf(1, tw * h / w), true)
        bitmap.recycle()
        return SavedPhoto(uri, thumb)
    }

    private fun decode(source: ImageDecoder.Source): Bitmap {
        val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val px = info.size.width.toLong() * info.size.height
            if (px > MAX_PIXELS) {
                val s = sqrt(MAX_PIXELS.toDouble() / px)
                decoder.setTargetSize((info.size.width * s).toInt(), (info.size.height * s).toInt())
            }
        }
        // Ultra HDR "gain map" bi vratio originalne boje na HDR zaslonima – uklanjamo ga.
        if (Build.VERSION.SDK_INT >= 34 && bmp.hasGainmap()) bmp.gainmap = null
        return if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true).also { bmp.recycle() }
    }

    private fun saveBitmap(context: Context, bitmap: Bitmap, name: String, exif: (ExifInterface) -> Unit): Uri {
        val resolver = context.contentResolver
        val uri = insertPending(context, name, ALBUM)
        try {
            resolver.openOutputStream(uri)!!.use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) { "JPEG compress failed" }
            }
            runCatching {
                resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                    val e = ExifInterface(pfd.fileDescriptor)
                    exif(e)
                    e.saveAttributes()
                }
            }.onFailure { Log.w(TAG, "exif write", it) }
            publish(context, uri)
            return uri
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
    }

    private fun saveBytes(context: Context, bytes: ByteArray, name: String, album: String): Uri {
        val uri = insertPending(context, name, album)
        context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
        publish(context, uri)
        return uri
    }

    private fun insertPending(context: Context, name: String, album: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, album)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        return context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore insert failed")
    }

    private fun publish(context: Context, uri: Uri) {
        val values = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        context.contentResolver.update(uri, values, null, null)
    }

    private val EXIF_TAGS = listOf(
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
        ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_FLASH,
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
    )

    private fun copyExif(src: ExifInterface, dst: ExifInterface) {
        for (tag in EXIF_TAGS) src.getAttribute(tag)?.let { dst.setAttribute(tag, it) }
        if (src.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) == null) {
            val now = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date())
            dst.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, now)
        }
    }

    private fun timestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
}
