package com.watchbetter.companion.hook

import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 课程表手机端 (`com.hufeng943.timetable`) 零改包自动同步小米日程 Hook：
 *
 * 挂钩 `CourseReminderScheduler.schedule(Context, List<Timetable>)`（每次新增/修改/删除/导入课程后均会触发），
 * 1.5 秒防抖并在后台线程校验日历权限与内容指纹后，自动调用 App 自带的 `SystemCalendarSync.INSTANCE.sync(ctx, timetable)`，
 * 将课程与学业待办无缝写入手机系统日历（小米日程自动实时呈现），无需手动重复导出。
 */
object TimetablePhoneHook {

    const val TARGET_PKG = "com.hufeng943.timetable"
    private const val TAG = "WBCompanion/TimetablePhone"

    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "WB-TimetablePhoneSync").apply { isDaemon = true }
    }
    @Volatile private var pendingFuture: ScheduledFuture<*>? = null
    @Volatile private var lastSyncedHash: Int = 0

    fun handle(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        val schedCls = XposedHelpers.findClassIfExists(
            "com.hufeng943.timetable.reminder.CourseReminderScheduler",
            cl
        )
        if (schedCls == null) {
            XposedBridge.log("$TAG CourseReminderScheduler not found in $TARGET_PKG")
            return
        }

        val hooks = XposedBridge.hookAllMethods(schedCls, "schedule", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val ctx = (param.args.getOrNull(0) as? Context)?.applicationContext ?: return
                val list = param.args.getOrNull(1) as? List<*> ?: return
                if (list.isEmpty()) return
                val snapshot = ArrayList<Any>(list.size)
                for (item in list) {
                    if (item != null) snapshot.add(item)
                }
                if (snapshot.isEmpty()) return
                scheduleCalendarSync(ctx, cl, snapshot)
            }
        })
        XposedBridge.log("$TAG armed on CourseReminderScheduler.schedule (x${hooks.size})")
    }

    private fun scheduleCalendarSync(ctx: Context, cl: ClassLoader, timetables: List<Any>) {
        val fp = timetables.hashCode()
        if (fp == lastSyncedHash) return

        pendingFuture?.cancel(false)
        pendingFuture = scheduler.schedule({
            try {
                val syncCls = XposedHelpers.findClassIfExists(
                    "com.hufeng943.timetable.calendar.SystemCalendarSync",
                    cl
                ) ?: return@schedule
                val instance = runCatching {
                    XposedHelpers.getStaticObjectField(syncCls, "INSTANCE")
                }.getOrNull() ?: return@schedule

                val hasPerm = runCatching {
                    XposedHelpers.callMethod(instance, "hasPermission", ctx) as? Boolean ?: false
                }.getOrDefault(false)
                if (!hasPerm) {
                    XposedBridge.log("$TAG calendar permission not granted yet; skipped auto-sync to Xiaomi Calendar")
                    return@schedule
                }

                var syncedTables = 0
                for (tt in timetables) {
                    runCatching {
                        XposedHelpers.callMethod(instance, "sync", ctx, tt)
                        syncedTables++
                    }.onFailure { err ->
                        XposedBridge.log("$TAG SystemCalendarSync.sync failed: $err")
                    }
                }
                if (syncedTables > 0) {
                    lastSyncedHash = fp
                    XposedBridge.log("$TAG auto-synced $syncedTables timetable(s) to Xiaomi Calendar")
                }
            } catch (t: Throwable) {
                XposedBridge.log("$TAG scheduleCalendarSync error: $t")
            }
        }, 1500L, TimeUnit.MILLISECONDS)
    }
}
