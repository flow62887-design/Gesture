package com.jarvisvoice.app.device

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.BatteryManager
import android.os.Build
import android.provider.CalendarContract
import android.view.Display
import com.jarvisvoice.app.MainActivity
import com.jarvisvoice.app.security.SecureKeyStore
import com.jarvisvoice.app.service.BriefReceiver
import com.jarvisvoice.app.service.JarvisAccessibilityService
import com.jarvisvoice.app.util.JarvisLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * أدوات جارفيس الإضافية (كل حاجة هنا جديدة):
 *  1. ملخص الصبح: طقس + مواعيد النهارده + تذكيرات + بطارية، ويتجدول يومي.
 *  2. البيت الذكي: Home Assistant عن طريق الـREST API.
 *  3. الرؤية: لقطة شاشة أو صورة كاميرا تتبعت لـGemini.
 *
 * ما اتبناش ولا اتجرب على جهاز حقيقي.
 */
object ExtraTools {
    private const val TAG = "ExtraTools"

    const val PREFS = "jarvis"
    const val ACTION_BRIEF = "com.jarvisvoice.app.BRIEF"

    private const val KEY_BRIEF_ENABLED = "briefEnabled"
    private const val KEY_BRIEF_HOUR = "briefHour"
    private const val KEY_BRIEF_MIN = "briefMin"
    private const val KEY_LAT = "briefLat"
    private const val KEY_LON = "briefLon"

    // Home Assistant: الرابط والتوكن بيتخزنوا مشفّرين في SecureKeyStore.
    const val KEY_HA_URL = "haUrl"
    const val KEY_HA_TOKEN = "haToken"

    private const val ALARM_REQUEST = 7401
    private const val ALARM_SHOW_REQUEST = 7402

    // الإسكندرية افتراضيًا لحد ما تتحدد إحداثيات تانية.
    private const val DEFAULT_LAT = "31.2001"
    private const val DEFAULT_LON = "29.9187"

    /** آخر سبب فشل في الرؤية (لقطة شاشة أو كاميرا). */
    @Volatile
    var lastVisionError: String = "مقدرتش آخد الصورة"

    // ------------------------------------------------------------------ مساعد خيوط

    /** يشغّل [block] في خيط جانبي (عشان الشبكة) وينتظر [timeoutMs]؛ null لو فشل أو تأخر. */
    private fun <T> onBg(timeoutMs: Long, block: () -> T): T? {
        var result: T? = null
        val worker = Thread {
            try {
                result = block()
            } catch (e: Exception) {
                JarvisLog.w(TAG, "background job failed", e)
            }
        }
        worker.start()
        worker.join(timeoutMs)
        return result
    }

    // ------------------------------------------------------------------ ملخص الصبح

    fun morningBrief(context: Context): String {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lat = (prefs.getString(KEY_LAT, null) ?: DEFAULT_LAT).toDoubleOrNull() ?: DEFAULT_LAT.toDouble()
        val lon = (prefs.getString(KEY_LON, null) ?: DEFAULT_LON).toDoubleOrNull() ?: DEFAULT_LON.toDouble()

        val parts = ArrayList<String>()
        parts.add("التاريخ: " + SimpleDateFormat("EEEE d MMMM", Locale("ar")).format(java.util.Date()))
        parts.add("الطقس: " + (weather(lat, lon) ?: "مقدرتش أجيب الطقس (النت؟)"))
        parts.add("المواعيد: " + (todayEvents(app) ?: "مفيش إذن للتقويم (فعّليه من شاشة جارفيس – البيت الذكي)"))
        parts.add(DeviceActions(app).listReminders())
        parts.add("البطارية: " + batteryPercent(app) + "٪")
        return "بيانات ملخص الصبح، لخّصها بصوتك في ٣ جمل بالكتير:\n" + parts.joinToString("\n")
    }

