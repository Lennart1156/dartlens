package dev.dartlens.app

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Voice caller for scores, busts, checkouts and game shots. Uses the phone's built-in
 * text-to-speech engine. Does nothing when the voice caller setting is off or no engine is ready.
 */
class VoiceCaller(private val context: Context) {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null

    @Synchronized
    private fun engine(): TextToSpeech? {
        if (tts != null) return tts
        return try {
            TextToSpeech(context.applicationContext) { status ->
                synchronized(this) {
                    if (status == TextToSpeech.SUCCESS) {
                        val e = tts
                        try {
                            e?.language = Locale.UK
                            e?.setSpeechRate(0.95f)
                            e?.setPitch(1.0f)
                        } catch (_: Exception) {
                        }
                        ready = true
                        val p = pending
                        pending = null
                        if (p != null) {
                            try { e?.speak(p, TextToSpeech.QUEUE_ADD, null, "dartlens-voice") } catch (_: Exception) { }
                        }
                    }
                }
            }.also { tts = it }
        } catch (_: Exception) {
            null
        }
    }

    /** Say one line. Lines queue up so the score and the checkout are both heard. */
    fun speak(text: String) {
        if (text.isBlank()) return
        synchronized(this) {
            val e = engine() ?: return
            if (!ready) {
                pending = text
                return
            }
            try {
                e.speak(text, TextToSpeech.QUEUE_ADD, null, "dartlens-voice")
            } catch (_: Exception) {
            }
        }
    }

    @Synchronized
    fun release() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        ready = false
        pending = null
    }
}
