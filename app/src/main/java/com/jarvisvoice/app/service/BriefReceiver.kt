package com.jarvisvoice.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvisvoice.app.device.ExtraTools
import com.jarvisvoice.app.security.SecureKeyStore
import com.jarvisvoice.app.util.JarvisLog

/**
 * منبه ملخص الصبح. بيتشغّل من AlarmManager.setAlarmClock.
 *
 * - أول حاجة بيجدول منبه بكرة (عشان الملخص يفضل يومي حتى لو حاجة فشلت بعد كده).
 * - لو الوضع أونلاين وفيه مفتاح Gemini: بيشغّل VoiceService بجملة بداية، وجارفيس
 *   بينادي أداة morning_brief ويقرا الملخص بصوته.
 * - غير كده (أوفلاين أو من غير مفتاح): بيعرض الملخص إشعار نصي.
 */
class BriefReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BriefReceiver"
        private const val CHANNEL_ID = "jarvis_brief"
        private const val NOTIFICATION_ID = 7403
        const val BRIEF_PROMPT = "اديني ملخص الصبح بتاعي"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ExtraTools.ACTION_BRIEF) return
        val app = context.applicationContext
        ExtraTools.arm(app)
        val pending = goAsync()
        Thread {
            try {
                val prefs = app.getSharedPreferences(VoiceService.PREFS_NAME, Context.MODE_PRIVATE)
                val mode = prefs.getString(VoiceService.KEY_ENGINE_MODE, "offline") ?: "offline"
                val hasKey = !SecureKeyStore(app).getApiKey().isNullOrEmpty()
                if (mode != "offline" && hasKey) {
                    val start = Intent(app, VoiceService::class.java)
                        .setAction(VoiceService.ACTION_START)
                        .putExtra("initialText", BRIEF_PROMPT)
                    ContextCompat.startForegroundService(app, start)
                } else {
                    postNotification(app, ExtraTools.morningBriefSpoken(app))
                }
            } catch (e: Exception) {
                JarvisLog.e(TAG, "morning brief failed", e)
            } finally {
                pending.finish()
            }
        }.start()
    }

    private fun postNotification(context: Context, text: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "ملخص الصبح", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        val body = text
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("ملخص الصبح")
            .setContentText(body.take(80))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID, notification)
    }
}
