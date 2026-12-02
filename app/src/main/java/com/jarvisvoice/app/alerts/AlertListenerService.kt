package com.jarvisvoice.app.alerts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.jarvisvoice.app.util.JarvisLog

/**
 * بيسمع الإشعارات اللي بتوصل الموبايل ويديها لـ[AlertCenter] يقرر.
 * أندرويد بيشغّله بنفسه لما بوب يدّي إذن «الوصول للإشعارات»؛ مفيش حاجة تانية بتشغّله.
 * وهو شغال بيسمع كمان تنبيه البطارية المنخفضة.
 */
class AlertListenerService : NotificationListenerService() {

    private var batteryReceiver: BroadcastReceiver? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        JarvisLog.i(TAG, "notification listener connected")
        registerBattery()
    }

    override fun onListenerDisconnected() {
        unregisterBattery()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        unregisterBattery()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        try {
            AlertCenter.onPosted(applicationContext, sbn)
        } catch (e: Exception) {
            // الإشعار بتاع حد تاني: ما نكسرش الخدمة بسببه، وما نسجّلش محتواه.
            JarvisLog.w(TAG, "alert handling failed", e)
        }
    }

    private fun registerBattery() {
        if (batteryReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent?) {
                if (intent?.action == Intent.ACTION_BATTERY_LOW) {
                    AlertCenter.onBatteryLow(applicationContext)
                }
            }
        }
        try {
            registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_LOW))
            batteryReceiver = receiver
        } catch (e: Exception) {
            JarvisLog.w(TAG, "battery receiver registration failed", e)
        }
    }

    private fun unregisterBattery() {
        val receiver = batteryReceiver ?: return
        batteryReceiver = null
        try {
            unregisterReceiver(receiver)
        } catch (e: Exception) {
            JarvisLog.w(TAG, "battery receiver unregister failed", e)
        }
    }

    private companion object {
        const val TAG = "AlertListener"
    }
}
