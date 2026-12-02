package com.jarvisvoice.app.gesture

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.gesturerecognizer.GestureRecognizer
import com.google.mediapipe.tasks.vision.gesturerecognizer.GestureRecognizerResult

/**
 * غلاف حوالين MediaPipe Gesture Recognizer. كل الحساب على الموبايل، ومفيش أي صورة
 * بتطلع من الجهاز.
 *
 * الموديل في assets/gesture_recognizer.task (8.37 ميجا، float16 من MediaPipe،
 * رخصة MediaPipe نفسها Apache 2.0). نفس الموديل بيرجّع الإشارة + الـ21 نقطة،
 * فمش محتاجين موديل Hand Landmarker تاني.
 *
 * عتبات الكشف 0.3 (كانت 0.5): كشف اليد بيرجع بثقة ضعيفة مع الإضاءة والمسافة،
 * وده كان بيخلي الكف المفتوح مايتشافش.
 *
 * ما اتبناش ولا اتجرب عندي على جهاز.
 */
class GestureEngine(
    context: Context,
    private val onResult: (name: String?, score: Float, points: List<HandPoint>?) -> Unit,
    private val onError: (String) -> Unit,
) {

    companion object {
        private const val TAG = "GestureEngine"
        const val MODEL_ASSET = "gesture_recognizer.task"

        /** عتبات الكشف: متوطّية عشان اليد البعيدة أو الإضاءة الضعيفة. */
        private const val DETECTION_CONFIDENCE = 0.3f
        private const val PRESENCE_CONFIDENCE = 0.3f
        private const val TRACKING_CONFIDENCE = 0.3f
    }

    private data class PendingFrame(val image: MPImage, val bitmap: Bitmap)

    // LIVE_STREAM consumes frames asynchronously. Keep each MPImage/Bitmap alive
    // until MediaPipe returns the matching timestamp, then release it.
    private val pendingFrames = ConcurrentHashMap<Long, PendingFrame>()
    private val inferenceInFlight = AtomicBoolean(false)
    private val recognizer: GestureRecognizer?

    private fun releaseFrame(timestampMs: Long) {
        val frame = pendingFrames.remove(timestampMs) ?: return
        try { frame.image.close() } catch (e: Exception) {
            Log.w(TAG, "MPImage close failed", e)
        }
        try { if (!frame.bitmap.isRecycled) frame.bitmap.recycle() } catch (e: Exception) {
            Log.w(TAG, "Bitmap recycle failed", e)
        }
    }

    private fun releaseAllFrames() {
        pendingFrames.keys.toList().forEach(::releaseFrame)
    }

    val isReady: Boolean
        get() = recognizer != null

    val isBusy: Boolean
        get() = inferenceInFlight.get()

    init {
        recognizer = try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(MODEL_ASSET)
                .setDelegate(Delegate.CPU)
                .build()
            val options = GestureRecognizer.GestureRecognizerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(1)
                .setMinHandDetectionConfidence(DETECTION_CONFIDENCE)
                .setMinHandPresenceConfidence(PRESENCE_CONFIDENCE)
                .setMinTrackingConfidence(TRACKING_CONFIDENCE)
                .setResultListener { result: GestureRecognizerResult, _ ->
                    try {
                        val top = result.gestures().firstOrNull()?.firstOrNull()
                        val points = result.landmarks().firstOrNull()?.map { HandPoint(it.x(), it.y()) }
                        onResult(top?.categoryName(), top?.score() ?: 0f, points)
                    } finally {
                        releaseFrame(result.timestampMs())
                        inferenceInFlight.set(false)
                    }
                }
                .setErrorListener { error ->
                    releaseAllFrames()
                    inferenceInFlight.set(false)
                    onError(error.message ?: "خطأ في تعرف الإشارات")
                }
                .build()
            GestureRecognizer.createFromOptions(context.applicationContext, options)
        } catch (e: Exception) {
            Log.e(TAG, "failed to create gesture recognizer", e)
            onError("مش قادر أحمّل موديل الإشارات: ${e.message}")
            null
        }
    }

    fun recognize(bitmap: Bitmap, timestampMs: Long) {
        val task = recognizer
        if (task == null || !inferenceInFlight.compareAndSet(false, true)) {
            // LIVE_STREAM can be busy; skip this camera frame rather than queueing
            // unbounded bitmaps or delaying the cursor behind stale frames.
            if (!bitmap.isRecycled) bitmap.recycle()
            return
        }
        var image: MPImage? = null
        try {
            image = BitmapImageBuilder(bitmap).build()
            pendingFrames[timestampMs] = PendingFrame(image, bitmap)
            task.recognizeAsync(image, timestampMs)
        } catch (e: Exception) {
            pendingFrames.remove(timestampMs)
            try { image?.close() } catch (_: Exception) { }
            if (!bitmap.isRecycled) bitmap.recycle()
            inferenceInFlight.set(false)
            Log.w(TAG, "recognizeAsync failed", e)
            onError("تعذر تحليل إطار الكاميرا: ${e.message}")
        }
    }

    fun close() {
        try {
            recognizer?.close()
        } catch (e: Exception) {
            Log.w(TAG, "close failed", e)
        } finally {
            releaseAllFrames()
            inferenceInFlight.set(false)
        }
    }
}
