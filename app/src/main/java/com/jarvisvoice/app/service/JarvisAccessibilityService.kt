package com.jarvisvoice.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.jarvisvoice.app.device.DeviceActions
import com.jarvisvoice.app.util.JarvisLog
import java.util.Locale

/**
 * JarvisVoice 5.0 — accessibility service (straight port of
 * `JarvisAccessibilityService.java`, behaviour unchanged).
 *
 * Only reads the screen / taps / types when the user enabled "التحكم في
 * الشاشة" (`accessControl` pref) and the service is actually connected.
 * Password fields and anything that looks like payment data are never read
 * or written; a screen containing a long digit run (12–19 digits) is
 * refused outright.
 *
 * Config lives in `res/xml/accessibility_service_config.xml` (referenced
 * from the manifest via the `android.accessibilityservice` meta-data).
 * NOTE (found during the port): the manifest in this tree declares the
 * service but currently has NO `<meta-data android:name=
 * "android.accessibilityservice" ...>` element, and the config file was a
 * compiled binary XML left over from the APK decompile — see the report.
 * Without the meta-data the system applies default config, which does not
 * set `canRetrieveWindowContent`, so `readScreen` would fail.
 */
class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "JarvisAccessibilityService"

        /** Latest connected instance, or `null` when the service is off. */
        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set

        private const val MAX_TEXT_CHARS = 1200
        private const val MAX_COLLECT_CHARS = 1400
        private const val MAX_DEPTH = 40

        /** الخدمة متصلة بالنظام ولا لأ (من غير شرط مفتاح التطبيق). */
        internal fun serviceConnected(): Boolean = instance != null

        /** مفتاح «التحكم في الشاشة» جوه تطبيق جارفيس مفتوح ولا لأ. */
        internal fun switchOn(context: Context): Boolean {
            return try {
                context.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                    .getBoolean("accessControl", false)
            } catch (e: Exception) {
                JarvisLog.e(TAG, "failed to read accessControl preference", e)
                false
            }
        }

        /**
         * جاهزة لوضع الإشارات: الخدمة متصلة والمفتاح مفتوح. وضع الإشارات بينفّذ
         * عن طريق نفس الدوال تحت (swipe / globalAction / tapAt)، فنفس بوابة
         * الأمان بتتطبّق عليه زي الأوامر الصوتية بالظبط.
         */
        internal fun ready(context: Context): Boolean = enabled(context)

        private fun enabled(context: Context): Boolean = serviceConnected() && switchOn(context)

        private fun off(): String =
            "خدمة الوصول مش مفعّلة — من تطبيق جارفيس: شغّل مفتاح «التحكم في الشاشة» وافتح «إعدادات الوصول» وفعّل JarvisVoice"

        /** Reads the visible screen text (max [MAX_TEXT_CHARS] chars). */
        internal fun readScreen(context: Context): String {
            if (!enabled(context)) {
                return off()
            }
            val service = instance ?: return off()
            val root = try {
                service.rootInActiveWindow
            } catch (e: Exception) {
                JarvisLog.e(TAG, "failed to get root window", e)
                null
            } ?: return "مش قادر أقرا الشاشة دلوقتي"
            return try {
                val sb = StringBuilder()
                collect(root, sb, 0)
                val text = sb.toString().trim()
                when {
                    text.isEmpty() -> "الشاشة مش فيها نص مقروء"
                    text.matches(Regex("(?s).*(?:[0-9٠-٩][ -]?){12,19}.*")) ->
                        "مش هقرا الشاشة دي عشان ممكن يكون فيها بيانات دفع أو أرقام خاصة"
                    text.length > MAX_TEXT_CHARS -> text.substring(0, MAX_TEXT_CHARS)
                    else -> text
                }
            } finally {
                try {
                    root.recycle()
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "failed to recycle root node", e)
                }
            }
        }

        private fun collect(node: AccessibilityNodeInfo?, sb: StringBuilder, depth: Int) {
            if (node == null || sb.length > MAX_COLLECT_CHARS || depth > MAX_DEPTH ||
                sensitive(node)
            ) {
                return
            }
            if (!sensitive(node)) {
                val text = node.text
                val description = node.contentDescription
                if (text != null && text.toString().trim().isNotEmpty()) {
                    sb.append(text.toString().trim()).append(" | ")
                } else if (description != null && description.toString().trim().isNotEmpty()) {
                    sb.append("[").append(description.toString().trim()).append("] | ")
                }
            }
            for (i in 0 until node.childCount) {
                val child = try {
                    node.getChild(i)
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "failed to get child node $i", e)
                    null
                } ?: continue
                try {
                    collect(child, sb, depth + 1)
                } finally {
                    try {
                        child.recycle()
                    } catch (e: Exception) {
                        JarvisLog.e(TAG, "failed to recycle child node", e)
                    }
                }
            }
        }

        /** Taps the first clickable node whose text matches [query]. */
        internal fun tapOn(context: Context, query: String): String {
            if (!enabled(context)) {
                return off()
            }
            val service = instance ?: return off()
            val root = try {
                service.rootInActiveWindow
            } catch (e: Exception) {
                JarvisLog.e(TAG, "failed to get root window", e)
                null
            } ?: return "مش قادر أوصل للشاشة"
            return try {
                val normalized = DeviceActions.normalizeArabic(query)
                if (normalized.isEmpty()) {
                    return "قول أنهي زرار أو نص عايز تدوس عليه"
                }
                var clickable: AccessibilityNodeInfo? = findByText(root, normalized)
                if (clickable == null) {
                    return "مش لاقي «$query» على الشاشة"
                }
                while (clickable?.isClickable == false) {
                    clickable = clickable?.parent
                }
                val clicked = clickable?.isClickable == true &&
                    try {
                        clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    } catch (e: Exception) {
                        JarvisLog.e(TAG, "tap action failed", e)
                        false
                    }
                if (clicked) "دست على «$query»" else "لقيت «$query» بس مش قابل للدوس"
            } finally {
                try {
                    root.recycle()
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "failed to recycle root node", e)
                }
            }
        }

        private fun findByText(
            node: AccessibilityNodeInfo?,
            query: String,
        ): AccessibilityNodeInfo? {
            if (node == null) {
                return null
            }
            val text = node.text
            val description = node.contentDescription
            if ((text != null && DeviceActions.normalizeArabic(text.toString()).contains(query)) ||
                (description != null &&
                    DeviceActions.normalizeArabic(description.toString()).contains(query))
            ) {
                return node
            }
            for (i in 0 until node.childCount) {
                val child = try {
                    node.getChild(i)
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "failed to get child node $i", e)
                    null
                } ?: continue
                val found = findByText(child, query)
                if (found != null) {
                    return found
                }
                try {
                    child.recycle()
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "failed to recycle child node", e)
                }
            }
            return null
        }

        /** Types [text] into the focused (or first) editable field. */
        internal fun typeText(context: Context, text: String): String {
            if (!enabled(context)) {
                return off()
            }
            val service = instance ?: return off()
            val root = try {
                service.rootInActiveWindow
            } catch (e: Exception) {
                JarvisLog.e(TAG, "failed to get root window", e)
                null
            } ?: return "مش قادر أوصل للشاشة"
            return try {
                val editable = findEditable(root, true) ?: findEditable(root, false)
                if (editable == null) {
                    return "مفيش خانة كتابة مفتوحة — افتح الخانة الأول وبعدين قول أكتب"
                }
                if (sensitive(editable)) {
                    return "ممنوع أقرا أو أكتب في خانات الباسورد"
                }
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        text,
                    )
                }
                val done = try {
                    editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "set-text action failed", e)
                    false
                }
                if (done) "كتبت النص في الخانة" else "مش قادر أكتب في الخانة دي"
            } finally {
                try {
                    root.recycle()
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "failed to recycle root node", e)
                }
            }
        }

        private fun sensitive(node: AccessibilityNodeInfo?): Boolean {
            if (node == null || node.isPassword) {
                return true
            }
            val haystack = (
                node.viewIdResourceName.toString() + " " +
                    node.contentDescription.toString() + " " +
                    node.hintText.toString()
                ).lowercase(Locale.ROOT)
            return haystack.matches(
                Regex(".*(?:password|passcode|card.?number|credit.?card|cvv|cvc|pin.?code|باسورد|كلمة المرور|رقم البطاقة|رمز الامان|رمز الأمان).*"),
            )
        }

        private fun findEditable(
            node: AccessibilityNodeInfo?,
            focusedOnly: Boolean,
        ): AccessibilityNodeInfo? {
            if (node == null) {
                return null
            }
            if (node.isEditable && (!focusedOnly || node.isFocused)) {
                return node
            }
            for (i in 0 until node.childCount) {
                val child = try {
                    node.getChild(i)
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "failed to get child node $i", e)
                    null
                } ?: continue
                val found = findEditable(child, focusedOnly)
                if (found != null) {
                    return found
                }
                try {
                    child.recycle()
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "failed to recycle child node", e)
                }
            }
            return null
        }

        /** Back / home / recents / notifications / screenshot. */
        internal fun globalAction(context: Context, command: String): String {
            if (!enabled(context)) {
                return off()
            }
            val service = instance ?: return off()
            val normalized = DeviceActions.normalizeArabic(command)
            val action = when {
                normalized.contains("back") || normalized.contains("رجوع") ||
                    normalized.contains("ورا") || normalized.contains("ارجع") ->
                    AccessibilityService.GLOBAL_ACTION_BACK
                normalized.contains("home") || normalized.contains("رييسيه") ||
                    normalized.contains("الرئيسية") -> AccessibilityService.GLOBAL_ACTION_HOME
                normalized.contains("recent") || normalized.contains("حديث") ||
                    normalized.contains("المفتوح") -> AccessibilityService.GLOBAL_ACTION_RECENTS
                normalized.contains("notif") || normalized.contains("اشعارات") ||
                    normalized.contains("إشعارات") -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                normalized.contains("screenshot") || normalized.contains("سكرين") ||
                    normalized.contains("لقطه") || normalized.contains("لقطة") ->
                    AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
                else -> return "أمر غير معروف: $command (المتاح: رجوع، الرئيسية، التطبيقات المفتوحة، الإشعارات)"
            }
            val done = try {
                service.performGlobalAction(action)
            } catch (e: Exception) {
                JarvisLog.e(TAG, "global action failed: $command", e)
                false
            }
            return if (done) "تم" else "مش قادر أنفّذ $command"
        }

        /** Scrolls the first scrollable node up or down. */
        internal fun scroll(context: Context, command: String): String {
            if (!enabled(context)) {
                return off()
            }
            val service = instance ?: return off()
            val root = try {
                service.rootInActiveWindow
            } catch (e: Exception) {
                JarvisLog.e(TAG, "failed to get root window", e)
                null
            } ?: return "مش قادر أوصل للشاشة"
            return try {
                val scrollable = findScrollable(root)
                    ?: return "مفيش حاجة تتحرك على الشاشة"
                val normalized = DeviceActions.normalizeArabic(command)
                val scrollAction = if (normalized.contains("up") ||
                    normalized.contains("فوق") || normalized.contains("طلع")
                ) {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                }
                val done = try {
                    scrollable.performAction(scrollAction)
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "scroll action failed", e)
                    false
                }
                if (done) "تم" else "مش قادر أعمل سكرول"
            } finally {
                try {
                    root.recycle()
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "failed to recycle root node", e)
                }
            }
        }

        /**
         * Swipes across the middle of the screen in a direction. Unlike
         * [scroll] this injects real touch, so it also works on surfaces that
         * expose no scrollable node (reels, stories, the notification shade).
         */
        internal fun swipe(context: Context, direction: String, distancePercent: Float = 0.6f): String {
            if (!enabled(context)) {
                return off()
            }
            val service = instance ?: return off()
            val metrics = service.resources.displayMetrics
            val w = metrics.widthPixels.toFloat()
            val h = metrics.heightPixels.toFloat()
            val cx = w / 2f
            val cy = h / 2f
            val fraction = distancePercent.coerceIn(0.1f, 0.9f)
            val normalized = DeviceActions.normalizeArabic(direction)
            var x1 = cx
            var y1 = cy
            var x2 = cx
            var y2 = cy
            when {
                normalized.contains("left") || normalized.contains("شمال") ||
                    normalized.contains("يسار") -> {
                    x1 = cx + w * fraction / 2f
                    x2 = cx - w * fraction / 2f
                }
                normalized.contains("right") || normalized.contains("يمين") -> {
                    x1 = cx - w * fraction / 2f
                    x2 = cx + w * fraction / 2f
                }
                normalized.contains("up") || normalized.contains("فوق") ||
                    normalized.contains("طلع") -> {
                    y1 = cy + h * fraction / 2f
                    y2 = cy - h * fraction / 2f
                }
                else -> {
                    y1 = cy - h * fraction / 2f
                    y2 = cy + h * fraction / 2f
                }
            }
            return performGesture(service, x1, y1, x2, y2)
        }

        /**
         * بيوصف إيه اللي موجود تحت إحداثية معينة (أصغر عنصر فيه نص أو وصف)،
         * عشان ضغط الإحداثيات ما يبقاش أعمى: السؤال بيتقال لبوب باسم العنصر.
         */
        internal fun describeAt(context: Context, x: Float, y: Float): String {
            if (!enabled(context)) return off()
            val service = instance ?: return off()
            if (x < 0f || y < 0f) return "الإحداثيات مش صحيحة"
            val root = try {
                service.rootInActiveWindow
            } catch (e: Exception) {
                null
            } ?: return "مش قادر أقرا الشاشة عشان أعرف إيه اللي في المكان ده"
            val bounds = android.graphics.Rect()
            var bestLabel: String? = null
            var bestArea = Long.MAX_VALUE
            val stack = ArrayList<AccessibilityNodeInfo>()
            stack.add(root)
            var visited = 0
            while (stack.isNotEmpty() && visited < 2000) {
                val node = stack.removeAt(stack.size - 1)
                visited++
                node.getBoundsInScreen(bounds)
                if (bounds.contains(x.toInt(), y.toInt())) {
                    val label = (node.text?.toString() ?: node.contentDescription?.toString()).orEmpty().trim()
                    val area = bounds.width().toLong() * bounds.height().toLong()
                    if (label.isNotEmpty() && area < bestArea) {
                        bestLabel = label
                        bestArea = area
                    }
                }
                for (i in 0 until node.childCount) {
                    val child = try { node.getChild(i) } catch (e: Exception) { null }
                    if (child != null) stack.add(child)
                }
            }
            return if (bestLabel != null) {
                "اللي في المكان ده: «" + bestLabel.take(40) + "»"
            } else {
                "مفيش عنصر بنص أو وصف في المكان ده (ضغطة عمياء)"
            }
        }

        /** Taps a raw screen coordinate, for elements with no text or description. */
        internal fun tapAt(context: Context, x: Float, y: Float): String {
            if (!enabled(context)) {
                return off()
            }
            if (x < 0f || y < 0f) {
                return "محتاج إحداثيات صحيحة"
            }
            val service = instance ?: return off()
            return performGesture(service, x, y, x, y)
        }

        private fun performGesture(
            service: AccessibilityService,
            x1: Float,
            y1: Float,
            x2: Float,
            y2: Float,
        ): String {
            return try {
                val path = Path()
                path.moveTo(x1, y1)
                path.lineTo(x2, y2)
                val isTap = x1 == x2 && y1 == y2
                val duration = if (isTap) 60L else 260L
                val stroke = GestureDescription.StrokeDescription(path, 0L, duration)
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                val started = service.dispatchGesture(gesture, null, null)
                if (started) "تم" else "مش قادر أعمل الحركة على الشاشة"
            } catch (e: Exception) {
                JarvisLog.e(TAG, "gesture dispatch failed", e)
                "فشلت الحركة: ${e.message}"
            }
        }

        private fun findScrollable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) {
                return null
            }
            if (node.isScrollable) {
                return node
            }
            for (i in 0 until node.childCount) {
                val child = try {
                    node.getChild(i)
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "failed to get child node $i", e)
                    null
                } ?: continue
                val found = findScrollable(child)
                if (found != null) {
                    return found
                }
                try {
                    child.recycle()
                } catch (e: Exception) {
                    JarvisLog.e(TAG, "failed to recycle child node", e)
                }
            }
            return null
        }
    }

    // ---------------------------------------------------- مؤشر وضع الإشارات
    //
    // وضع الإشارات (com.jarvisvoice.app.gesture) بيستخدم الخدمة دي بدل ما يضيف
    // خدمة وصول تانية. المؤشر بيترسم بنوع TYPE_ACCESSIBILITY_OVERLAY، والنوع ده
    // متاح لخدمة الوصول من غير إذن «الرسم فوق التطبيقات». كل عمليات النافذة
    // لازم تكون على الـmain thread، ونداءات الموديل بتيجي من ثريد MediaPipe،
    // فبننقل الشغل على handler.

    private val cursorHandler = Handler(Looper.getMainLooper())
    private var cursorView: View? = null
    private var cursorParams: WindowManager.LayoutParams? = null
    private var cursorWindowManager: WindowManager? = null

    /** بيظهر مؤشر وضع الإشارات فوق أي تطبيق. */
    fun showCursor() {
        cursorHandler.post { showCursorInternal() }
    }

    /** بيحرّك المؤشر لإحداثيات شاشة. */
    fun moveCursor(x: Float, y: Float) {
        cursorHandler.post { moveCursorInternal(x, y) }
    }

    /** بيشيل المؤشر من الشاشة. */
    fun hideCursor() {
        cursorHandler.post { hideCursorInternal() }
    }

    private fun showCursorInternal() {
        if (cursorView != null) return
        val manager = getSystemService(WINDOW_SERVICE) as WindowManager
        cursorWindowManager = manager
        val density = resources.displayMetrics.density
        val size = (26 * density).toInt()
        val view = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x55FFFFFF)
                setStroke((2 * density).toInt(), 0xFF7FB6D9.toInt())
            }
        }
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels / 2 - size / 2
            y = resources.displayMetrics.heightPixels / 2 - size / 2
        }
        try {
            manager.addView(view, params)
            cursorView = view
            cursorParams = params
        } catch (e: Exception) {
            JarvisLog.w(TAG, "cursor overlay failed", e)
        }
    }

    private fun moveCursorInternal(x: Float, y: Float) {
        val view = cursorView ?: return
        val params = cursorParams ?: return
        val manager = cursorWindowManager ?: return
        val half = params.width / 2f
        params.x = (x - half).toInt()
        params.y = (y - half).toInt()
        try {
            manager.updateViewLayout(view, params)
        } catch (e: Exception) {
            JarvisLog.w(TAG, "cursor move failed", e)
        }
    }

    private fun hideCursorInternal() {
        val view = cursorView ?: return
        try {
            cursorWindowManager?.removeView(view)
        } catch (e: Exception) {
            JarvisLog.w(TAG, "cursor remove failed", e)
        }
        cursorView = null
        cursorParams = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        JarvisLog.i(TAG, "accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally empty: the service is used on demand (read/tap/type),
        // it does not react to accessibility events.
    }

    override fun onInterrupt() {
        // Nothing to interrupt: no ongoing feedback is produced.
    }

    override fun onDestroy() {
        hideCursor()
        instance = null
        JarvisLog.i(TAG, "accessibility service destroyed")
        super.onDestroy()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }
}
