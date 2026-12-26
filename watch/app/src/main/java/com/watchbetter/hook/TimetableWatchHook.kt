package com.watchbetter.hook

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import org.json.JSONArray
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 课程表手表端 (`com.hufeng943.timetable`) 零改包自动同步三星手表原生日程 Hook：
 *
 * 1. 挂钩 `TimetableApp.onCreate`、`MainActivity.onResume`、国行 BLE 同步服务 `ChinaWearBleService`
 *    与 Google Wear 同步服务 `WearOsSyncReceiverService`，每当手机同步新课表到手表或打开课表时自动触发（2.5s 防抖）；
 * 2. 直接只读解析 App 自身未混淆的 Room SQLite 表（`time_tables` / `courses` / `time_slots` / `academic_events`），
 *    完全免疫 R8 混淆改名；通过 DB 内容指纹去重，无变动时零写入零耗电；
 * 3. 配合 `SamsungCalendarHook` 放行写权限，直接幂等写入 `content://com.samsung.android.calendar.watch/events`，
 *    实时刷新三星手表原生日程 App、三星日程磁贴与表盘「下一日程」复杂功能！
 */
object TimetableWatchHook {

    const val TARGET_PKG = "com.hufeng943.timetable"
    private const val TAG = "WatchBetter/TimetableWatch"

