package com.jarvisvoice.app.gesture

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.jarvisvoice.app.service.JarvisAccessibilityService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * وضع الإشارات (تجريبي، جوه تطبيق جارفيس نفسه). فيه وضعين منفصلين:
 *
 * 1) وضع التمرير (swipe):
 *      كف مفتوح -> سحب لفوق (المحتوى بيتحرك لتحت = اللي بعده)
 *      قبضة     -> رجوع
 *      حركة إيد أفقية -> سحب يمين/شمال
 *
 * 2) وضع المؤشر (mouse):
 *      سبابة مفرودة لوحدها -> مؤشر على الشاشة بيتحرك مع طرف السبابة
 *      قرصة (إبهام + سبابة) -> ضغطة في مكان المؤشر
 *
 * التنفيذ بيحصل عن طريق خدمة الوصول بتاعة جارفيس نفسها
 * [JarvisAccessibilityService] (مفيش خدمة تانية): السحب والرجوع والضغط بيندهوا
 * نفس الدوال اللي الأوامر الصوتية بتستخدمها، ونفس بوابة الأمان شغالة (لازم
 * مفتاح «التحكم في الشاشة» يكون مفتوح). المؤشر بيترسم بنوع
 * TYPE_ACCESSIBILITY_OVERLAY فمش محتاج إذن «الرسم فوق التطبيقات».
 *
 * كل الحساب على الجهاز، مفيش صور بتطلع منه. بيقفل لوحده بعد 10 دقايق، وفيه
 * إشعار ثابت بيوضّح الموديل شايف إيه.
 *
 * قيود أندرويد: خدمة الكاميرا في الخلفية لازم تبدأ والتطبيق ظاهر، فالتشغيل من
 * شاشة الإشارات. والشاشة المقفولة غالباً مش هتشتغل.
 *
 * ما اتبناش ولا اتجرب عندي على جهاز.
 */
class GestureService : Service(), LifecycleOwner {

    companion object {
        private const val TAG = "GestureService"
        const val ACTION_START = "com.jarvisvoice.app.gesture.START"
        const val ACTION_STOP = "com.jarvisvoice.app.gesture.STOP"
        const val EXTRA_MODE = "mode"

        const val MODE_SWIPE = "swipe"
        const val MODE_MOUSE = "mouse"

        private const val CHANNEL_ID = "gesture_mode"
        private const val NOTIFICATION_ID = 7410
        private const val MESSAGE_NOTIFICATION_ID = 7411

        /** الوضع بيقفل لوحده بعد المدة دي. */
        private const val AUTO_OFF_MS = 10 * 60 * 1000L

        /** أقل مدة بين تحديثين للإشعار، عشان مايبقاش بيرعش. */
        private const val NOTIFICATION_THROTTLE_MS = 900L

        /** مسافة القرصة اللي تعتبر ضغطة، والمسافة اللي تعتبر فك. */
        private const val PINCH_ON = 0.05f
        private const val PINCH_OFF = 0.09f
        private const val CLICK_COOLDOWN_MS = 600L

        /** نعومة حركة المؤشر: 0.45 يعني نص الطريق تقريباً كل إطار. */
        private const val CURSOR_SMOOTHING = 0.45f

        /** منطقة ميتة بنسبة من عرض/طول الشاشة، عشان المؤشر مايرعشش. */
        private const val CURSOR_DEAD_ZONE = 0.01f
        /** لا نسمح بضغط المؤشر لو آخر تتبّع لليد قديم. */
        private const val CURSOR_STALE_MS = 500L
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private val mainHandler = Handler(Looper.getMainLooper())
    private val arbiter = GestureArbiter()
    private val swipeDetector = SwipeDetector()

    private var engine: GestureEngine? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var analysisExecutor: ExecutorService? = null
    private var lastNoteAt: Long = 0L

    private var mode: String = MODE_SWIPE
    private var cursorX: Float = -1f
    private var cursorY: Float = -1f
    private var pinching: Boolean = false
    private var lastClickAt: Long = 0L
    private var lastCursorSeenAt: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return stopWithMessage("إذن الكاميرا مش ممنوح. ادّيه من شاشة الإشارات.")
        }
        if (!JarvisAccessibilityService.ready(this)) {
            return stopWithMessage(
                "خدمة التحكم في الشاشة مقفولة. فعّل JarvisVoice من إعدادات الوصول " +
                    "وافتح مفتاح «التحكم في الشاشة» في تطبيق جارفيس.",
            )
        }
        if (engine != null) {
            // الوضع شغال بالفعل، فمش بنعيد تشغيل الكاميرا.
            return START_NOT_STICKY
        }

