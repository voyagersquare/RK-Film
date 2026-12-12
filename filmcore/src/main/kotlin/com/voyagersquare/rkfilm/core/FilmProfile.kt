package com.voyagersquare.rkfilm.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Opis jednog filma. Spremljen je kao `profile.json` u mapi filma, uz `lut.cube`.
 *
 * Boje i tonovi filma su u 3D LUT-u (generira ga `tools/filmlab` iz sekcije "look").
 * Ovdje su parametri efekata koji ovise o slici: zrno, halacija, vinjeta, mekoća.
 */
@Serializable
data class FilmProfile(
    val id: String,
    val name: String,
    val type: FilmType = FilmType.COLOR,
    val iso: Int = 400,
    val description: String = "",
    /** Redoslijed u popisu filmova u aplikaciji (manji = prije). */
    val order: Int = 100,
    val lut: String = "lut.cube",
    val grain: GrainParams = GrainParams(),
    val halation: HalationParams = HalationParams(),
    val vignette: VignetteParams = VignetteParams(),
    /** Mekoća (blagi blur) u pikselima pri referentnoj visini slike od 3000 px. 0 = isključeno. */
    val softness: Float = 0f,
) {
    companion object {
        val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        fun parse(text: String): FilmProfile = json.decodeFromString(serializer(), text)
    }
}

@Serializable
enum class FilmType {
    @SerialName("color")
    COLOR,

    @SerialName("bw")
    BW,
}

/**
 * Zrno filma.
 * @param amount jačina (0 = bez zrna, ~0.3 umjereno, ~0.8 jako)
 * @param size veličina zrna u pikselima pri referentnoj visini od 3000 px
 * @param chroma udio obojenog zrna (0 = samo svjetlina, 1 = jako obojeno). Za C/B film se ignorira.
 * @param shadows,midtones,highlights koliko je zrno vidljivo u sjenama / srednjim tonovima / svjetlima
 * @param roughness udio vrlo finog (pikselnog) šuma pomiješanog s glavnim zrnom, 0..1
 */
@Serializable
data class GrainParams(
    val amount: Float = 0.25f,
    val size: Float = 1.5f,
    val chroma: Float = 0.2f,
    val shadows: Float = 0.8f,
    val midtones: Float = 1.0f,
    val highlights: Float = 0.4f,
    val roughness: Float = 0.25f,
)

/**
 * Halacija: crvenkasti sjaj oko jakih izvora svjetla (svjetlo se odbija od podloge filma).
 * @param threshold od koje svjetline (0..1, linearno) svjetlo stvara sjaj
 * @param radius polumjer sjaja kao udio visine slike
 * @param color boja sjaja (linearni RGB)
 */
@Serializable
data class HalationParams(
    val amount: Float = 0f,
    val threshold: Float = 0.75f,
    val radius: Float = 0.01f,
    val color: List<Float> = listOf(1.0f, 0.3f, 0.08f),
)

/**
 * Vinjeta: tamniji rubovi.
 * @param amount 0..1 koliko se kutovi zatamne
 * @param softness 0..1 koliko je prijelaz postepen (1 = počinje od sredine)
 */
@Serializable
data class VignetteParams(
    val amount: Float = 0f,
    val softness: Float = 0.7f,
)
