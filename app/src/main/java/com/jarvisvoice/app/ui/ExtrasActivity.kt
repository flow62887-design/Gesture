package com.jarvisvoice.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.jarvisvoice.app.device.ExtraTools
import com.jarvisvoice.app.security.SecureKeyStore
import com.jarvisvoice.app.service.JarvisNotificationListener

/**
 * شاشة «جارفيس – البيت الذكي»: إعدادات الميزات الجديدة من غير ما نلمس شاشة الإعدادات الأصلية.
 *  - رابط Home Assistant والتوكن (بيتخزنوا مشفّرين).
 *  - إذن التقويم (لملخص الصبح) وإذن الكاميرا (لأداة look_camera).
 * مبنية بـViews عادية بالكود، من غير layout ولا اعتماد جديد.
 */
class ExtrasActivity : Activity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = SecureKeyStore(applicationContext)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun label(text: String) = TextView(this).apply {
            this.text = text
            textSize = 16f
            gravity = Gravity.START
        }

        root.addView(label("البيت الذكي (Home Assistant)").apply { textSize = 20f })
        root.addView(label("رابط Home Assistant (https:// أو اسم محلي زي http://homeassistant.local:8123)"))
        val url = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(store.getString(ExtraTools.KEY_HA_URL).orEmpty())
        }
        root.addView(url)
        root.addView(label("Long-lived access token"))
        val token = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            // التوكن ما بيتعرضش تاني بعد الحفظ.
            hint = if (store.getString(ExtraTools.KEY_HA_TOKEN).isNullOrEmpty()) "" else "محفوظ (اكتبي توكن جديد عشان تغيّريه)"
        }
        root.addView(token)

        status = label("")
        root.addView(Button(this).apply {
            text = "حفظ"
            setOnClickListener {
                val u = url.text.toString().trim()
                val t = token.text.toString().trim()
                if (u.isNotEmpty() && !u.startsWith("http://") && !u.startsWith("https://")) {
                    status.text = "الرابط لازم يبدأ بـhttp أو https"
                    return@setOnClickListener
                }
                store.putString(ExtraTools.KEY_HA_URL, u)
                if (t.isNotEmpty()) store.putString(ExtraTools.KEY_HA_TOKEN, t)
                token.setText("")
                status.text = "اتحفظ"
            }
        })

        root.addView(label("الأذونات").apply { textSize = 20f; setPadding(0, pad, 0, 0) })
        root.addView(Button(this).apply {
            text = "السماح بالتقويم (لملخص الصبح)"
            setOnClickListener { requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 1) }
        })
        root.addView(Button(this).apply {
            text = "السماح بالكاميرا (لأداة الرؤية)"
            setOnClickListener { requestPermissions(arrayOf(Manifest.permission.CAMERA), 2) }
        })
        // --- التنبيهات الاستباقية ---
        val prefs = getSharedPreferences(ExtraTools.PREFS, MODE_PRIVATE)
        root.addView(label("التنبيهات الاستباقية").apply { textSize = 20f; setPadding(0, pad, 0, 0) })
        root.addView(
            android.widget.Switch(this).apply {
                text = "جارفيس يبلغني بصوته (رسائل، إيميل، تقويم، مكالمات فايتة)"
                isChecked = prefs.getBoolean(JarvisNotificationListener.PREF_ENABLED, false)
                setOnCheckedChangeListener { _, on ->
                    prefs.edit().putBoolean(JarvisNotificationListener.PREF_ENABLED, on).apply()
                    status.text = if (on && !listenerEnabled()) {
                        "لازم تفعّلي إذن الوصول للإشعارات من الزر اللي تحت"
                    } else {
                        ""
                    }
                }
            },
        )
        root.addView(Button(this).apply {
            text = "فتح إذن الوصول للإشعارات"
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        })
        root.addView(label("ساعات الهدوء (جارفيس مش بيتكلم فيها): من ساعة / إلى ساعة (٠–٢٣)"))
        val quietFrom = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt(JarvisNotificationListener.PREF_QUIET_START, 23).toString())
        }
        val quietTo = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt(JarvisNotificationListener.PREF_QUIET_END, 7).toString())
        }
        root.addView(quietFrom)
        root.addView(quietTo)
        root.addView(Button(this).apply {
            text = "حفظ ساعات الهدوء"
            setOnClickListener {
                val a = quietFrom.text.toString().toIntOrNull()
                val b = quietTo.text.toString().toIntOrNull()
                if (a == null || b == null || a !in 0..23 || b !in 0..23) {
                    status.text = "الساعات لازم تكون من ٠ لـ٢٣"
                } else {
                    prefs.edit()
                        .putInt(JarvisNotificationListener.PREF_QUIET_START, a)
                        .putInt(JarvisNotificationListener.PREF_QUIET_END, b)
                        .apply()
                    status.text = "اتحفظت ساعات الهدوء"
                }
            }
        })

        root.addView(status)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun listenerEnabled(): Boolean =
        androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        status.text = if (ok) "الإذن اتمنح" else "الإذن اترفض"
    }
}