    private const val SAMSUNG_WATCH_AUTHORITY = "com.samsung.android.calendar.watch"
    private val SAMSUNG_EVENTS_URI: Uri = Uri.parse("content://$SAMSUNG_WATCH_AUTHORITY/events")
    private val SAMSUNG_CALENDARS_URI: Uri = Uri.parse("content://$SAMSUNG_WATCH_AUTHORITY/calendars")
    private const val DEFAULT_COLOR = 0xFF1E88E5.toInt()

    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "WB-TimetableWatchSync").apply { isDaemon = true }
    }
    @Volatile private var pendingFuture: ScheduledFuture<*>? = null
    @Volatile private var lastFingerprint: String = ""

    fun handle(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        var hooked = 0

        // 1) App 启动与主界面恢复触发校验同步
        XposedHelpers.findClassIfExists("com.hufeng943.timetable.TimetableApp", cl)?.let { appCls ->
            hooked += XposedBridge.hookAllMethods(appCls, "onCreate", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val ctx = (param.thisObject as? Context)?.applicationContext ?: return
                    scheduleSync(ctx, delayMs = 3000L)
                }
            }).size
        }

        XposedHelpers.findClassIfExists("com.hufeng943.timetable.presentation.MainActivity", cl)?.let { actCls ->
            hooked += XposedBridge.hookAllMethods(actCls, "onResume", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val ctx = (param.thisObject as? Context)?.applicationContext ?: return
                    scheduleSync(ctx, delayMs = 2000L)
                }
            }).size
            // Activity.onResume 可能定义在父类中，兜底挂 onCreate
            hooked += XposedBridge.hookAllMethods(actCls, "onCreate", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val ctx = (param.thisObject as? Context)?.applicationContext ?: return
                    scheduleSync(ctx, delayMs = 2500L)
                }
            }).size
        }

        // 2) 国行 BLE / Wear OS 同步服务收包后自动刷新三星原生日程
        for (svcName in listOf(
            "com.hufeng943.timetable.sync.ChinaWearBleService",
            "com.hufeng943.timetable.sync.WearOsSyncReceiverService"
        )) {
            val svcCls = XposedHelpers.findClassIfExists(svcName, cl) ?: continue
            for (m in svcCls.declaredMethods) {
                if (m.name in setOf("onCreate", "onDestroy", "onBind", "a", "d", "f")) continue
                runCatching {
                    XposedBridge.hookMethod(m, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val ctx = (param.thisObject as? Context)?.applicationContext ?: return
                            scheduleSync(ctx, delayMs = 2500L)
                        }
                    })
                    hooked++
                }
            }
        }

        XposedBridge.log("$TAG armed in $TARGET_PKG (hooks=$hooked)")
    }

    private fun scheduleSync(ctx: Context, delayMs: Long) {
        pendingFuture?.cancel(false)
        pendingFuture = worker.schedule({
            runCatching { syncFromLocalRoomDb(ctx) }
                .onFailure { XposedBridge.log("$TAG syncFromLocalRoomDb error: $it") }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private data class TableRow(
        val id: Long,
        val name: String,
        val startEpochDay: Long,
        val endEpochDay: Long?
    )

    private data class CourseRow(
        val id: Long,
        val timetableId: Long,
        val name: String,
        val location: String,
        val color: Int,
        val teacher: String
    )

    private data class SlotRow(
        val id: Long,
        val courseId: Long,
        val dayOfWeek: Int,
        val startMinute: Int,
        val endMinute: Int,
        val recurrence: Int,
        val remark: String,
        val overridesJson: String
    )

    private data class AcademicRow(
        val id: Long,
        val timetableId: Long,
        val title: String,
        val type: Int,
        val dateEpochDay: Long,
        val timeMinute: Int?,
        val courseName: String,
        val location: String,
        val note: String
    )

    private fun findTimetableDbFile(ctx: Context): File? {
        val names = runCatching { ctx.databaseList() }.getOrNull() ?: return null
        for (n in names) {
            if (n.endsWith("-wal") || n.endsWith("-shm") || n.endsWith("-journal")) continue
            val f = ctx.getDatabasePath(n)
            if (!f.exists() || f.length() <= 0L) continue
            val hasTables = runCatching {
                SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    db.rawQuery(
                        "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ('time_tables','courses','time_slots')",
                        null
                    ).use { c -> c.moveToFirst() && c.getInt(0) >= 3 }
                }
            }.getOrDefault(false)
            if (hasTables) return f
        }
        return null
    }

    private fun syncFromLocalRoomDb(ctx: Context) {
        if (ctx.packageManager.resolveContentProvider(SAMSUNG_WATCH_AUTHORITY, 0) == null) return
        val dbFile = findTimetableDbFile(ctx) ?: return

        val tables = ArrayList<TableRow>()
        val coursesByTable = HashMap<Long, MutableList<CourseRow>>()
        val slotsByCourse = HashMap<Long, MutableList<SlotRow>>()
        val eventsByTable = HashMap<Long, MutableList<AcademicRow>>()
        val fpBuilder = StringBuilder()

        SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            fun appendStat(table: String) {
                runCatching {
                    db.rawQuery("SELECT COUNT(*), COALESCE(MAX(updatedAt), 0) FROM $table", null).use { c ->
                        if (c.moveToFirst()) fpBuilder.append(table).append(':').append(c.getInt(0)).append(':').append(c.getLong(1)).append(';')
                    }
                }
            }
            appendStat("time_tables")
            appendStat("courses")
            appendStat("time_slots")
            runCatching {
                db.rawQuery("SELECT COUNT(*), COALESCE(MAX(id), 0) FROM academic_events WHERE completed=0", null).use { c ->
                    if (c.moveToFirst()) fpBuilder.append("ev:").append(c.getInt(0)).append(':').append(c.getLong(1)).append(';')
                }
            }
            val fp = fpBuilder.toString()
            if (fp.isNotBlank() && fp == lastFingerprint) return

            db.rawQuery("SELECT id, semesterName, semesterStartEpochDay, semesterEndEpochDay FROM time_tables", null).use { c ->
                while (c.moveToNext()) {
                    val endDay = if (c.isNull(3)) null else c.getLong(3)
                    tables += TableRow(c.getLong(0), c.getString(1).orEmpty(), c.getLong(2), endDay)
                }
            }
            if (tables.isEmpty()) return

            db.rawQuery("SELECT id, timetableId, name, location, color, teacher FROM courses", null).use { c ->
                while (c.moveToNext()) {
                    val row = CourseRow(
                        id = c.getLong(0),
                        timetableId = c.getLong(1),
                        name = c.getString(2).orEmpty(),
                        location = c.getString(3).orEmpty(),
                        color = c.getLong(4).takeIf { it != 0L }?.toInt() ?: DEFAULT_COLOR,
                        teacher = c.getString(5).orEmpty()
                    )
                    coursesByTable.getOrPut(row.timetableId) { ArrayList() }.add(row)
                }
            }

            db.rawQuery(
                "SELECT id, courseId, dayOfWeek, startMinute, endMinute, recurrence, remark, overridesJson FROM time_slots",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val row = SlotRow(
                        id = c.getLong(0),
                        courseId = c.getLong(1),
                        dayOfWeek = c.getInt(2),
                        startMinute = c.getInt(3),
                        endMinute = c.getInt(4),
                        recurrence = c.getInt(5),
                        remark = c.getString(6).orEmpty(),
                        overridesJson = c.getString(7).orEmpty()
                    )
                    slotsByCourse.getOrPut(row.courseId) { ArrayList() }.add(row)
                }
            }

            runCatching {
                db.rawQuery(
                    "SELECT id, timetableId, title, type, dateEpochDay, timeMinute, courseName, location, note FROM academic_events WHERE completed=0",
                    null
                ).use { c ->
                    while (c.moveToNext()) {
                        val row = AcademicRow(
                            id = c.getLong(0),
                            timetableId = c.getLong(1),
                            title = c.getString(2).orEmpty(),
                            type = c.getInt(3),
                            dateEpochDay = c.getLong(4),
                            timeMinute = if (c.isNull(5)) null else c.getInt(5),
                            courseName = c.getString(6).orEmpty(),
                            location = c.getString(7).orEmpty(),
                            note = c.getString(8).orEmpty()
                        )
                        eventsByTable.getOrPut(row.timetableId) { ArrayList() }.add(row)
                    }
                }
            }
            lastFingerprint = fp
        }

        val cr = ctx.contentResolver
        val (calId, ownerAccount) = resolveSamsungCalendar(cr)
        val zone = ZoneId.systemDefault()
        val nowMs = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        var totalInserted = 0

        for (tt in tables) {
            val tag = "[Timetable:${tt.id}]"
            runCatching {
                cr.delete(SAMSUNG_EVENTS_URI, "description LIKE ?", arrayOf("$tag%"))
            }

            val semStart = LocalDate.ofEpochDay(tt.startEpochDay)
            val semMonday = semStart.minusDays((semStart.dayOfWeek.value - 1).toLong())
            val windowStart = maxOf(semStart, today.minusDays(7))
            val defaultEnd = today.plusDays(120)
            val windowEnd = tt.endEpochDay?.let { minOf(LocalDate.ofEpochDay(it), today.plusDays(180)) } ?: defaultEnd

            val courses = coursesByTable[tt.id].orEmpty()
            for (course in courses) {
                val slots = slotsByCourse[course.id].orEmpty()
                for (slot in slots) {
                    val cancelledDays = parseCancelledEpochDays(slot.overridesJson)
                    var d = windowStart
                    while (!d.isAfter(windowEnd)) {
                        if (d.dayOfWeek.value == slot.dayOfWeek && d.toEpochDay() !in cancelledDays) {
                            val weekNum = (ChronoUnit.DAYS.between(semMonday, d) / 7L).toInt() + 1
                            val matchesRecurrence = when (slot.recurrence) {
                                1 -> weekNum > 0 && weekNum % 2 == 1 // 单周
                                2 -> weekNum > 0 && weekNum % 2 == 0 // 双周
                                else -> weekNum >= 1 // 每周
                            }
                            if (matchesRecurrence) {
                                val startHour = (slot.startMinute / 60).coerceIn(0, 23)
                                val startMin = (slot.startMinute % 60).coerceIn(0, 59)
                                val endHour = (slot.endMinute / 60).coerceIn(0, 23)
                                val endMin = (slot.endMinute % 60).coerceIn(0, 59)
                                val startMs = d.atTime(startHour, startMin).atZone(zone).toInstant().toEpochMilli()
                                val endDate = if (slot.endMinute <= slot.startMinute) d.plusDays(1) else d
                                val endMs = endDate.atTime(endHour, endMin).atZone(zone).toInstant().toEpochMilli()

                                val desc = "$tag ${course.teacher} ${slot.remark}".trim()
                                val uid = "tt_${tt.id}_${course.id}_${d.toEpochDay()}_${slot.startMinute}"
                                val cv = buildEventCv(
                                    calId = calId,
                                    ownerAccount = ownerAccount,
                                    title = course.name.ifBlank { "课程" },
                                    location = course.location,
                                    desc = desc,
                                    startMs = startMs,
                                    endMs = endMs,
                                    tzId = zone.id,
                                    allDay = 0,
                                    color = course.color,
                                    uid = uid,
                                    nowMs = nowMs
                                )
                                if (runCatching { cr.insert(SAMSUNG_EVENTS_URI, cv) }.getOrNull() != null) {
                                    totalInserted++
                                }
                            }
                        }
                        d = d.plusDays(1)
                    }
                }
            }

            for (ev in eventsByTable[tt.id].orEmpty()) {
                val evDate = LocalDate.ofEpochDay(ev.dateEpochDay)
                if (evDate.isBefore(today.minusDays(7))) continue
                val typeText = when (ev.type) {
                    0 -> "作业"
                    1 -> "考试"
                    2 -> "实验"
                    else -> "待办"
                }
                val desc = buildString {
                    append(tag).append(" 学业待办 · ").append(typeText)
                    if (ev.courseName.isNotBlank()) append(" · ").append(ev.courseName)
                    if (ev.note.isNotBlank()) append(" · ").append(ev.note)
                }
                val startMs: Long
                val endMs: Long
                val tzId: String
                val allDay: Int
                if (ev.timeMinute != null && ev.timeMinute >= 0) {
                    val h = (ev.timeMinute / 60).coerceIn(0, 23)
                    val m = (ev.timeMinute % 60).coerceIn(0, 59)
                    startMs = evDate.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
                    endMs = startMs + 45L * 60_000L
                    tzId = zone.id
                    allDay = 0
                } else {
                    startMs = evDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                    endMs = evDate.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                    tzId = "UTC"
                    allDay = 1
                }
                val cv = buildEventCv(
                    calId = calId,
                    ownerAccount = ownerAccount,
                    title = "[$typeText] ${ev.title.ifBlank { "学业事项" }}",
                    location = ev.location,
                    desc = desc,
                    startMs = startMs,
                    endMs = endMs,
                    tzId = tzId,
                    allDay = allDay,
                    color = DEFAULT_COLOR,
                    uid = "tt_ev_${tt.id}_${ev.id}",
                    nowMs = nowMs
                )
                if (runCatching { cr.insert(SAMSUNG_EVENTS_URI, cv) }.getOrNull() != null) {
                    totalInserted++
                }
            }
        }
        XposedBridge.log("$TAG auto-synced $totalInserted course/event items into Samsung Watch Calendar")
    }

    private fun parseCancelledEpochDays(overridesJson: String): Set<Long> {
        if (overridesJson.isBlank() || overridesJson == "[]") return emptySet()
        val set = HashSet<Long>()
        runCatching {
            val arr = JSONArray(overridesJson)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optBoolean("cancelled", false) || o.optBoolean("isCancelled", false)) {
                    val day = o.optLong("dateEpochDay", Long.MIN_VALUE)
                    if (day != Long.MIN_VALUE) set += day
                }
            }
        }
        return set
    }

    private fun buildEventCv(
        calId: Long,
        ownerAccount: String,
        title: String,
        location: String,
        desc: String,
        startMs: Long,
        endMs: Long,
        tzId: String,
        allDay: Int,
        color: Int,
        uid: String,
        nowMs: Long
    ): ContentValues = ContentValues().apply {
        put("calendarId", calId.toInt())
        put("title", title)
        put("location", location)
        put("description", desc)
        put("begin", startMs)
        put("end", endMs)
        put("timeZone", tzId)
        put("allDay", allDay)
        put("color", color)
        put("hasAlarm", 0)
        put("eventUid", uid)
        put("synced", 1)
        put("organizer", ownerAccount)
        put("accessLevel", 700)
        put("eventStatus", 1)
        put("selfAttendeeStatus", 0)
        put("deleted", 0)
        put("setLunar", 0)
        put("hasAttendeeData", 0)
        put("secTimeStamp", nowMs.toString())
        put("syncCount", 0)
    }

    private fun resolveSamsungCalendar(cr: ContentResolver): Pair<Long, String> {
        runCatching {
            cr.query(
                SAMSUNG_CALENDARS_URI,
                arrayOf("_id", "ownerAccount"),
                "visible=1 AND calendar_access_level>=600",
                null,
                "_id ASC"
            )?.use { c ->
                if (c.moveToFirst()) {
                    return c.getLong(0) to (c.getString(1)?.takeIf { it.isNotBlank() } ?: "My calendar")
                }
            }
        }
        return 1L to "My calendar"
    }
}
