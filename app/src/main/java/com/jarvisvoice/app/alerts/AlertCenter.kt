package com.jarvisvoice.app.alerts

import android.app.Notification
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.service.notification.StatusBarNotification
import com.jarvisvoice.app.util.JarvisLog
import java.util.Calendar

/**
 * مخ التنبيهات الاستباقية. بيقرر إيه اللي يتقال، ومتى، وإيه اللي ما يتقالش أبدًا.
 *
 * قواعد الخصوصية (مقصودة):
 *  - بينطق اسم المرسل والتطبيق بس، مش محتوى الرسالة. المحتوى بيتقرا لما بوب يطلبه.
 *  - ولو الرسالة شكلها كود تحقق أو رقم سري أو رقم كارت، ما بتتقراش بصوت عالي أبدًا.
 *  - التطبيقات المسموحة بتتحدد من شاشة جارفيس – البيت الذكي، والباقي بيتتجاهل.
 *  - آخر تنبيه بيتحفظ في الذاكرة بس (مش على القرص) وبيختفي لما العملية تقف.
 */
object AlertCenter {
    private const val TAG = "AlertCenter"

    const val PREFS = "jarvis"
    const val KEY_ENABLED = "alertsEnabled"
    const val KEY_QUIET = "alertsQuiet"
    const val KEY_HEADSET_ONLY = "alertsHeadsetOnly"
    const val KEY_APPS = "alertsApps"

    /** package -> الاسم بالعربي. */
    val KNOWN_APPS: Map<String, String> = linkedMapOf(
        "com.whatsapp" to "واتساب",
        "com.whatsapp.w4b" to "واتساب بيزنس",
        "org.telegram.messenger" to "تليجرام",
        "com.facebook.orca" to "ماسنجر",
        "com.google.android.apps.messaging" to "رسايل جوجل",
        "com.samsung.android.messaging" to "رسايل سامسونج",
        "com.google.android.calendar" to "التقويم",
        "com.google.android.dialer" to "الهاتف (جوجل)",
        "com.samsung.android.dialer" to "الهاتف (سامسونج)",
        "com.android.dialer" to "الهاتف",
    )

    val DEFAULT_APPS: Set<String> = setOf(
        "com.whatsapp",
        "org.telegram.messenger",
        "com.google.android.apps.messaging",
        "com.google.android.calendar",
        "com.google.android.dialer",
    )

    private val CALENDAR = "com.google.android.calendar"
    private val DIALERS = setOf("com.google.android.dialer", "com.samsung.android.dialer", "com.android.dialer")

    class Alert(val appName: String, val sender: String, val text: String, val at: Long)

    @Volatile
    private var last: Alert? = null
    private var lastKey: String = ""
    private var lastKeyAt: Long = 0L
    private var lastSpokenAt: Long = 0L
    private var lastBatteryAt: Long = 0L

