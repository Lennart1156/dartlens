package dev.dartlens.app

import android.media.AudioManager
import android.media.ToneGenerator

/** Short built-in feedback tones. Respects the sound setting. No audio files are bundled. */
enum class SoundCue { DART, CONFIRMED, BUST, CHECKOUT, LEG, MATCH }

class SoundEffects(private val settings: AppSettings) {
    private var tone: ToneGenerator? = null

    @Synchronized
    private fun generator(): ToneGenerator? {
        if (tone != null) return tone
        return try {
            ToneGenerator(AudioManager.STREAM_MUSIC, 70).also { tone = it }
        } catch (e: Exception) {
            null
        }
    }

    fun play(cue: SoundCue) {
        if (!settings.soundEnabled) return
        try {
            generator()?.startTone(toneFor(cue), 110)
        } catch (_: Exception) {
        }
    }

    private fun toneFor(cue: SoundCue): Int = when (cue) {
        SoundCue.DART -> ToneGenerator.TONE_PROP_BEEP
        SoundCue.CONFIRMED -> ToneGenerator.TONE_PROP_ACK
        SoundCue.BUST -> ToneGenerator.TONE_SUP_ERROR
        SoundCue.CHECKOUT -> ToneGenerator.TONE_PROP_BEEP2
        SoundCue.LEG -> ToneGenerator.TONE_PROP_PROMPT
        SoundCue.MATCH -> ToneGenerator.TONE_CDMA_PIP
    }

    @Synchronized
    fun release() {
        try {
            tone?.release()
        } catch (_: Exception) {
        }
        tone = null
    }
}
