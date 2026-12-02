package com.jarvisvoice.app.gesture

/**
 * بيقيس حركة الإيد الأفقي في وضع التمرير: بياخد مركز الكف (متوسط الرسغ ومفاصل
 * الصوابع) ويشوف اتحرك فين خلال آخر ~0.4 ثانية.
 *
 * مهم: صورة الكاميرا الأمامية مش معكوسة زي البريفيو، فحركة إيدك ليمينك بتظهر في
 * الصورة ناحية الشمال. عشان كده بنعكس الاتجاه، والنتيجة إن swipeRight معناها
 * «إيدك راحت ناحية يمين الشاشة».
 *
 * الحركة لازم تكون أفقية فعلاً (أكبر من الحركة الرأسية بمرة ونص) عشان مايتحسبش
 * إن الإيد قرّبت من الكاميرا على إنها حركة جانبية.
 *
 * مش مربوط بأندرويد، فممكن يتجرب لوحده.
 */
class SwipeDetector(
    /** طول النافذة الزمنية اللي بنقيس عليها. */
    private val windowMs: Long = 450L,
    /** أقل إزاحة أفقية (نسبة من عرض الصورة) تتحسب حركة. */
    private val threshold: Float = 0.15f,
    /** تهدئة بعد كل حركة. */
    private val cooldownMs: Long = 700L,
) {

    companion object {
        const val RIGHT = "يمين"
        const val LEFT = "شمال"
    }

    private data class Sample(val ts: Long, val x: Float, val y: Float)

    private val samples = ArrayList<Sample>()
    private var lastFiredAt: Long = 0L

    /** الإزاحة الحالية، للعرض في لوحة التشخيص. */
    @Volatile
    var lastDx: Float = 0f
        private set

    /** @return يمين/شمال لو الحركة اكتملت، أو null. */
    fun onFrame(points: List<HandPoint>?, nowMs: Long): String? {
        val center = HandMath.palmCenter(points)
        if (center == null) {
            samples.clear()
            lastDx = 0f
            return null
        }
        samples.add(Sample(nowMs, center.x, center.y))
        samples.removeAll { nowMs - it.ts > windowMs }
        if (samples.size < 2) return null

        val first = samples[0]
        val dx = center.x - first.x
        val dy = center.y - first.y
        lastDx = dx

        if (nowMs - lastFiredAt < cooldownMs) return null
        if (kotlin.math.abs(dx) < kotlin.math.abs(dy) * 1.5f) return null

        val direction = when {
            dx <= -threshold -> RIGHT
            dx >= threshold -> LEFT
            else -> return null
        }
        lastFiredAt = nowMs
        samples.clear()
        lastDx = 0f
        return direction
    }

    fun reset() {
        samples.clear()
        lastDx = 0f
    }
}