    // ------------------------------------------------------------------ إعدادات

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun hasListenerAccess(context: Context): Boolean {
        val enabled = android.provider.Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners",
        ).orEmpty()
        return enabled.split(':').any { it.startsWith(context.packageName + "/") }
    }

    // ------------------------------------------------------------------ إشعار جديد

    fun onPosted(context: Context, sbn: StatusBarNotification) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ENABLED, false)) return
        val pkg = sbn.packageName ?: return
        if (pkg == context.packageName) return
        val allowed = prefs.getStringSet(KEY_APPS, DEFAULT_APPS) ?: DEFAULT_APPS
        if (pkg !in allowed) return

        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return

        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        val appName = KNOWN_APPS[pkg] ?: pkg
        val isMissedCall = pkg in DIALERS && (
            n.category == "missed_call" || text.contains("فائت") || text.contains("فايت") ||
                text.contains("missed", ignoreCase = true)
            )
        // الهاتف: مكالمات فايتة بس. باقي إشعارات الهاتف بنتجاهلها.
        if (pkg in DIALERS && !isMissedCall) return

        val now = System.currentTimeMillis()
        synchronized(this) {
            val key = pkg + "|" + title + "|" + text.take(40)
            if (key == lastKey && now - lastKeyAt < 30_000L) return
            lastKey = key
            lastKeyAt = now
        }
        // بنحفظ التنبيه حتى لو مش هننطقه (بالليل أو من غير سماعة)، عشان «اقرا الرسالة» تشتغل بعدين.
        val sender = if (title.isEmpty() || title == appName) "" else title
        last = Alert(appName, sender, text, now)

        val phrase = when {
            pkg == CALENDAR -> "تنبيه من التقويم: " + (title.ifEmpty { text }).take(80)
            isMissedCall -> if (sender.isNotEmpty()) "فاتتك مكالمة من $sender" else "فاتتك مكالمة"
            sender.isNotEmpty() -> "وصلتك رسالة من $sender على $appName"
            else -> "وصلتك رسالة على $appName"
        }
        announce(context, phrase)
    }

    /** بيقول جملة بصوت عالي لو الظروف تسمح (مش بالليل، مش في مكالمة، مش بتتكرر بسرعة). */
    fun announce(context: Context, phrase: String) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!prefs.getBoolean(KEY_ENABLED, false)) return
            if (prefs.getBoolean(KEY_QUIET, true)) {
                val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                if (hour >= 23 || hour < 7) return
            }
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (audio.mode != AudioManager.MODE_NORMAL) return // في مكالمة
            if (prefs.getBoolean(KEY_HEADSET_ONLY, false) && !headsetConnected(audio)) return
            val now = System.currentTimeMillis()
            synchronized(this) {
                if (now - lastSpokenAt < 8_000L) return
                lastSpokenAt = now
            }
            AlertSpeaker.speak(context, phrase)
        } catch (e: Exception) {
            JarvisLog.w(TAG, "announce failed", e)
        }
    }

    private fun headsetConnected(audio: AudioManager): Boolean {
        val devices = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return devices.any {
            when (it.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                -> true
                else -> false
            }
        }
    }

    // ------------------------------------------------------------------ بطارية

    fun onBatteryLow(context: Context) {
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (now - lastBatteryAt < 30 * 60_000L) return
            lastBatteryAt = now
        }
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val phrase = if (pct in 0..100) "البطارية $pct في المية يا فندم، يُفضّل تشحن" else "البطارية قربت تخلص يا فندم"
        announce(context, phrase)
    }

    // ------------------------------------------------------------------ قراءة آخر تنبيه (بطلب بوب)

    private val secretWords = Regex(
        "(otp|code|verification|password|passcode|pin|cvv|كود|رمز|كلمة السر|كلمه السر|تحقق|التحقق)",
        RegexOption.IGNORE_CASE,
    )
    private val shortNumber = Regex("\\d{4,8}")
    private val longNumber = Regex("\\d{12,19}")

    /** شكل الرسالة كود تحقق أو رقم سري أو رقم كارت؟ (مش هنقراها بصوت عالي). */
    fun looksSecret(text: String): Boolean {
        val digits = text.replace(Regex("[\\s-]"), "")
        if (longNumber.containsMatchIn(digits)) return true
        return secretWords.containsMatchIn(text) && shortNumber.containsMatchIn(text)
    }

    fun readLast(): String {
        val alert = last ?: return "مفيش تنبيه أخير أقراه"
        if (System.currentTimeMillis() - alert.at > 2 * 60 * 60_000L) return "التنبيه الأخير قديم أوي، أكتر من ساعتين"
        if (alert.text.isEmpty()) return "التنبيه الأخير من ${alert.appName} ومفيهوش نص أقراه"
        if (looksSecret(alert.text)) {
            return "الرسالة الأخيرة من ${alert.appName} شكلها فيها كود أو رقم سري، فمش هقراها بصوت عالي. افتحيها بنفسك."
        }
        val who = if (alert.sender.isNotEmpty()) alert.sender else alert.appName
        return who + " بيقول: " + alert.text.take(300)
    }

    // ------------------------------------------------------------------ أداة proactive_alerts

    fun toolReply(context: Context, enable: Boolean): String {
        setEnabled(context, enable)
        if (!enable) return "تمام، وقفت التنبيهات الاستباقية"
        return if (hasListenerAccess(context)) {
            "تمام، فعّلت التنبيهات الاستباقية. هقولك اسم اللي بعت، وقولي «اقرا الرسالة» لو عايزة تسمعيها."
        } else {
            "فعّلتها، بس لسه محتاج إذن «الوصول للإشعارات». افتحي «جارفيس – البيت الذكي» واضغطي زر الإذن."
        }
    }
}
