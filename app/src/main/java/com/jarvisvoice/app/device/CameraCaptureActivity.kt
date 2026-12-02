package com.jarvisvoice.app.device

import android.app.Activity
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import com.jarvisvoice.app.util.JarvisLog

/**
 * شاشة شفافة بتاخد صورة واحدة من الكاميرا (بدون معاينة) وتقفل نفسها.
 * بتاخد لقطتين بينهم ~٩٠٠ مللي ثانية وتستخدم التانية، عشان الإضاءة والفوكس يستقروا.
 * النتيجة بترجع لـ[ExtraTools.cameraBytes] أو [ExtraTools.cameraError].
 *
 * ما اتجربتش على جهاز حقيقي. الكاميرا من الخلفية ممنوعة في أندرويد، فالشاشة
 * دي لازم تتفتح والموبايل شغال.
 */
class CameraCaptureActivity : Activity() {

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var camera: CameraDevice? = null
    private var reader: ImageReader? = null
    private var finished = false
    private var frames = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val front = intent?.getStringExtra("which") == "front"
        val t = HandlerThread("jarvis-camera").also { it.start() }
        thread = t
        handler = Handler(t.looper)
        handler?.post { openCamera(front) }
        // حد أقصى: لو ما خلصناش في ١٠ ثواني نقفل.
        handler?.postDelayed({ deliver(null, "الكاميرا اتأخرت ومارجعتش صورة") }, 10_000L)
    }

    private fun openCamera(front: Boolean) {
        try {
            val mgr = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val wanted = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            val id = mgr.cameraIdList.firstOrNull {
                mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == wanted
            } ?: mgr.cameraIdList.firstOrNull()
            if (id == null) {
                deliver(null, "مفيش كاميرا على الجهاز")
                return
            }
            val chars = mgr.getCameraCharacteristics(id)
            val sensor = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(ImageFormat.JPEG)
            if (sizes == null || sizes.isEmpty()) {
                deliver(null, "الكاميرا مش بتدعم JPEG")
                return
            }
            val size = sizes.filter { maxOf(it.width, it.height) <= 1600 }.maxByOrNull { it.width * it.height }
                ?: sizes.minByOrNull { it.width * it.height }!!
            val imageReader = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
            reader = imageReader
            imageReader.setOnImageAvailableListener({ r ->
                val image = try { r.acquireNextImage() } catch (e: Exception) { null }
                if (image != null) {
                    frames++
                    if (frames >= 2 && !finished) {
                        val buf = image.planes[0].buffer
                        val bytes = ByteArray(buf.remaining())
                        buf.get(bytes)
                        image.close()
                        deliver(bytes, null)
                    } else {
                        image.close()
                    }
                }
            }, handler)

            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    startSession(device, imageReader, sensor)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    deliver(null, "الكاميرا اتفصلت (مستخدمة في تطبيق تاني؟)")
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    deliver(null, "الكاميرا فيها خطأ ($error)")
                }
            }, handler)
        } catch (e: SecurityException) {
            deliver(null, "إذن الكاميرا مرفوض")
        } catch (e: CameraAccessException) {
            deliver(null, "أندرويد منع الوصول للكاميرا")
        } catch (e: Exception) {
            JarvisLog.w("CameraCapture", "open failed", e)
            deliver(null, "فشل فتح الكاميرا")
        }
    }

    @Suppress("DEPRECATION")
    private fun startSession(device: CameraDevice, imageReader: ImageReader, sensor: Int) {
        try {
            device.createCaptureSession(
                listOf(imageReader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        try {
                            fun shoot() {
                                val req = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                    addTarget(imageReader.surface)
                                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                    set(CaptureRequest.JPEG_ORIENTATION, sensor)
                                    set(CaptureRequest.JPEG_QUALITY, 90.toByte())
                                }.build()
                                session.capture(req, null, handler)
                            }
                            shoot()
                            handler?.postDelayed({
                                try {
                                    if (!finished) shoot()
                                } catch (e: Exception) {
                                    deliver(null, "فشلت اللقطة التانية")
                                }
                            }, 900L)
                        } catch (e: Exception) {
                            JarvisLog.w("CameraCapture", "capture failed", e)
                            deliver(null, "فشل التقاط الصورة")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        deliver(null, "الكاميرا رفضت الإعداد")
                    }
                },
                handler,
            )
        } catch (e: Exception) {
            JarvisLog.w("CameraCapture", "session failed", e)
            deliver(null, "فشل تشغيل الكاميرا")
        }
    }

    /** بيسلّم النتيجة مرة واحدة بس، وبيقفل الكاميرا والشاشة. */
    @Synchronized
    private fun deliver(bytes: ByteArray?, error: String?) {
        if (finished) return
        finished = true
        if (bytes != null) {
            ExtraTools.cameraBytes = bytes
        } else {
            ExtraTools.cameraError = error
        }
        try { camera?.close() } catch (e: Exception) { /* ignore */ }
        try { reader?.close() } catch (e: Exception) { /* ignore */ }
        camera = null
        reader = null
        ExtraTools.cameraLatch.countDown()
        runOnUiThread { finish() }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!finished) {
            finished = true
            ExtraTools.cameraError = "شاشة الكاميرا اتقفلت قبل الصورة"
            ExtraTools.cameraLatch.countDown()
        }
        try { camera?.close() } catch (e: Exception) { /* ignore */ }
        try { reader?.close() } catch (e: Exception) { /* ignore */ }
        thread?.quitSafely()
    }
}