    /** نفس الملخص بس كجمل جاهزة للنطق أو للإشعار (للوضع الأوفلاين). */
    fun morningBriefSpoken(context: Context): String {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lat = (prefs.getString(KEY_LAT, null) ?: DEFAULT_LAT).toDoubleOrNull() ?: DEFAULT_LAT.toDouble()
        val lon = (prefs.getString(KEY_LON, null) ?: DEFAULT_LON).toDoubleOrNull() ?: DEFAULT_LON.toDouble()
        val sb = StringBuilder("صباح الخير يا فندم. النهارده ")
        sb.append(SimpleDateFormat("EEEE d MMMM", Locale("ar")).format(java.util.Date())).append(". ")
        val w = weather(lat, lon)
        sb.append(if (w != null) "الطقس $w. " else "الطقس مش متاح دلوقتي. ")
        val events = todayEvents(app)
        sb.append(if (events != null) "المواعيد: $events. " else "إذن التقويم مش متفعّل. ")
        val reminders = DeviceActions(app).listReminders()
            .replace("التذكيرات اللي عليك:\n• ", "")
            .replace("\n• ", "، ")
        sb.append(reminders).append(". ")
        sb.append("البطارية ").append(batteryPercent(app)).append(" في المية.")
        return sb.toString()
    }

