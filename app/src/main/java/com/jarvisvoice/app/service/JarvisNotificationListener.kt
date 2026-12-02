package com.jarvisvoice.app.service

import android.app.Notification
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import com.jarvisvoice.app.device.ExtraTools
import com.jarvisvoice.app.util.JarvisLog
import java.util.Calendar
import java.util.Locale

/**
 * تنبيهات جارفيس الاستباقية: بيسمع إشعارات الموبايل وبيبلغك بصوته من نفسه.
 *
 * - الأنواع: رسالة (واتساب/تليجرام/SMS...)، إيميل، تقويم وتذكير، مكالمة فايتة.
 * - الخصوصية: بيقول اسم المرسل والتطبيق بس. نص الرسالة ما بيتقراش بصوت عالي
 *   إلا لما تطلبي «اقرا الرسالة» (أداة last_notification). والصوت من TTS على الجهاز.
 * - مش بيتكلم لو: الميزة مقفولة، ساعات الهدوء، الشاشة مقفولة، أو فيه مكالمة شغالة.
 * - بيجمّع التنبيهات المتقاربة في جملة واحدة، ومش بيتكلم أكتر من مرة كل ١٥ ثانية.
 *
 * محتاج إذن «الوصول للإشعارات» يدويًا من إعدادات أندرويد (زر في شاشة جارفيس – البيت الذكي).
 * ما اتجربش على جهاز حقيقي.
 */
class JarvisNotificationListener : NotificationListenerService(), TextToSpeech.OnInitListener {

    data class Alert(val app: String, val kind: String, val title: String, val text: String, val at: Long)

