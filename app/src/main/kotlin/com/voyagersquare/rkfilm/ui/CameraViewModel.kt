package com.voyagersquare.rkfilm.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.voyagersquare.rkfilm.core.Film
import com.voyagersquare.rkfilm.core.FilmProfile
import com.voyagersquare.rkfilm.film.FilmLibrary
import com.voyagersquare.rkfilm.film.PhotoPipeline
import com.voyagersquare.rkfilm.film.SavedPhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Format fotografije (omjer duže i kraće stranice). */
enum class PhotoFormat(val label: String, val ratio: Float) {
    R3_2("3:2", 1.5f),
    R4_3("4:3", 4f / 3f),
}

class CameraViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("rkfilm", Context.MODE_PRIVATE)

    val films: List<Film> = FilmLibrary.load(app)

    var selected by mutableIntStateOf(
        films.indexOfFirst { it.id == prefs.getString("film", null) }.coerceAtLeast(0)
    )
        private set

    /** Jačina zrna u odnosu na profil (1 = kao film). */
    var grainStrength by mutableFloatStateOf(prefs.getFloat("grain", 1f))
        private set
    var showGrid by mutableStateOf(prefs.getBoolean("grid", false))
        private set
    var saveOriginal by mutableStateOf(prefs.getBoolean("original", false))
        private set

    /** 3:2 kao kod 35 mm filma (zadano) ili puni 4:3 senzor. */
    var format by mutableStateOf(
        PhotoFormat.entries.firstOrNull { it.name == prefs.getString("format", null) } ?: PhotoFormat.R3_2
    )
        private set

    var developing by mutableIntStateOf(0)
        private set
    var lastPhoto by mutableStateOf<SavedPhoto?>(null)
        private set

    @OptIn(ExperimentalCoroutinesApi::class)
    private val developDispatcher = Dispatchers.Default.limitedParallelism(1)

    val film: Film? get() = films.getOrNull(selected)

    fun effectiveProfile(f: Film): FilmProfile =
        f.profile.copy(grain = f.profile.grain.copy(amount = f.profile.grain.amount * grainStrength))

    fun select(index: Int) {
        if (index !in films.indices) return
        selected = index
        prefs.edit().putString("film", films[index].id).apply()
    }

    fun updateGrainStrength(v: Float) {
        grainStrength = v
        prefs.edit().putFloat("grain", v).apply()
    }

    fun toggleGrid() {
        showGrid = !showGrid
        prefs.edit().putBoolean("grid", showGrid).apply()
    }

    fun toggleFormat() {
        format = if (format == PhotoFormat.R3_2) PhotoFormat.R4_3 else PhotoFormat.R3_2
        prefs.edit().putString("format", format.name).apply()
    }

    fun toggleSaveOriginal() {
        saveOriginal = !saveOriginal
        prefs.edit().putBoolean("original", saveOriginal).apply()
    }

    fun developCapture(jpeg: ByteArray) {
        val f = film ?: return
        val profile = effectiveProfile(f)
        val keepOriginal = saveOriginal
        val ratio = format.ratio
        develop { PhotoPipeline.processJpeg(getApplication(), jpeg, f, profile, keepOriginal, ratio) }
    }

    fun developImport(uri: Uri) {
        val f = film ?: return
        val profile = effectiveProfile(f)
        develop { PhotoPipeline.processUri(getApplication(), uri, f, profile) }
    }

    private fun develop(block: () -> SavedPhoto) {
        developing++
        viewModelScope.launch(developDispatcher) {
            val result = runCatching(block)
            withContext(Dispatchers.Main) {
                developing--
                result.onSuccess { lastPhoto = it }
                    .onFailure {
                        Log.e("RKFilm", "Razvijanje nije uspjelo", it)
                        val msg = if (it is OutOfMemoryError) "Premalo memorije za ovu fotografiju" else "Greška: ${it.message}"
                        Toast.makeText(getApplication(), msg, Toast.LENGTH_LONG).show()
                    }
            }
        }
    }
}