    private fun batteryPercent(context: Context): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        return if (level in 0..100) level.toString() else "؟"
    }

    private fun weatherWord(code: Int): String = when (code) {
        0 -> "صافي"
        1, 2, 3 -> "غايم جزئيًا"
        45, 48 -> "شبورة"
        in 51..57 -> "رذاذ"
        in 61..67 -> "مطر"
        in 71..77 -> "ثلج"
        in 80..82 -> "زخات مطر"
        in 95..99 -> "عواصف رعدية"
        else -> "متقلب"
    }

    private fun weather(lat: Double, lon: Double): String? = onBg(9000L) {
        val url = URL(
            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,weather_code" +
                "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                "&timezone=auto&forecast_days=1",
        )
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        val body = try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        val json = JSONObject(body)
        val cur = json.getJSONObject("current")
        val daily = json.getJSONObject("daily")
        val now = cur.getDouble("temperature_2m").roundToInt()
        val word = weatherWord(cur.getInt("weather_code"))
        val hi = daily.getJSONArray("temperature_2m_max").getDouble(0).roundToInt()
        val lo = daily.getJSONArray("temperature_2m_min").getDouble(0).roundToInt()
        val rain = daily.getJSONArray("precipitation_probability_max").optInt(0, 0)
        "دلوقتي $word و$now درجة، العظمى $hi والصغرى $lo، احتمال المطر $rain٪"
    }

    /** مواعيد النهارده، أو null لو إذن التقويم مش ممنوح. */
    private fun todayEvents(context: Context): String? {
        if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val start = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val end = start + 24L * 60L * 60L * 1000L
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, start)
        ContentUris.appendId(builder, end)
        val fmt = SimpleDateFormat("HH:mm", Locale.US)
        val lines = ArrayList<String>()
        try {
            context.contentResolver.query(
                builder.build(),
                arrayOf(
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.ALL_DAY,
                ),
                null,
                null,
                CalendarContract.Instances.BEGIN + " ASC",
            )?.use { c ->
                while (c.moveToNext() && lines.size < 8) {
                    val title = c.getString(0) ?: "بدون عنوان"
                    val allDay = c.getInt(2) == 1
                    lines.add(if (allDay) "طول اليوم: $title" else fmt.format(java.util.Date(c.getLong(1))) + " $title")
                }
            }
        } catch (e: Exception) {
            JarvisLog.w(TAG, "calendar query failed", e)
            return "مقدرتش أقرا التقويم"
        }
        return if (lines.isEmpty()) "مفيش مواعيد النهارده" else lines.joinToString("، ")
    }

    // ------------------------------------------------------------------ جدولة الملخص اليومي

    /** أداة schedule_brief: بتفعّل الملخص اليومي أو بتلغيه. */
    fun scheduleBriefTool(context: Context, args: JSONObject): String {
        val app = context.applicationContext
        if (args.optBoolean("cancel", false)) {
            return cancelBrief(app)
        }
        val hour = args.optInt("hour", -1)
        val minute = args.optInt("minute", 0)
        if (hour !in 0..23 || minute !in 0..59) return "الوقت مش واضح، قول الساعة من صفر لـ٢٣"
        val edit = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_BRIEF_ENABLED, true)
            .putInt(KEY_BRIEF_HOUR, hour)
            .putInt(KEY_BRIEF_MIN, minute)
        val lat = args.optString("lat", "").toDoubleOrNull()
        val lon = args.optString("lon", "").toDoubleOrNull()
        if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
            edit.putString(KEY_LAT, lat.toString()).putString(KEY_LON, lon.toString())
        }
        edit.apply()
        return if (arm(app)) {
            "تمام، هبلغك بملخص الصبح كل يوم الساعة %02d:%02d".format(Locale.US, hour, minute)
        } else {
            "مقدرتش أظبط المنبه"
        }
    }

    fun cancelBrief(context: Context): String {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_BRIEF_ENABLED, false).apply()
        try {
            val am = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(briefIntent(app))
        } catch (e: Exception) {
            JarvisLog.w(TAG, "cancel brief alarm failed", e)
        }
        return "تمام، لغيت ملخص الصبح"
    }

    private fun briefIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST,
            Intent(context, BriefReceiver::class.java).setAction(ACTION_BRIEF),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /**
     * يظبط منبه الملخص الجاي (النهارده لو الوقت لسه ما جاش، وإلا بكرة).
     * بيتنادى من الأداة، ومن [BriefReceiver] بعد كل تشغيل، ومن BootReceiver بعد إعادة التشغيل.
     * setAlarmClock مستثنى من قيود الخلفية، فالـreceiver يقدر يشغّل الخدمة.
     */
    fun arm(context: Context): Boolean {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_BRIEF_ENABLED, false)) return false
        return try {
            val next = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, prefs.getInt(KEY_BRIEF_HOUR, 7))
                set(Calendar.MINUTE, prefs.getInt(KEY_BRIEF_MIN, 0))
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= System.currentTimeMillis() + 1000L) add(Calendar.DAY_OF_YEAR, 1)
            }
            val show = PendingIntent.getActivity(
                app,
                ALARM_SHOW_REQUEST,
                Intent(app, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val am = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.setAlarmClock(AlarmManager.AlarmClockInfo(next.timeInMillis, show), briefIntent(app))
            true
        } catch (e: Exception) {
            JarvisLog.e(TAG, "arm brief failed", e)
            false
        }
    }

    // ------------------------------------------------------------------ البيت الذكي (Home Assistant)

    /** Services مش هنسمح بيها أبدًا، حتى لو الموديل طلبها. */
    private val blockedDomains = setOf("shell_command", "python_script", "hassio", "rest_command", "pyscript")
    private val blockedServices = setOf("restart", "stop", "reload_all", "set_location", "update_entity")

    /** Domains الحساسة: لازم موافقة صوتية قبل التنفيذ (بتتحقق في LiveSession). */
    val sensitiveHomeDomains = setOf("lock", "cover", "alarm_control_panel", "siren", "camera", "valve", "water_heater")

    fun homeIsSensitive(args: JSONObject): Boolean {
        if (args.optString("action", "") != "call") return false
        val domain = homeDomain(args)
        return domain in sensitiveHomeDomains
    }

    private fun homeDomain(args: JSONObject): String {
        val explicit = args.optString("domain", "").trim().lowercase(Locale.US)
        if (explicit.isNotEmpty()) return explicit
        return args.optString("entity_id", "").substringBefore('.').trim().lowercase(Locale.US)
    }

    /** http مسموح للشبكة المحلية بس؛ الأسماء اللي network_security_config بيسمح لها. */
    private fun isLocalHost(base: String): Boolean {
        val host = try {
            java.net.URI(base).host
        } catch (e: Exception) {
            null
        } ?: return false
        val h = host.lowercase(Locale.US)
        return h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "local" || h.endsWith(".local")
    }

    fun smartHome(context: Context, args: JSONObject): String {
        val store = SecureKeyStore(context.applicationContext)
        val base = store.getString(KEY_HA_URL)?.trim()?.trimEnd('/').orEmpty()
        val token = store.getString(KEY_HA_TOKEN)?.trim().orEmpty()
        if (base.isEmpty() || token.isEmpty()) {
            return "مش مربوط على Home Assistant. افتحي «جارفيس – البيت الذكي» وحطي الرابط والتوكن."
        }
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            return "رابط Home Assistant لازم يبدأ بـhttp أو https"
        }
        // أندرويد بيمنع http العادي إلا للعناوين المحلية (network_security_config)،
        // فنقولها صريحة بدل ما الاتصال يفشل من غير سبب واضح.
        if (base.startsWith("http://") && !isLocalHost(base)) {
            return "الرابط ده http لعنوان خارج الشبكة المحلية، وأندرويد بيرفضه. استخدم https، " +
                "أو اسم محلي زي http://homeassistant.local:8123"
        }
        return when (args.optString("action", "list")) {
            "list" -> haList(base, token, args.optString("domain", "").trim().lowercase(Locale.US))
            "state" -> haState(base, token, args.optString("entity_id", "").trim())
            "call" -> haCall(base, token, args)
            else -> "الأكشن لازم يكون list أو state أو call"
        }
    }

    private fun haRequest(base: String, token: String, path: String, body: String?): Pair<Int, String>? =
        onBg(10_000L) {
            val conn = URL(base + path).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 5000
                conn.readTimeout = 7000
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("Content-Type", "application/json")
                if (body != null) {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                Pair(code, text)
            } finally {
                conn.disconnect()
            }
        }

    private fun haList(base: String, token: String, domain: String): String {
        val res = haRequest(base, token, "/api/states", null) ?: return "Home Assistant مردّش (الشبكة أو الرابط؟)"
        if (res.first == 401) return "التوكن مرفوض من Home Assistant"
        if (res.first !in 200..299) return "Home Assistant رجّع خطأ ${res.first}"
        val arr = try { JSONArray(res.second) } catch (e: Exception) { return "رد Home Assistant مش مفهوم" }
        val shown = setOf(
            "light", "switch", "fan", "cover", "lock", "climate", "media_player", "scene", "script",
            "input_boolean", "vacuum", "sensor", "binary_sensor",
        )
        val lines = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("entity_id")
            val dom = id.substringBefore('.')
            if (domain.isNotEmpty() && dom != domain) continue
            if (domain.isEmpty() && dom !in shown) continue
            val name = o.optJSONObject("attributes")?.optString("friendly_name", id) ?: id
            lines.add("$id = $name (${o.optString("state")})")
            if (lines.size >= 60) break
        }
        return if (lines.isEmpty()) "مفيش أجهزة مطابقة" else lines.joinToString("\n")
    }

    private fun haState(base: String, token: String, entity: String): String {
        if (!Regex("^[a-z_]+\\.[a-zA-Z0-9_]+$").matches(entity)) return "اسم الجهاز (entity_id) مش صحيح"
        val res = haRequest(base, token, "/api/states/$entity", null) ?: return "Home Assistant مردّش"
        if (res.first == 404) return "مفيش جهاز بالاسم ده"
        if (res.first !in 200..299) return "Home Assistant رجّع خطأ ${res.first}"
        return try {
            val o = JSONObject(res.second)
            val name = o.optJSONObject("attributes")?.optString("friendly_name", entity) ?: entity
            "$name: ${o.optString("state")}"
        } catch (e: Exception) {
            "رد Home Assistant مش مفهوم"
        }
    }

    private fun haCall(base: String, token: String, args: JSONObject): String {
        val entity = args.optString("entity_id", "").trim()
        val service = args.optString("service", "").trim().lowercase(Locale.US)
        val domain = homeDomain(args)
        val ident = Regex("^[a-z0-9_]+$")
        if (!ident.matches(domain) || !ident.matches(service)) return "الـdomain أو الـservice مش صحيحين"
        if (domain in blockedDomains || service in blockedServices) {
            return "الأمر ده محظور لأسباب أمان"
        }
        if (entity.isNotEmpty() && !Regex("^[a-z_]+\\.[a-zA-Z0-9_]+$").matches(entity)) {
            return "اسم الجهاز (entity_id) مش صحيح"
        }
        val payload = JSONObject()
        val extra = args.optString("data", "").trim()
        if (extra.isNotEmpty()) {
            try {
                val o = JSONObject(extra)
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    payload.put(k, o.get(k))
                }
            } catch (e: Exception) {
                return "حقل data لازم يكون JSON صحيح"
            }
        }
        if (entity.isNotEmpty()) payload.put("entity_id", entity)
        val res = haRequest(base, token, "/api/services/$domain/$service", payload.toString())
            ?: return "Home Assistant مردّش"
        return when {
            res.first == 401 -> "التوكن مرفوض من Home Assistant"
            res.first == 404 -> "الـservice ده مش موجود"
            res.first in 200..299 -> "تم: $domain.$service" + if (entity.isNotEmpty()) " على $entity" else ""
            else -> "Home Assistant رجّع خطأ ${res.first}"
        }
    }

    // ------------------------------------------------------------------ الرؤية

    /** لقطة للشاشة الحالية كـJPEG مصغّر، أو null (والسبب في [lastVisionError]). */
    fun captureScreenJpeg(): ByteArray? {
        if (Build.VERSION.SDK_INT < 30) {
            lastVisionError = "لقطة الشاشة بتحتاج أندرويد ١١ أو أحدث"
            return null
        }
        val service = JarvisAccessibilityService.instance
        if (service == null) {
            lastVisionError = "خدمة التحكم في الشاشة مقفولة، فعّليها من الإعدادات"
            return null
        }
        return screenshotApi30(service)
    }

    @androidx.annotation.RequiresApi(30)
    private fun screenshotApi30(service: AccessibilityService): ByteArray? {
        lastVisionError = "فشلت لقطة الشاشة"
        val latch = CountDownLatch(1)
        var out: ByteArray? = null
        val executor = Executors.newSingleThreadExecutor()
        try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        try {
                            val hardware = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                            if (hardware != null) {
                                val soft = hardware.copy(Bitmap.Config.ARGB_8888, false)
                                hardware.recycle()
                                if (soft != null) out = bitmapToJpeg(soft)
                            }
                            result.hardwareBuffer.close()
                        } catch (e: Exception) {
                            JarvisLog.w(TAG, "screenshot decode failed", e)
                        } finally {
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        lastVisionError = "أندرويد رفض لقطة الشاشة (كود $errorCode). ممكن تكون شاشة محمية."
                        latch.countDown()
                    }
                },
            )
            latch.await(5, TimeUnit.SECONDS)
        } catch (e: Exception) {
            JarvisLog.w(TAG, "takeScreenshot failed", e)
            lastVisionError = "فشلت لقطة الشاشة"
        } finally {
            executor.shutdown()
        }
        return out
    }

    private fun bitmapToJpeg(src: Bitmap): ByteArray {
        val maxSide = 1024
        val scale = maxSide.toFloat() / maxOf(src.width, src.height).toFloat()
        val bmp = if (scale < 1f) {
            Bitmap.createScaledBitmap(src, (src.width * scale).toInt().coerceAtLeast(1), (src.height * scale).toInt().coerceAtLeast(1), true)
        } else {
            src
        }
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 70, bos)
        return bos.toByteArray()
    }

    /** يصغّر JPEG خام جاي من الكاميرا لحجم مناسب للإرسال. */
    fun shrinkJpeg(raw: ByteArray): ByteArray {
        return try {
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return raw
            bitmapToJpeg(bmp)
        } catch (e: Exception) {
            JarvisLog.w(TAG, "shrinkJpeg failed", e)
            raw
        }
    }

    // نتيجة الكاميرا بتيجي من CameraCaptureActivity.
    @Volatile
    var cameraBytes: ByteArray? = null

    @Volatile
    var cameraError: String? = null

    @Volatile
    var cameraLatch: CountDownLatch = CountDownLatch(0)

    /** صورة كاميرا (back/front) كـJPEG مصغّر، أو null. بتفتح شاشة شفافة لثواني. */
    fun captureCameraJpeg(context: Context, which: String): ByteArray? {
        val app = context.applicationContext
        if (app.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            lastVisionError = "إذن الكاميرا مش ممنوح. فعّليه من شاشة جارفيس – البيت الذكي."
            return null
        }
        cameraBytes = null
        cameraError = null
        cameraLatch = CountDownLatch(1)
        try {
            app.startActivity(
                Intent(app, CameraCaptureActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra("which", which),
            )
        } catch (e: Exception) {
            JarvisLog.w(TAG, "camera activity start failed", e)
            lastVisionError = "مقدرتش أفتح الكاميرا من الخلفية، افتحي التطبيق وجربي تاني"
            return null
        }
        val done = try {
            cameraLatch.await(12, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            false
        }
        val raw = cameraBytes
        if (!done || raw == null) {
            lastVisionError = cameraError ?: "الكاميرا ما ردّتش. ممكن أندرويد منع فتحها من الخلفية."
            return null
        }
        return shrinkJpeg(raw)
    }
}
