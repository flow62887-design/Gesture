package com.jarvisvoice.app.gesture

/**
 * حالة مشتركة بين الخدمة والشاشة، عشان بوب يشوف الموديل شايف إيه بالظبط:
 * اسم الإشارة ودرجة الثقة وآخر أمر اتنفذ، وفي وضع المؤشر مكان المؤشر كمان.
 *
 * مفيش أي صورة أو بيانات بتتخزن هنا، أرقام وأسماء بس.
 */
object GestureDebug {
    @Volatile
    var running: Boolean = false

    /** swipe أو mouse. */
    @Volatile
    var mode: String = GestureService.MODE_SWIPE

    /** آخر إشارة رجّعها الموديل، زي Open_Palm أو None. */
    @Volatile
    var lastRaw: String = "—"

    /** درجة الثقة 0..1. */
    @Volatile
    var lastScore: Float = 0f

    /** آخر أمر اتنفذ فعلاً. */
    @Volatile
    var lastAction: String = "—"

    /** آخر حركة أفقية اتنفذت: يمين/شمال/—. */
    @Volatile
    var lastSwipe: String = "—"

    /** الإزاحة الأفقية الحالية (نسبة من عرض الصورة)، سالب = ناحية اليمين. */
    @Volatile
    var swipeDx: Float = 0f

    /** عدد الأوامر اللي اتنفذت من أول ما الوضع اشتغل. */
    @Volatile
    var actions: Int = 0

    /** مكان المؤشر في وضع المؤشر. */
    @Volatile
    var cursorX: Float = 0f

    @Volatile
    var cursorY: Float = 0f

    /** هل الصباع السبابة شغال دلوقتي في وضع المؤشر. */
    @Volatile
    var pointing: Boolean = false

    /** رسالة مساعدة للشاشة (مثلاً لو مفيش إيد باينة). */
    @Volatile
    var hint: String = ""

    fun reset() {
        running = false
        lastRaw = "—"
        lastScore = 0f
        lastAction = "—"
        lastSwipe = "—"
        swipeDx = 0f
        actions = 0
        cursorX = 0f
        cursorY = 0f
        pointing = false
        hint = ""
    }
}
