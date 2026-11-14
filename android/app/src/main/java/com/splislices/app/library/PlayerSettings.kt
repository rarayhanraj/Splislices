package com.splislices.app.library

import com.splislices.app.audio.LoopRange
import com.splislices.app.audio.StemState
import org.json.JSONObject

internal data class PlayerSettings(
    val capo: Int = 0,
    val tempoStep: Int? = null,
    val transpose: Int = 0,
    val loop: LoopRange? = null,
    val stems: Map<String, StemState> = emptyMap(),
    val gridStartBeat: Int? = 0,
    val tempoFactor: Float? = null,
    val defaultStemVolume: Float = 1f,
) {
    fun playbackTempo(sourceBpm: Double?, isOriginalVersion: Boolean): Float =
        tempoFactor ?: if (isOriginalVersion && tempoStep != null) tempoFactorForStep(tempoStep, sourceBpm) else 1f

    fun encode(): String = JSONObject().apply {
        put("capo", capo)
        put("tempoStep", tempoStep)
        put("tempoFactor", tempoFactor?.toDouble())
        put("transpose", transpose)
        put("defaultStemVolume", defaultStemVolume.toDouble())
        put("gridStartBeat", gridStartBeat ?: -1)
        loop?.let {
            put("loopStart", it.start)
            put("loopEnd", it.end)
        }
        put("stems", JSONObject().apply {
            stems.forEach { (id, stem) ->
                put(id, JSONObject().put("volume", stem.volume.toDouble()).put("muted", stem.isMuted))
            }
        })
    }.toString()

    companion object {
        fun decode(value: String?): PlayerSettings {
            if (value == null) return PlayerSettings()
            val json = JSONObject(value)
            val stems = json.getJSONObject("stems")
            return PlayerSettings(
                capo = json.optInt("capo").coerceIn(-6, 11),
                tempoStep = if (json.isNull("tempoStep")) null else json.getInt("tempoStep"),
                tempoFactor = json.optDouble("tempoFactor").takeIf { it.isFinite() && it in .5..1.5 }?.toFloat(),
                defaultStemVolume = json.optDouble("defaultStemVolume", 1.0)
                    .takeIf { it.isFinite() && it in 0.0..1.0 }?.toFloat() ?: 1f,
                transpose = json.optInt("transpose").coerceIn(-6, 6),
                gridStartBeat = json.optInt("gridStartBeat").takeUnless { it == -1 }?.coerceIn(0, 3),
                loop = if (json.has("loopStart")) LoopRange(json.getDouble("loopStart"), json.getDouble("loopEnd")) else null,
                stems = stems.keys().asSequence().associateWith { id ->
                    val stem = stems.getJSONObject(id)
                    StemState(id, id, stem.getDouble("volume").toFloat().coerceIn(0f, 1f), stem.getBoolean("muted"))
                }
            )
        }
    }
}

internal fun tempoFactorForStep(step: Int, sourceBpm: Double?): Float {
    val base = sourceBpm?.takeIf { it.isFinite() && it > 0 } ?: 100.0
    return if (step == Math.round(base).toInt()) 1f else (step / base).toFloat().coerceIn(.5f, 1.5f)
}

internal data class ChordPreferences(val flat: Boolean = false, val detail: Boolean = false)
