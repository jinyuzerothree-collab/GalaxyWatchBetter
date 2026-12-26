package com.watchbetter.hook

import android.content.AttributionSource
import android.content.ContentProvider
import android.content.Context
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import com.watchbetter.WatchBetterPrefs
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import org.json.JSONArray
import java.lang.reflect.Member
import java.lang.reflect.Modifier
import java.util.Calendar
import java.util.Locale

/**
 * 三星手表原生日程 (com.samsung.android.calendar) 权限放行 Hook
 * + 三星手表原生提醒 (com.samsung.android.app.reminder) Room 原生写入/覆盖/闹钟刷新桥接 Hook。
 *
 * 逆向 WatchReminder 1.4.01.6000 实测：
 * - `ReminderProvider.insert/update/delete` 均为返回 null/0 的空实现；
 * - 实际数据落在进程内 Room (`ReminderDatabase` / `reminder.db`)，由 `ReminderDao.k(Reminder)` 写入、
 *   `q.E(dao, uuids)` 删除、`q3.f.a.f()` 清内存缓存、`ReminderProvider.call("updateList")` 刷新列表/磁贴/精确闹钟、
 *   `CommandProvider.call("register_alarm")` 补挂 JobScheduler 闹钟任务。
 */
object SamsungCalendarHook {

    const val TARGET_PACKAGE = "com.samsung.android.calendar"
    const val REMINDER_PACKAGE = "com.samsung.android.app.reminder"
    const val METHOD_WB_UPSERT_REMINDERS = "wb_upsert_reminders"
    const val METHOD_WB_LIST_ACTIVE_REMINDERS = "wb_list_active_reminders"

    private const val TAG = "WatchBetter/CalHook"
    private const val AUTHORITY = "com.samsung.android.calendar.watch"
    private const val PROVIDER_CLASS = "com.samsung.android.app.calendar.databases.WatchCalendarProvider"
    private const val REMINDER_PROVIDER_CLASS = "com.samsung.android.app.reminder.data.provider.ReminderProvider"
    private const val READ_PERM = "com.samsung.android.calendar.permission.READ"
    private const val WRITE_PERM = "com.samsung.android.calendar.permission.WRITE"

    private val ALLOWED_WRITERS = setOf(
        "com.hufeng943.timetable",
        "com.watchbetter",
        "dev.watchtweaks"
    )

    private val ALLOWED_REMINDER_WRITERS = setOf(
        "com.watchbetter",
        "dev.watchtweaks",
        "com.hufeng943.timetable",
        "com.samsung.android.wear.shealth"
    )

