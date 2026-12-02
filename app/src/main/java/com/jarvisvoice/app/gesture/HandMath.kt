package com.jarvisvoice.app.gesture

/** نقطة من نقاط اليد في صورة الكاميرا، بإحداثيات من 0 لـ1. */
data class HandPoint(val x: Float, val y: Float)

/**
 * حسابات على الـ21 نقطة اللي بيرجّعها MediaPipe Gesture Recognizer.
 *
 * مهم: Gesture Recognizer بيرجّع النقاط بنفسه (landmarks)، فمش محتاجين موديل
 * Hand Landmarker منفصل ولا ملف تاني في assets.
 *
 * أرقام النقاط: 0 الرسغ، 4 طرف الإبهام، 8 طرف السبابة، 12 الوسطى، 16 البنصر،
 * 20 الخنصر، والمفاصل 6 و10 و14 و18.
 */
object HandMath {

    private const val WRIST = 0
    private const val THUMB_TIP = 4
    private const val INDEX_PIP = 6
    private const val INDEX_TIP = 8
    private const val MIDDLE_PIP = 10
    private const val MIDDLE_TIP = 12
    private const val RING_PIP = 14
    private const val RING_TIP = 16
    private const val PINKY_PIP = 18
    private const val PINKY_TIP = 20

    /** الرسغ + مفاصل الصوابع الخمسة: مركز الكف. */
    private val PALM = intArrayOf(0, 5, 9, 13, 17)

    private fun dist(a: HandPoint, b: HandPoint): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /** الصباع مفرود لو طرفه أبعد عن الرسغ من مفصله. */
    private fun extended(points: List<HandPoint>, tip: Int, pip: Int): Boolean {
        if (points.size <= tip || points.size <= pip) return false
        val wrist = points[WRIST]
        return dist(points[tip], wrist) > dist(points[pip], wrist) * 1.1f
    }

    /** إشارة المؤشر: السبابة مفرودة والباقي مقفول. */
    fun isPointing(points: List<HandPoint>): Boolean {
        if (points.size < 21) return false
        if (!extended(points, INDEX_TIP, INDEX_PIP)) return false
        return !extended(points, MIDDLE_TIP, MIDDLE_PIP) &&
            !extended(points, RING_TIP, RING_PIP) &&
            !extended(points, PINKY_TIP, PINKY_PIP)
    }

    /** المسافة بين طرف الإبهام وطرف السبابة، بوحدات الصورة (0..1). */
    fun pinchDistance(points: List<HandPoint>): Float {
        if (points.size < 21) return Float.MAX_VALUE
        return dist(points[THUMB_TIP], points[INDEX_TIP])
    }

    fun indexTip(points: List<HandPoint>): HandPoint? =
        if (points.size < 21) null else points[INDEX_TIP]

    /** مركز الكف: متوسط الرسغ ومفاصل الصوابع. أثبت من طرف صباع واحد للحركة. */
    fun palmCenter(points: List<HandPoint>?): HandPoint? {
        if (points == null || points.size < 21) return null
        var sx = 0f
        var sy = 0f
        for (i in PALM) {
            sx += points[i].x
            sy += points[i].y
        }
        return HandPoint(sx / PALM.size, sy / PALM.size)
    }
}
