package com.jarvisvoice.app.gesture

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.jarvisvoice.app.service.JarvisAccessibilityService

/**
 * شاشة وضع الإشارات (تجريبي): حالة الأذونات، اختيار الوضع (تمرير أو مؤشر)،
 * تشغيل وإيقاف، ولوحة صغيرة بتقول الموديل شايف إيه دلوقتي (اسم الإشارة + نسبة
 * الثقة) عشان يبان سبب أي مشكلة. عمداً من غير Compose ولا layouts.
 *
 * التنفيذ بيتم عن طريق خدمة الوصول بتاعة جارفيس [JarvisAccessibilityService]:
 * لازم تكون متفعّلة من إعدادات الوصول، ومفتاح «التحكم في الشاشة» في تطبيق
 * جارفيس يكون مفتوح (نفس بوابة الأوامر الصوتية).
 */
class GestureControlActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var live: TextView
    private lateinit var modeLabel: TextView

    private var selectedMode: String = GestureService.MODE_SWIPE

    private val uiHandler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            updateLive()
            uiHandler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

        root.addView(label("وضع الإشارات (تجريبي)").apply { textSize = 22f })
        root.addView(label("كاميرا أمامية بتقرأ إشارات إيدك على الجهاز نفسه، والتنفيذ بيتم عن طريق خدمة الوصول بتاعة جارفيس."))

        root.addView(label("وضع التمرير:").apply { textSize = 18f })
        root.addView(
            label(
                "كف مفتوح = تنقل للتالي (سحب لفوق).\n" +
                    "قبضة = رجوع.\n" +
                    "حرّك إيدك ناحية الشمال أو اليمين = سحب في الاتجاه ده.\n" +
                    "الإشارة لازم تتكرر مرتين في أقل من ثانية، ولازم تسيبها قبل ما تتنفذ تاني.",
            ),
        )

        root.addView(label("وضع المؤشر:").apply { textSize = 18f })
        root.addView(
            label(
                "سبابة مفرودة لوحدها = مؤشر على الشاشة بيتحرك معاها.\n" +
                    "قرصة (إبهام + سبابة) = ضغطة في مكان المؤشر.\n" +
                    "المؤشر بيترسم من خدمة الوصول، فمش محتاج إذن رسم فوق التطبيقات.",
            ),
        )

        root.addView(label("قرّب إيدك 30-50 سم، والكف ناحية الكاميرا، وإضاءة كويسة. بيقفل لوحده بعد 10 دقايق."))

        modeLabel = label("")
        root.addView(modeLabel)
        status = label("")
        root.addView(status)

        root.addView(Button(this).apply {
            text = "فتح إعدادات الوصول"
            setOnClickListener { openAccessibilitySettings() }
        })
        root.addView(Button(this).apply {
            text = "تبديل الوضع (تمرير / مؤشر)"
            setOnClickListener { toggleMode() }
        })
        root.addView(Button(this).apply {
            text = "تشغيل الوضع المختار"
            setOnClickListener { startGestureMode() }
        })
        root.addView(Button(this).apply {
            text = "إيقاف"
            setOnClickListener { stopGestureMode() }
        })

        root.addView(label("اللي الموديل شايفه دلوقتي:").apply { textSize = 18f })
        live = label("—")
        root.addView(live)

        setContentView(ScrollView(this).apply { addView(root) })

        updateModeLabel()
        askPermissions()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        uiHandler.post(tick)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(tick)
    }

    private fun askPermissions() {
        val wanted = ArrayList<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            wanted.add(Manifest.permission.CAMERA)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (wanted.isNotEmpty()) {
            requestPermissions(wanted.toTypedArray(), 1)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshStatus()
    }

    private fun updateModeLabel() {
        val name = if (selectedMode == GestureService.MODE_MOUSE) "مؤشر" else "تمرير"
        modeLabel.text = "الوضع المختار: $name"
    }

    private fun toggleMode() {
        selectedMode = if (selectedMode == GestureService.MODE_MOUSE) {
            GestureService.MODE_SWIPE
        } else {
            GestureService.MODE_MOUSE
        }
        updateModeLabel()
        if (GestureDebug.running) {
            status.text = "الوضع شغال دلوقتي. اقفله الأول وبعدها شغّل الوضع الجديد."
        }
    }

    private fun refreshStatus() {
        val connected = JarvisAccessibilityService.serviceConnected()
        val switchOn = JarvisAccessibilityService.switchOn(this)
        val first = when {
            connected && switchOn -> "خدمة التحكم في الشاشة: شغالة"
            connected -> "خدمة التحكم في الشاشة: متصلة، بس مفتاح «التحكم في الشاشة» في تطبيق جارفيس مقفول"
            else -> "خدمة التحكم في الشاشة: مقفولة (فعّل JarvisVoice من إعدادات الوصول)"
        }
        val camera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val second = if (camera) "إذن الكاميرا: ممنوح" else "إذن الكاميرا: مرفوض"
        val third = if (GestureDebug.running) {
            val name = if (GestureDebug.mode == GestureService.MODE_MOUSE) "مؤشر" else "تمرير"
            "الوضع: شغال ($name)"
        } else {
            "الوضع: مقفول"
        }
        status.text = "$first\n$second\n$third"
    }

    /** بيقرأ الحالة اللي الخدمة بتكتبها، ويوريها كل نص ثانية. */
    private fun updateLive() {
        if (!GestureDebug.running) {
            live.text = "الوضع مقفول."
            return
        }
        val percent = (GestureDebug.lastScore * 100).toInt()
        val builder = StringBuilder()
        builder.append("الإشارة: ").append(GestureDebug.lastRaw).append(" (").append(percent).append("%)\n")
        builder.append("آخر أمر: ").append(GestureDebug.lastAction).append("\n")
        builder.append("عدد الأوامر: ").append(GestureDebug.actions)
        if (GestureDebug.mode == GestureService.MODE_MOUSE) {
            builder.append("\nالسبابة مفرودة: ").append(if (GestureDebug.pointing) "أيوة" else "لأ")
            if (GestureDebug.cursorX > 0f) {
                builder.append("\nمكان المؤشر: ").append(GestureDebug.cursorX.toInt())
                    .append(" / ").append(GestureDebug.cursorY.toInt())
            }
        }
        if (GestureDebug.mode != GestureService.MODE_MOUSE) {
            builder.append("\nآخر حركة أفقية: ").append(GestureDebug.lastSwipe)
            if (GestureDebug.swipeDx != 0f) {
                builder.append(" (إزاحة ").append((GestureDebug.swipeDx * 100).toInt()).append("%)")
            }
        }
        if (GestureDebug.hint.isNotEmpty()) {
            builder.append("\n").append(GestureDebug.hint)
        }
        if (GestureDebug.lastRaw == "None") {
            builder.append("\nمفيش إيد باينة دلوقتي. جرّب تقرّب إيدك أو تحسّن الإضاءة.")
        } else if (GestureDebug.mode == GestureService.MODE_SWIPE &&
            GestureDebug.lastRaw in GestureArbiter.allowed &&
            GestureDebug.lastScore < 0.45f
        ) {
            builder.append("\nالثقة ضعيفة، فالأمر مش بيتنفذ. قرّب إيدك شوية.")
        }
        live.text = builder.toString()
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (e: Exception) {
            status.text = "مش قادر أفتح الإعدادات: ${e.message}"
        }
    }

    private fun startGestureMode() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
            return
        }
        if (!JarvisAccessibilityService.ready(this)) {
            status.text = "فعّل JarvisVoice من إعدادات الوصول وافتح مفتاح «التحكم في الشاشة» في تطبيق جارفيس، وبعدها شغّل الوضع."
            return
        }
        if (GestureDebug.running) {
            status.text = "الوضع شغال بالفعل. اقفله الأول لو عايز تبدّل."
            return
        }
        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, GestureService::class.java)
                    .setAction(GestureService.ACTION_START)
                    .putExtra(GestureService.EXTRA_MODE, selectedMode),
            )
            status.text = if (selectedMode == GestureService.MODE_MOUSE) {
                "وضع المؤشر شغال. اطلع من التطبيق وارفع سبابتك لوحدها."
            } else {
                "وضع التمرير شغال. اطلع من التطبيق وجرب: كف مفتوح مرتين، أو قبضة مرتين، أو حرّك إيدك شمال/يمين."
            }
        } catch (e: Exception) {
            status.text = "مش قادر أشغّل الوضع: ${e.message}"
        }
    }

    private fun stopGestureMode() {
        try {
            startService(Intent(this, GestureService::class.java).setAction(GestureService.ACTION_STOP))
            status.text = "الوضع اتوقف."
        } catch (e: Exception) {
            status.text = "مش قادر أوقف الوضع: ${e.message}"
        }
    }
}