        mode = intent?.getStringExtra(EXTRA_MODE) ?: MODE_SWIPE
        if (mode != MODE_MOUSE) mode = MODE_SWIPE

        GestureDebug.reset()
        GestureDebug.running = true
        GestureDebug.mode = mode
        GestureDebug.hint = if (mode == MODE_MOUSE) {
            "ارفع سبابتك لوحدها والمؤشر هيمشي معاها، واقرص الإبهام والسبابة للضغط."
        } else {
            "قرّب إيدك 30-50 سم، والكف ناحية الكاميرا."
        }

        if (mode == MODE_MOUSE) {
            JarvisAccessibilityService.instance?.showCursor()
            cursorX = -1f
            cursorY = -1f
        }

        startAsForeground(notification(statusText(), ongoing = true))
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        startCamera()

        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({ stopSelf() }, AUTO_OFF_MS)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        try {
            cameraProvider?.unbindAll()
        } catch (e: Exception) {
            Log.w(TAG, "unbind failed", e)
        }
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        try {
            analysisExecutor?.shutdown()
        } catch (e: Exception) {
            Log.w(TAG, "executor shutdown failed", e)
        }
        analysisExecutor = null
        engine?.close()
        engine = null
        JarvisAccessibilityService.instance?.hideCursor()
        GestureDebug.running = false
        try {
            @Suppress("DEPRECATION")
            stopForeground(true)
        } catch (e: Exception) {
            Log.w(TAG, "stopForeground failed", e)
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ camera

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider

                val gestureEngine = GestureEngine(
                    context = applicationContext,
                    onResult = { name, score, points -> onFrame(name, score, points) },
                    onError = { message -> Log.w(TAG, "gesture engine: $message") },
                )
                if (!gestureEngine.isReady) {
                    stopWithMessage("ملف موديل الإشارات مش موجود جوه التطبيق (assets/gesture_recognizer.task).")
                    return@addListener
                }
                engine = gestureEngine

                val executor = Executors.newSingleThreadExecutor()
                analysisExecutor = executor

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(executor) { proxy -> analyze(proxy) }

                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
            } catch (e: Exception) {
                Log.e(TAG, "camera start failed", e)
                stopWithMessage("مش قادر أفتح الكاميرا الأمامية. يمكن تطبيق تاني شغال عليها.")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyze(proxy: ImageProxy) {
        val gestureEngine = engine
        var bitmapForEngine: Bitmap? = null
        var ownershipTransferred = false
        try {
            if (gestureEngine == null || gestureEngine.isBusy) return
            val plane = proxy.planes.firstOrNull()
                ?: throw IllegalStateException("Camera frame has no image plane")
            val source = plane.buffer.duplicate()
            val bufferBase = source.position()
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            require(pixelStride >= 4 && rowStride >= proxy.width * pixelStride) {
                "Unexpected RGBA plane layout: pixelStride=$pixelStride rowStride=$rowStride"
            }

            val pixels = IntArray(proxy.width * proxy.height)
            for (y in 0 until proxy.height) {
                val rowStart = y * rowStride
                for (x in 0 until proxy.width) {
                    val offset = bufferBase + rowStart + x * pixelStride
                    val r = source.get(offset).toInt() and 0xff
                    val g = source.get(offset + 1).toInt() and 0xff
                    val b = source.get(offset + 2).toInt() and 0xff
                    val a = source.get(offset + 3).toInt() and 0xff
                    pixels[y * proxy.width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            val packed = Bitmap.createBitmap(proxy.width, proxy.height, Bitmap.Config.ARGB_8888)
            bitmapForEngine = packed
            packed.setPixels(pixels, 0, proxy.width, 0, 0, proxy.width, proxy.height)
            val rotation = proxy.imageInfo.rotationDegrees
            if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                val rotated = Bitmap.createBitmap(packed, 0, 0, packed.width, packed.height, matrix, false)
                if (rotated !== packed) packed.recycle()
                bitmapForEngine = rotated
            }
            gestureEngine.recognize(bitmapForEngine!!, SystemClock.uptimeMillis())
            ownershipTransferred = true // GestureEngine releases the frame after inference.
            bitmapForEngine = null
        } catch (e: Exception) {
            Log.w(TAG, "frame skipped", e)
            bitmapForEngine?.let { if (!it.isRecycled) it.recycle() }
        } finally {
            if (!ownershipTransferred) {
                bitmapForEngine?.let { if (!it.isRecycled) it.recycle() }
            }
            proxy.close()
        }
    }

    // ----------------------------------------------------------------- gestures

    private fun onFrame(name: String?, score: Float, points: List<HandPoint>?) {
        // بنسجّل اللي الموديل شايفه على طول، حتى لو مش أمر، عشان بوب يشوف السبب.
        GestureDebug.lastRaw = name ?: "None"
        GestureDebug.lastScore = score
        maybeUpdateNotification()

        if (JarvisAccessibilityService.instance == null) {
            stopWithMessage("خدمة التحكم في الشاشة اتقفلت، فالوضع هيقف.")
            return
        }

        if (mode == MODE_MOUSE) {
            handleMouse(points)
            return
        }

        val now = SystemClock.uptimeMillis()

        // الأول: حركة الإيد الأفقية. لو حصلت، بتنفّذ سحب أفقي وبتمنع الكف من
        // إنه يعمل تمرير وراها على طول.
        val direction = swipeDetector.onFrame(points, now)
        if (direction != null) {
            val reply = if (direction == SwipeDetector.RIGHT) {
                JarvisAccessibilityService.swipe(this, "يمين")
            } else {
                JarvisAccessibilityService.swipe(this, "شمال")
            }
            GestureDebug.lastSwipe = direction
            GestureDebug.swipeDx = 0f
            arbiter.blockUntilRelease(GestureArbiter.OPEN_PALM, now)
            countAction("حركة إيد $direction -> سحب $direction", reply)
            return
        }
        GestureDebug.swipeDx = swipeDetector.lastDx

        val action = arbiter.onFrame(name, score, now) ?: return
        val (label, reply) = when (action) {
            GestureArbiter.OPEN_PALM ->
                "كف مفتوح -> تنقل للتالي" to JarvisAccessibilityService.swipe(this, "فوق")
            GestureArbiter.CLOSED_FIST ->
                "قبضة -> رجوع" to JarvisAccessibilityService.globalAction(this, "رجوع")
            else -> return
        }
        countAction(label, reply)
    }

    /** وضع المؤشر: السبابة بتحرّك المؤشر، والقرصة بتضغط. */
    private fun handleMouse(points: List<HandPoint>?) {
        if (points == null) {
            // الإيد اختفت: بنفك حالة القرصة عشان القرصة الجاية تتحسب من الأول.
            GestureDebug.pointing = false
            pinching = false
            lastCursorSeenAt = 0L
            return
        }
        val pointing = HandMath.isPointing(points)
        GestureDebug.pointing = pointing
        val tip = HandMath.indexTip(points)
        val now = SystemClock.uptimeMillis()
        if (pointing && tip != null) {
            moveCursorTo(tip)
            lastCursorSeenAt = now
        }

        val distance = HandMath.pinchDistance(points)
        val isPinching = if (pinching) distance < PINCH_OFF else distance < PINCH_ON
        if (isPinching && !pinching && now - lastClickAt > CLICK_COOLDOWN_MS) {
            if (cursorX >= 0f && cursorY >= 0f && lastCursorSeenAt > 0L &&
                now - lastCursorSeenAt <= CURSOR_STALE_MS
            ) {
                lastClickAt = now
                val reply = JarvisAccessibilityService.tapAt(this, cursorX, cursorY)
                countAction("قرصة -> ضغط", reply)
            }
        }
        pinching = isPinching
    }

    private fun moveCursorTo(tip: HandPoint) {
        val service = JarvisAccessibilityService.instance ?: return
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels.toFloat()
        val height = metrics.heightPixels.toFloat()
        // الكاميرا الأمامية معكوسة، فبنعكس المحور الأفقي عشان المؤشر يمشي مع إيدك.
        val targetX = (1f - tip.x) * width
        val targetY = tip.y * height
        if (cursorX < 0f || cursorY < 0f) {
            cursorX = targetX
            cursorY = targetY
        } else {
            val dx = targetX - cursorX
            val dy = targetY - cursorY
            if (abs(dx) > width * CURSOR_DEAD_ZONE) cursorX += dx * CURSOR_SMOOTHING
            if (abs(dy) > height * CURSOR_DEAD_ZONE) cursorY += dy * CURSOR_SMOOTHING
        }
        cursorX = cursorX.coerceIn(0f, width)
        cursorY = cursorY.coerceIn(0f, height)
        service.moveCursor(cursorX, cursorY)
        GestureDebug.cursorX = cursorX
        GestureDebug.cursorY = cursorY
    }

    private fun countAction(label: String, reply: String) {
        GestureDebug.lastAction = label
        GestureDebug.actions = GestureDebug.actions + 1
        Log.i(TAG, "$label ($reply)")
        updateNotification(statusText())
    }

    private fun statusText(): String {
        val percent = (GestureDebug.lastScore * 100).toInt()
        val swipe = if (GestureDebug.lastSwipe == "—") "" else " — آخر حركة: ${GestureDebug.lastSwipe}"
        return "شايف: ${GestureDebug.lastRaw} ($percent%)$swipe — آخر أمر: ${GestureDebug.lastAction} — " +
            "عدد الأوامر: ${GestureDebug.actions}"
    }

    private fun titleText(): String =
        if (mode == MODE_MOUSE) "وضع المؤشر" else "وضع الإشارات"

    // ------------------------------------------------------------- notification

    private fun createChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "وضع الإشارات",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "بيبان طول ما الكاميرا الأمامية شغالة لقراءة إشارات اليد."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun notification(text: String, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, GestureControlActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(titleText())
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
        if (ongoing) {
            val stop = PendingIntent.getService(
                this,
                2,
                Intent(this, GestureService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, "إيقاف", stop)
        }
        return builder.build()
    }

    private fun maybeUpdateNotification() {
        val now = SystemClock.uptimeMillis()
        if (now - lastNoteAt < NOTIFICATION_THROTTLE_MS) return
        lastNoteAt = now
        updateNotification(statusText())
    }

    private fun updateNotification(text: String) {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, notification(text, ongoing = true))
        } catch (e: Exception) {
            Log.w(TAG, "notification update failed", e)
        }
    }

    private fun startAsForeground(note: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(NOTIFICATION_ID, note)
        }
    }

    /**
     * بيوقف الوضع ويقول السبب في إشعار. بنستدعي startForeground قبل الإيقاف لأن
     * النظام بيعتبر الخدمة اللي بدأت بـstartForegroundService ومش ندت لها
     * startForeground خطأ.
     */
    private fun stopWithMessage(message: String): Int {
        Log.w(TAG, message)
        GestureDebug.hint = message
        try {
            startAsForeground(notification(message, ongoing = false))
        } catch (e: Exception) {
            Log.w(TAG, "startForeground in stop path failed", e)
        }
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(MESSAGE_NOTIFICATION_ID, notification(message, ongoing = false))
        } catch (e: Exception) {
            Log.w(TAG, "message notification failed", e)
        }
        stopSelf()
        return START_NOT_STICKY
    }
}