    fun handleSystemServer(lpparam: LoadPackageParam) {
        if (lpparam.packageName != "android") return
        val helperCls = XposedHelpers.findClassIfExists(
            "com.android.server.am.ContentProviderHelper",
            lpparam.classLoader
        ) ?: return
        try {
            XposedBridge.hookAllMethods(
                helperCls,
                "checkContentProviderPermission",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val cpi = param.args.firstOrNull { it is ProviderInfo } as? ProviderInfo ?: return
                        val auth = cpi.authority ?: return
                        val isCalendar = auth == AUTHORITY
                        val isReminder = auth.startsWith("com.samsung.android.app.reminder")
                        if (!isCalendar && !isReminder) return
                        if (isCalendar && !WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SAMSUNG_CALENDAR_BRIDGE, true)) {
                            return
                        }
                        val allowSet = if (isReminder) ALLOWED_REMINDER_WRITERS else ALLOWED_WRITERS
                        if (isAllowedSystemServerCaller(param.thisObject, param.args, allowSet)) {
                            param.result = null
                        }
                    }
                }
            )
            XposedBridge.log("$TAG system_server ContentProviderHelper hooked")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG system_server hook failed: $t")
        }
    }

    fun handle(lpparam: LoadPackageParam) {
        if (lpparam.packageName != TARGET_PACKAGE) return
        if (!WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SAMSUNG_CALENDAR_BRIDGE, true)) {
            XposedBridge.log("$TAG disabled by user pref")
            return
        }

        var armed = 0
        for (methodName in listOf("enforceWritePermissionInner", "enforceReadPermissionInner")) {
            try {
                XposedBridge.hookAllMethods(
                    ContentProvider::class.java,
                    methodName,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val provider = param.thisObject as? ContentProvider ?: return
                            if (provider.javaClass.name != PROVIDER_CLASS) return
                            if (!WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SAMSUNG_CALENDAR_BRIDGE, true)) return
                            val callerPkg = extractCallerPackage(provider, param.args, ALLOWED_WRITERS)
                            if (callerPkg != null && callerPkg in ALLOWED_WRITERS) {
                                param.result = 0
                            }
                        }
                    }
                )
                armed++
            } catch (t: Throwable) {
                XposedBridge.log("$TAG hook $methodName failed: $t")
            }
        }

        try {
            XposedBridge.hookAllMethods(
                ContentProvider::class.java,
                "checkPermission",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val provider = param.thisObject as? ContentProvider ?: return
                        if (provider.javaClass.name != PROVIDER_CLASS) return
                        if (!WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SAMSUNG_CALENDAR_BRIDGE, true)) return
                        val perm = param.args.firstOrNull() as? String ?: return
                        if (perm != WRITE_PERM && perm != READ_PERM) return
                        val callerPkg = extractCallerPackage(provider, param.args, ALLOWED_WRITERS)
                        if (callerPkg != null && callerPkg in ALLOWED_WRITERS) {
                            param.result = 0
                        }
                    }
                }
            )
            armed++
        } catch (t: Throwable) {
            XposedBridge.log("$TAG hook checkPermission failed: $t")
        }

        XposedBridge.log("$TAG armed ($armed hooks) for $ALLOWED_WRITERS")
    }

    /**
     * 挂钩三星手表原生提醒 (`com.samsung.android.app.reminder`)：
     * 1. 放行 WatchBetter 访问 ReminderProvider / CommandProvider 的权限校验；
     * 2. 在 `ReminderProvider.call()` 中注入 `wb_upsert_reminders`，直接调用 WatchReminder 原生 Room DAO
     *    执行去重覆盖写入 + 缓存失效 + 磁贴/界面刷新 + 精确闹钟重排。
     */
    fun handleReminder(lpparam: LoadPackageParam) {
        if (lpparam.packageName != REMINDER_PACKAGE) return
        var armed = 0
        for (methodName in listOf("enforceWritePermissionInner", "enforceReadPermissionInner", "checkPermission")) {
            try {
                XposedBridge.hookAllMethods(
                    ContentProvider::class.java,
                    methodName,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val provider = param.thisObject as? ContentProvider ?: return
                            val uid = Binder.getCallingUid()
                            if (uid == 0 || uid == 2000) {
                                param.result = 0
                                return
                            }
                            val callerPkg = extractCallerPackage(provider, param.args, ALLOWED_REMINDER_WRITERS)
                            if (callerPkg != null && callerPkg in ALLOWED_REMINDER_WRITERS) {
                                param.result = 0
                            }
                        }
                    }
                )
                armed++
            } catch (t: Throwable) {
                XposedBridge.log("$TAG reminder hook $methodName failed: $t")
            }
        }

        try {
            val providerCls = XposedHelpers.findClassIfExists(REMINDER_PROVIDER_CLASS, lpparam.classLoader)
            if (providerCls != null) {
                XposedHelpers.findAndHookMethod(
                    providerCls,
                    "call",
                    String::class.java,
                    String::class.java,
                    Bundle::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val method = param.args.getOrNull(0) as? String ?: return
                            if (method != METHOD_WB_UPSERT_REMINDERS && method != METHOD_WB_LIST_ACTIVE_REMINDERS) {
                                return
                            }
                            val provider = param.thisObject as? ContentProvider ?: return
                            val uid = Binder.getCallingUid()
                            val callerPkg = extractCallerPackage(provider, param.args, ALLOWED_REMINDER_WRITERS)
                            if (uid != 0 && uid != 2000 && (callerPkg == null || callerPkg !in ALLOWED_REMINDER_WRITERS)) {
                                XposedBridge.log("$TAG reminder call $method rejected caller=$callerPkg uid=$uid")
                                return
                            }
                            val ctx = provider.context ?: return
                            val token = Binder.clearCallingIdentity()
                            try {
                                val extras = param.args.getOrNull(2) as? Bundle
                                param.result = if (method == METHOD_WB_LIST_ACTIVE_REMINDERS) {
                                    listActiveWatchRemindersNative(lpparam.classLoader, provider, param.method, ctx)
                                } else {
                                    val json = extras?.getString("reminders_json").orEmpty()
                                    upsertWatchRemindersNative(lpparam.classLoader, provider, param.method, ctx, json)
                                }
                            } finally {
                                Binder.restoreCallingIdentity(token)
                            }
                        }
                    }
                )
                armed++
            } else {
                XposedBridge.log("$TAG ReminderProvider class not found")
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG hook ReminderProvider.call failed: $t")
        }

        XposedBridge.log("$TAG reminder armed ($armed hooks) for $ALLOWED_REMINDER_WRITERS")
    }

    private data class ExistingReminderInfo(
        val uuid: String,
        val firstLineNorm: String,
        val fullText: String,
        val hour: Int,
        val minute: Int,
        val isWbOwned: Boolean
    )

    private fun resolveInitializedReminderDao(
        cl: ClassLoader,
        provider: ContentProvider,
        callMethod: Member,
        context: Context
    ): Any {
        // 必须先初始化 r3.l 管理器（其构造会执行 reminderDao.l(contentsDao, alarmDao, spaceDao, syncDirtyFieldDao)）
        val initMgr = runCatching {
            val b2a = XposedHelpers.findClass("b2.a", cl)
            XposedHelpers.callStaticMethod(b2a, "L0", context)
        }
        if (initMgr.isFailure) {
            runCatching {
                XposedBridge.invokeOriginalMethod(callMethod, provider, arrayOf("updateList", null, null))
            }
        }

        val dbCls = XposedHelpers.findClass("com.samsung.android.app.reminder.room.ReminderDatabase", cl)
        val db = runCatching {
            XposedHelpers.callStaticMethod(dbCls, "l", context)
        }.getOrElse {
            val factory = dbCls.declaredMethods.firstOrNull { m ->
                Modifier.isStatic(m.modifiers) &&
                    m.parameterTypes.size == 1 &&
                    Context::class.java.isAssignableFrom(m.parameterTypes[0]) &&
                    dbCls.isAssignableFrom(m.returnType)
            } ?: throw IllegalStateException("ReminderDatabase.getInstance not found")
            factory.isAccessible = true
            factory.invoke(null, context)
        } ?: throw IllegalStateException("ReminderDatabase instance is null")

        val reminderCls = XposedHelpers.findClass("com.samsung.android.app.reminder.model.type.Reminder", cl)
        val directDao = runCatching { XposedHelpers.callMethod(db, "t") }.getOrNull()
        if (directDao != null && hasInsertReminderMethod(directDao.javaClass, reminderCls)) {
            return directDao
        }
        for (m in db.javaClass.methods) {
            if (m.parameterTypes.isEmpty() && !Modifier.isStatic(m.modifiers)) {
                val rt = m.returnType
                if (hasInsertReminderMethod(rt, reminderCls)) {
                    m.isAccessible = true
                    val candidate = m.invoke(db)
                    if (candidate != null) return candidate
                }
            }
        }
        throw IllegalStateException("ReminderDao not found on ${db.javaClass.name}")
    }

    private fun hasInsertReminderMethod(cls: Class<*>, reminderCls: Class<*>): Boolean {
        return runCatching {
            cls.getMethod("k", reminderCls).returnType == Int::class.javaPrimitiveType
        }.getOrDefault(false)
    }

    private fun queryActiveReminders(dao: Any): List<Any> {
        val daoCls = dao.javaClass
        val direct = runCatching {
            XposedHelpers.callStaticMethod(daoCls, "R", dao, 1, "")
        }.getOrNull() as? List<*>
        if (direct != null) return direct.filterNotNull()

        val method = daoCls.declaredMethods.firstOrNull { m ->
            Modifier.isStatic(m.modifiers) &&
                m.parameterTypes.size == 3 &&
                m.parameterTypes[0].isAssignableFrom(daoCls) &&
                m.parameterTypes[1] == Int::class.javaPrimitiveType &&
                m.parameterTypes[2] == String::class.java &&
                List::class.java.isAssignableFrom(m.returnType)
        } ?: return emptyList()
        method.isAccessible = true
        return (method.invoke(null, dao, 1, "") as? List<*>)?.filterNotNull().orEmpty()
    }

    private fun deleteRemindersByUuid(dao: Any, uuids: List<String>) {
        if (uuids.isEmpty()) return
        val daoCls = dao.javaClass
        val ok = runCatching {
            XposedHelpers.callStaticMethod(daoCls, "E", dao, uuids)
            true
        }.getOrDefault(false)
        if (!ok) {
            runCatching {
                val m = daoCls.declaredMethods.firstOrNull {
                    Modifier.isStatic(it.modifiers) &&
                        it.parameterTypes.size == 2 &&
                        it.parameterTypes[0].isAssignableFrom(daoCls) &&
                        List::class.java.isAssignableFrom(it.parameterTypes[1]) &&
                        it.returnType == Int::class.javaPrimitiveType
                }
                if (m != null) {
                    m.isAccessible = true
                    m.invoke(null, dao, uuids)
                }
            }
        }
    }

    private fun invalidateReminderCache(cl: ClassLoader, deletedUuids: List<String> = emptyList()) {
        runCatching {
            val cacheHolder = XposedHelpers.findClassIfExists("q3.f", cl) ?: return
            val cache = runCatching { XposedHelpers.getStaticObjectField(cacheHolder, "a") }.getOrNull()
                ?: cacheHolder.declaredFields.firstOrNull { Modifier.isStatic(it.modifiers) }?.let { f ->
                    f.isAccessible = true
                    f.get(null)
                }
                ?: return
            if (deletedUuids.isNotEmpty()) {
                runCatching { XposedHelpers.callMethod(cache, "e", ArrayList(deletedUuids)) }
            }
            XposedHelpers.callMethod(cache, "f")
        }
    }

    private fun listActiveWatchRemindersNative(
        cl: ClassLoader,
        provider: ContentProvider,
        callMethod: Member,
        context: Context
    ): Bundle {
        val out = Bundle()
        return runCatching {
            val dao = resolveInitializedReminderDao(cl, provider, callMethod, context)
            val active = queryActiveReminders(dao)
            val titles = ArrayList<String>()
            for (rem in active) {
                val contents = runCatching { XposedHelpers.callMethod(rem, "getContents") as? List<*> }.getOrNull()
                val firstText = contents?.mapNotNull {
                    runCatching { XposedHelpers.callMethod(it, "getText") as? String }.getOrNull()
                }?.firstOrNull { it.isNotBlank() }?.lineSequence()?.firstOrNull()?.trim().orEmpty()
                val alarm = runCatching { XposedHelpers.callMethod(rem, "getAlarmTime") }.getOrNull()
                val remindMs = if (alarm != null) {
                    runCatching { XposedHelpers.callMethod(alarm, "getRemindTime") as? Long }.getOrNull() ?: 0L
                } else 0L
                val rrule = if (alarm != null) {
                    runCatching { XposedHelpers.callMethod(alarm, "getRRule") as? String }.getOrNull().orEmpty()
                } else ""
                titles.add("$firstText | ms=$remindMs | rrule=$rrule")
            }
            out.putBoolean("ok", true)
            out.putInt("count", active.size)
            out.putStringArrayList("items", titles)
            out
        }.getOrElse { t ->
            XposedBridge.log("$TAG listActiveWatchRemindersNative failed: $t")
            out.putBoolean("ok", false)
            out.putString("error", t.toString())
            out
        }
    }

    private fun upsertWatchRemindersNative(
        cl: ClassLoader,
        provider: ContentProvider,
        callMethod: Member,
        context: Context,
        remindersJson: String
    ): Bundle {
        val out = Bundle()
        return runCatching {
            val arr = JSONArray(remindersJson)
            if (arr.length() == 0) {
                out.putBoolean("ok", false)
                out.putString("error", "empty reminders_json")
                return out
            }

            val dao = resolveInitializedReminderDao(cl, provider, callMethod, context)
            val reminderCls = XposedHelpers.findClass("com.samsung.android.app.reminder.model.type.Reminder", cl)
            val contentsCls = XposedHelpers.findClass("com.samsung.android.app.reminder.model.type.Contents", cl)
            val alarmTimeCls = XposedHelpers.findClass("com.samsung.android.app.reminder.model.type.AlarmTime", cl)

            // 1. 扫描现有活跃提醒，用于同名或 WatchBetter 时段重合（±30分钟内）自动覆盖
            val existing = mutableListOf<ExistingReminderInfo>()
            for (rem in queryActiveReminders(dao)) {
                val uuid = runCatching { XposedHelpers.callMethod(rem, "getUuid") as? String }.getOrNull() ?: continue
                val contents = runCatching { XposedHelpers.callMethod(rem, "getContents") as? List<*> }.getOrNull()
                val texts = contents?.mapNotNull {
                    runCatching { XposedHelpers.callMethod(it, "getText") as? String }.getOrNull()?.trim()
                }?.filter { it.isNotEmpty() }.orEmpty()
                val fullText = texts.joinToString("\n")
                val firstLine = fullText.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                val isWbOwned = fullText.contains("· 体检") || fullText.contains("体检建议") || fullText.contains("体检报告建议")

                var h = -1
                var m = -1
                val alarm = runCatching { XposedHelpers.callMethod(rem, "getAlarmTime") }.getOrNull()
                if (alarm != null) {
                    val ms = runCatching { XposedHelpers.callMethod(alarm, "getRemindTime") as? Long }.getOrNull()
                        ?: runCatching { XposedHelpers.callMethod(alarm, "getAlertTime") as? Long }.getOrNull()
                        ?: 0L
                    if (ms > 0L) {
                        val cal = Calendar.getInstance().apply { timeInMillis = ms }
                        h = cal.get(Calendar.HOUR_OF_DAY)
                        m = cal.get(Calendar.MINUTE)
                    }
                }
                existing.add(
                    ExistingReminderInfo(
                        uuid = uuid,
                        firstLineNorm = normalizeTitle(firstLine),
                        fullText = fullText,
                        hour = h,
                        minute = m,
                        isWbOwned = isWbOwned
                    )
                )
            }

            data class IncomingItem(
                val title: String,
                val detail: String,
                val durationDays: Int,
                val triggerMs: Long,
                val hour: Int,
                val minute: Int,
                val wasOverwrite: Boolean
            )

            val incomingList = ArrayList<IncomingItem>(arr.length())
            val uuidsToDelete = LinkedHashSet<String>()
            val now = System.currentTimeMillis()

            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val title = o.optString("title").trim()
                if (title.isEmpty()) continue
                val detail = o.optString("detail").trim()
                val durationDays = o.optInt("durationDays", 5).coerceIn(1, 30)
                val hour = o.optInt("hour", 9).coerceIn(0, 23)
                val minute = o.optInt("minute", 0).coerceIn(0, 59)
                val rawTriggerMs = o.optLong("triggerMs", 0L)
                val safeTriggerMs = if (rawTriggerMs > now + 15_000L) rawTriggerMs else now + 60_000L
                val normNew = normalizeTitle(title)

                val matched = existing.filter { old ->
                    old.firstLineNorm == normNew ||
                        (old.isWbOwned && old.hour >= 0 && isTimeOverlap(old.hour, old.minute, hour, minute, 30))
                }
                for (hit in matched) {
                    uuidsToDelete.add(hit.uuid)
                }
                existing.removeAll(matched.toSet())
                incomingList.add(
                    IncomingItem(
                        title = title,
                        detail = detail,
                        durationDays = durationDays,
                        triggerMs = safeTriggerMs,
                        hour = hour,
                        minute = minute,
                        wasOverwrite = matched.isNotEmpty()
                    )
                )
            }

            // 2. 删除重合旧提醒（含 alarm_event / contents 等关联表），绝不残留重复项
            if (uuidsToDelete.isNotEmpty()) {
                deleteRemindersByUuid(dao, uuidsToDelete.toList())
            }

            // 3. 原生构造 Reminder + Contents(TEXT=1) + AlarmTime(含 FREQ=DAILY;COUNT=N 与 eventStatus=1) 并写入 Room
            var added = 0
            var overwritten = 0
            val insertedUuids = ArrayList<String>()

            for (item in incomingList) {
                val rem = XposedHelpers.newInstance(reminderCls)
                val uuid = XposedHelpers.callMethod(rem, "getUuid") as String
                val shortTitle = item.title.trim().take(12)
                val bodyText = "$shortTitle · 体检"

                // 本地提醒 (groupType=0) 在 WatchReminder 中使用 ContentsType.TEXT = 1
                val content = XposedHelpers.newInstance(contentsCls, -1, uuid, 1, bodyText, false)
                XposedHelpers.callMethod(rem, "setContents", content)

                val alarm = XposedHelpers.newInstance(alarmTimeCls, uuid, item.triggerMs)
                if (item.durationDays > 1) {
                    XposedHelpers.callMethod(alarm, "setRRuleAndRepeatType", "FREQ=DAILY;COUNT=${item.durationDays}")
                }
                XposedHelpers.callMethod(alarm, "activateAlarmInfo", false)
                XposedHelpers.callMethod(rem, "setAlarmTime", alarm)

                val insertedId = (XposedHelpers.callMethod(dao, "k", rem) as? Number)?.toInt() ?: 0
                if (insertedId > 0) {
                    insertedUuids.add(uuid)
                    if (item.wasOverwrite) overwritten++ else added++
                }
            }

            // 4. 清内存缓存 + 触发原厂 updateList（刷新列表/磁贴/复杂功能 + 立即重排下一精确闹钟）+ register_alarm
            invalidateReminderCache(cl, uuidsToDelete.toList())
            runCatching {
                XposedBridge.invokeOriginalMethod(callMethod, provider, arrayOf("updateList", null, null))
            }
            runCatching {
                val alarmBundle = Bundle().apply {
                    putInt("register_alarm_key_latency", 100)
                    putBoolean("register_alarm_key_set_time_alarm", true)
                    putBoolean("register_alarm_key_set_geo_fence_alarm", false)
                    putBoolean("register_alarm_key_reactive_only", false)
                }
                context.contentResolver.call(
                    Uri.parse("content://com.samsung.android.app.reminder.command"),
                    "register_alarm",
                    null,
                    alarmBundle
                )
            }

            XposedBridge.log("$TAG native reminder upsert done: added=$added overwritten=$overwritten deleted=${uuidsToDelete.size}")
            out.putBoolean("ok", (added + overwritten) > 0)
            out.putInt("added", added)
            out.putInt("overwritten", overwritten)
            out.putInt("deleted", uuidsToDelete.size)
            out.putStringArrayList("uuids", insertedUuids)
            out
        }.getOrElse { t ->
            XposedBridge.log("$TAG upsertWatchRemindersNative failed: ${t.stackTraceToString()}")
            out.putBoolean("ok", false)
            out.putString("error", "${t.javaClass.simpleName}: ${t.message}")
            out
        }
    }

    private fun normalizeTitle(raw: String): String =
        raw.lowercase(Locale.ROOT).replace(Regex("[\\s:：·,，。!！?？\\-_]+"), "")

    private fun isTimeOverlap(h1: Int, m1: Int, h2: Int, m2: Int, thresholdMin: Int = 30): Boolean {
        val t1 = h1 * 60 + m1
        val t2 = h2 * 60 + m2
        val diff = kotlin.math.abs(t1 - t2)
        return minOf(diff, 1440 - diff) <= thresholdMin
    }

    private fun isAllowedSystemServerCaller(helper: Any?, args: Array<Any?>, allowSet: Set<String>): Boolean {
        for (arg in args) {
            if (arg is String && arg in allowSet) return true
        }
        val uid = args.getOrNull(2) as? Int ?: Binder.getCallingUid()
        if (uid == 0 || uid == 2000) return true
        if (uid <= 0) return false
        return runCatching {
            val ams = helper?.let { XposedHelpers.getObjectField(it, "mService") } ?: return false
            val ctx = XposedHelpers.getObjectField(ams, "mContext") as? Context ?: return false
            val pkgs = ctx.packageManager.getPackagesForUid(uid)
            pkgs?.any { it in allowSet } == true
        }.getOrDefault(false)
    }

    private fun extractCallerPackage(
        provider: ContentProvider,
        args: Array<Any?>,
        allowSet: Set<String>
    ): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            for (arg in args) {
                if (arg is AttributionSource) {
                    val p = arg.packageName
                    if (!p.isNullOrBlank()) return p
                }
            }
        }
        for (arg in args) {
            if (arg is String && arg in allowSet) return arg
        }
        runCatching { provider.callingPackage }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching {
            val ctx = provider.context ?: return null
            val pkgs = ctx.packageManager.getPackagesForUid(Binder.getCallingUid())
            pkgs?.firstOrNull { it in allowSet }
        }.getOrNull()
    }
}
