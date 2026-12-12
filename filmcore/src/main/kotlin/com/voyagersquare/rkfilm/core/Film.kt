package com.voyagersquare.rkfilm.core

/** Profil filma zajedno s učitanim LUT-om. */
class Film(val profile: FilmProfile, val lut: CubeLut) {
    val id: String get() = profile.id
    val name: String get() = profile.name

    fun newProcessor(): FilmProcessor = FilmProcessor(profile, lut)

    companion object {
        /** @param readFile čita datoteku iz mape filma po imenu (npr. "profile.json"). */
        fun load(readFile: (String) -> String): Film {
            val profile = FilmProfile.parse(readFile("profile.json"))
            val lut = CubeLut.parse(readFile(profile.lut))
            return Film(profile, lut)
        }
    }
}