    companion object {
        private const val TAG = "NotifListener"
        const val PREF_ENABLED = "alertsEnabled"
        const val PREF_QUIET_START = "alertQuietStart"
        const val PREF_QUIET_END = "alertQuietEnd"

        private val MESSAGING = setOf(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thunderdog.challegram",
            "com.facebook.orca", "com.google.android.apps.messaging", "com.android.mms",
            "com.samsung.android.messaging", "com.viber.voip", "org.signal.messenger",
        )
        private val DIALERS = setOf(
            "com.google.android.dialer", "com.android.server.telecom", "com.samsung.android.incallui",
            "com.android.dialer", "com.samsung.android.dialer",
        )

        @Volatile
        var lastAlert: Alert? = null

        /**
         * وصف آخر تنبيه. افتراضياً اسم المرسل والتطبيق بس — مفيش نص رسالة.
         * المحتوى ما بيرجعش غير لما withContent=true، وده بيحصل بعد تأكيد صريح
         * من بوب في المسارين (أونلاين وأوفلاين).
         */
        fun describeLast(withContent: Boolean = false): String {
            val a = lastAlert ?: return "مفيش تنبيهات جديدة"
            val mins = ((System.currentTimeMillis() - a.at) / 60_000L).toInt()
            val whenText = if (mins <= 0) "من شوية" else "من $mins دقيقة"
            val who = "آخر تنبيه $whenText، على ${a.app}، من ${a.title.ifEmpty { "غير معروف" }}"
            if (!withContent) return "$who. (نص الرسالة مش هيتقرا غير لما تطلب)"
            val body = if (a.text.isNotEmpty()) " المحتوى: ${a.text}" else " مفيش نص ظاهر"
            return "$who.$body"
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val pending = ArrayList<String>()
    private val recent = HashMap<String, Long>()
    private var lastSpokenAt = 0L

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var queuedText: String? = null

    private val flush = Runnable {
        if (pending.isEmpty()) return@Runnable
        val text = if (pending.size == 1) {
            pending[0]
        } else {
            "وصلتك ${pending.size} تنبيهات، آخرها: " + pending[pending.size - 1]
        }
        pending.clear()
        // حماية من الإزعاج: التنبيه اتسجّل في lastAlert حتى لو ما اتنطقش.
        if (System.currentTimeMillis() - lastSpokenAt < 15_000L) return@Runnable
        speak(text)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        try {
            handle(sbn)
        } catch (e: Exception) {
            JarvisLog.w(TAG, "notification handling failed", e)
        }
    }

    private fun handle(sbn: StatusBarNotification) {
        val prefs = getSharedPreferences(ExtraTools.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(PREF_ENABLED, false)) return
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        if (sbn.isOngoing) return
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = (
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString().orEmpty().trim()
        if (title.isEmpty() && text.isEmpty()) return

        val kind = classify(sbn.packageName, n.category, title, text) ?: return

        // تجاهل التكرار (واتساب بيعيد نشر نفس الإشعار كتير).
        val now = System.currentTimeMillis()
        val key = sbn.packageName + "|" + title + "|" + text.hashCode()
        val it = recent.entries.iterator()
        while (it.hasNext()) {
            if (now - it.next().value > 60_000L) it.remove()
        }
        if (recent.containsKey(key)) return
        recent[key] = now

        val appName = appLabel(sbn.packageName)
        lastAlert = Alert(appName, kind, title, text.take(500), now)

        if (!shouldSpeakNow(prefs)) return

        val sentence = when (kind) {
            "message" -> if (title.isEmpty()) "وصلتك رسالة على $appName" else "وصلتك رسالة من ${title.take(40)} على $appName"
            "email" -> if (title.isEmpty()) "وصلك إيميل جديد" else "وصلك إيميل من ${title.take(40)}"
            "event" -> "تنبيه: ${title.take(50)}" + if (text.isNotEmpty()) "، ${text.take(60)}" else ""
            else -> "فاتتك مكالمة، ${title.take(30)} ${text.take(30)}".trim()
        }
        handler.post {
            pending.add(sentence)
            handler.removeCallbacks(flush)
            handler.postDelayed(flush, 2500L)
        }
    }

    private fun classify(pkg: String, category: String?, title: String, text: String): String? {
        if (pkg in DIALERS) {
            val s = (title + " " + text).lowercase(Locale.ROOT)
            val missed = s.contains("missed") || s.contains("فائتة") || s.contains("فايتة") || s.contains("لم يتم الرد")
            return if (missed) "missed_call" else null
        }
        return when (category) {
            Notification.CATEGORY_MESSAGE -> "message"
            Notification.CATEGORY_EMAIL -> "email"
            Notification.CATEGORY_EVENT, Notification.CATEGORY_REMINDER -> "event"
            null -> if (pkg in MESSAGING) "message" else null
            else -> null
        }
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        "تطبيق"
    }

    private fun shouldSpeakNow(prefs: android.content.SharedPreferences): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) return false
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) return false
        val start = prefs.getInt(PREF_QUIET_START, 23)
        val end = prefs.getInt(PREF_QUIET_END, 7)
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val quiet = if (start == end) false else if (start < end) hour in start until end else hour >= start || hour < end
        return !quiet
    }

    private fun speak(text: String) {
        lastSpokenAt = System.currentTimeMillis()
        val engine = tts
        if (ttsReady && engine != null) {
            engine.speak(text, TextToSpeech.QUEUE_ADD, null, "jarvis-alert")
            return
        }
        queuedText = text
        if (engine == null) tts = TextToSpeech(applicationContext, this)
    }

    override fun onInit(status: Int) {
        val engine = tts
        if (status != TextToSpeech.SUCCESS || engine == null) {
            tts = null
            return
        }
        val r = engine.setLanguage(Locale("ar"))
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            JarvisLog.w(TAG, "Arabic TTS voice missing; using the default voice")
        }
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        ttsReady = true
        queuedText?.let {
            engine.speak(it, TextToSpeech.QUEUE_ADD, null, "jarvis-alert")
            queuedText = null
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        tts?.shutdown()
        tts = null
        ttsReady = false
        super.onDestroy()
    }
}
