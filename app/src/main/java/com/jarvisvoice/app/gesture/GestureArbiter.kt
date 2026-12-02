package com.jarvisvoice.app.gesture

/**
 * منطق تحويل الإشارات لأوامر.
 *
 * النسخة الأولى كانت صارمة: لازم نفس الإشارة تيجي في إطارين ورا بعض بالظبط، وأي
 * إطار فيه None كان بيلغي الترشيح. عملياً الموديل بيهتز بين Open_Palm وNone،
 * فالأمر كان بيطلع مرة كل فين وفين. دلوقتي:
 *
 *   - بنعدّ ضربات نفس الإشارة في نافذة زمنية (مش لازم تكون ورا بعض بالظبط).
 *   - الإطارات اللي فيها None أو ثقة ضعيفة بتتجاهل، ومش بتلغي الترشيح.
 *   - أي إشارة مختلفة بتبدأ عدّ من الأول.
 *   - بعد التنفيذ فيه تهدئة عشان مايتكررش.
 *
 * وكمان (بعد تجربة بوب التانية): الإشارة ما بتتنفذش تاني غير لما تسيبها.
 * يعني بعد ما الكف المفتوح ينفّذ مرة، لازم الإيد تختفي أو تبقى إشارة تانية
 * لمدة releaseMs قبل ما الكف المفتوح يتنفذ تاني. من غير كده الكف المرفوع
 * كان بيكرر التمرير لوحده.
 *
 * مش مربوط بأندرويد، فممكن يتجرب لوحده.
 */
class GestureArbiter(
    /** أقل درجة ثقة نقبلها من الموديل. */
    private val minScore: Float = 0.45f,
    /** عدد الضربات المطلوبة قبل التنفيذ. */
    private val needed: Int = 2,
    /** أقصى مدة بين أول ضربة وآخر ضربة. */
    private val windowMs: Long = 1000L,
    /** تهدئة بعد كل أمر. */
    private val cooldownMs: Long = 1000L,
    /** لازم الإشارة تختفي/تتغير المدة دي قبل ما تتنفذ تاني. */
    private val releaseMs: Long = 400L,
) {

    companion object {
        const val OPEN_PALM = "Open_Palm"
        const val CLOSED_FIST = "Closed_Fist"

        /** الأوامر المسموحة في الوضع ده. أي إشارة تانية بتتجاهل. */
        val allowed = setOf(OPEN_PALM, CLOSED_FIST)
    }

    private val hits = ArrayList<Pair<String, Long>>()
    private var lastFiredAt: Long = 0L

    /** آخر إشارة اتنفذت، ومحتاجة تختفي قبل ما تتنفذ تاني. */
    private var armedAfter: String? = null
    private var releaseStartedAt: Long = 0L

    /** كام ضربة اتجمعت لحد دلوقتي، للعرض في الشاشة. */
    val progress: Int
        get() = hits.size

    /** @return اسم الإشارة اللي المفروض تتنفذ دلوقتي، أو null لو لسه. */
    fun onFrame(name: String?, score: Float, nowMs: Long): String? {
        val gestureName = name?.takeIf { it in allowed && score >= minScore }
        val matched = gestureName != null

        // تتبّع «الإيد سابت الإشارة ولا لأ».
        val held = armedAfter
        if (held != null) {
            if (gestureName != null && gestureName == held) {
                releaseStartedAt = 0L
            } else {
                if (releaseStartedAt == 0L) releaseStartedAt = nowMs
                if (nowMs - releaseStartedAt >= releaseMs) {
                    armedAfter = null
                    releaseStartedAt = 0L
                }
            }
        }

        if (!matched) {
            // إطار مش واضح: بنتجاهله بدل ما نلغي الترشيح.
            return null
        }
        val currentName = gestureName ?: return null
        if (armedAfter == currentName) return null
        if (nowMs - lastFiredAt < cooldownMs) return null

        hits.removeAll { nowMs - it.second > windowMs }
        if (hits.isNotEmpty() && hits[0].first != currentName) {
            hits.clear()
        }
        hits.add(currentName to nowMs)
        if (hits.size >= needed) {
            hits.clear()
            lastFiredAt = nowMs
            armedAfter = currentName
            releaseStartedAt = 0L
            return currentName
        }
        return null
    }

    /**
     * بيمنع الإشارة دي من التنفيذ لحد ما الإيد تسيبها. بنستخدمها لما حركة الإيد
     * الأفقية تنفّذ أمر، عشان الكف اللي هو رافعه مايعملش تمرير وراها على طول.
     */
    fun blockUntilRelease(name: String, nowMs: Long) {
        hits.clear()
        lastFiredAt = nowMs
        armedAfter = name
        releaseStartedAt = 0L
    }

    fun reset() {
        hits.clear()
        armedAfter = null
        releaseStartedAt = 0L
    }
}
