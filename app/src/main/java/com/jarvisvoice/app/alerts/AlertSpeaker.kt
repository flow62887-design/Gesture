package com.jarvisvoice.app.alerts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.jarvisvoice.app.util.JarvisLog
import java.util.Locale

/**
 * نطق التنبيهات بالعربي عن طريق TextToSpeech بتاع أندرويد (من غير جلسة Gemini ولا نت).
 * محتاج صوت عربي منزّل (Google TTS). لو مش موجود، بيسجّل ده وما بينطقش حاجة.
 */
object AlertSpeaker {
    private const val TAG = "AlertSpeaker"

    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var ready = false

    @Volatile
    var unavailable = false
        private set
    private val pending = ArrayList<String>()
    private var appContext: Context? = null
    private var focusRequest: AudioFocusRequest? = null

    fun speak(context: Context, text: String) {
        synchronized(lock) {
            if (unavailable) return
            appContext = context.applicationContext
            val engine = tts
            if (engine != null && ready) {
                say(engine, text)
                return
            }
            pending.add(text)
            if (engine == null) init(context.applicationContext)
        }
    }

    private fun init(app: Context) {
        tts = TextToSpeech(app) { status ->
            synchronized(lock) {
                val engine = tts
                if (status != TextToSpeech.SUCCESS || engine == null) {
                    JarvisLog.w(TAG, "TextToSpeech init failed")
                    fail()
                    return@synchronized
                }
                var result = engine.setLanguage(Locale("ar", "EG"))
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    result = engine.setLanguage(Locale("ar"))
                }
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    JarvisLog.w(TAG, "no Arabic TTS voice installed")
                    fail()
                    return@synchronized
                }
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) = releaseFocus()

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) = releaseFocus()
                })
                ready = true
                val queued = ArrayList(pending)
                pending.clear()
                for (item in queued) say(engine, item)
            }
        }
    }

    private fun fail() {
        unavailable = true
        pending.clear()
        try {
            tts?.shutdown()
        } catch (e: Exception) {
            JarvisLog.w(TAG, "tts shutdown failed", e)
        }
        tts = null
        ready = false
    }

    private fun say(engine: TextToSpeech, text: String) {
        requestFocus()
        engine.speak(text, TextToSpeech.QUEUE_ADD, null, "alert-" + System.nanoTime())
    }

    private fun requestFocus() {
        try {
            val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .build()
            focusRequest = request
            am.requestAudioFocus(request)
        } catch (e: Exception) {
            JarvisLog.w(TAG, "audio focus request failed", e)
        }
    }

    private fun releaseFocus() {
        try {
            val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val request = focusRequest ?: return
            am.abandonAudioFocusRequest(request)
            focusRequest = null
        } catch (e: Exception) {
            JarvisLog.w(TAG, "audio focus release failed", e)
        }
    }
}
