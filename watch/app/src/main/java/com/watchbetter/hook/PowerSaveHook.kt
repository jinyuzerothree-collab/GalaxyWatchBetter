package com.watchbetter.hook

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.watchbetter.WatchBetterPrefs
import com.watchbetter.service.PowerSaveController
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.lang.reflect.Proxy

/**
 * 三星手表「设置 -> 电池 / 省电模式」原生选项注入与纯黑数字表盘锁定 Hook（归属 WatchBetter）：
 *
 * 1. 彻底移除所有底部悬浮绿色胶囊！改为在系统电池/省电设置（`com.samsung.android.batterysavingsettings`
 *    以及含电池/省电项的 `PreferenceFragmentCompat` / `PreferenceScreen`）内部原生注入两条标准 `SwitchPreferenceCompat` 行：
 *    - 「让你的使用更省电」
 *    - 「日常省电」
 * 2. 严格限定仅在电池/省电相关页面注入，绝不污染普通设置页面；
 * 3. 开启「让你的使用更省电」后锁定纯黑大数字表盘。
 */
object PowerSaveHook {

    private const val TAG = "WatchBetter/PowerSaveHook"
    private const val PREF_KEY_ULTRA = "wb_ultra_power_save_pref"
    private const val PREF_KEY_DAILY = "wb_daily_power_save_pref"
    private const val PREF_KEY_HOME_BETTER = "wb_settings_home_better"
    private const val PREF_KEY_HOME_TWEAKS = "wb_settings_home_tweaks"
    private const val PKG_WATCH_TWEAKS = "dev.watchtweaks"
    private const val TAG_ULTRA_ROW = "wb_ultra_row"
    private const val TAG_DAILY_ROW = "wb_daily_row"

    const val PKG_BATTERY_SAVING = "com.samsung.android.batterysavingsettings"
    const val PKG_WEAR_SETTINGS = "com.google.android.apps.wearable.settings"
    const val PKG_ANDROID_SETTINGS = "com.android.settings"

    private val inflatingGuard = ThreadLocal<Boolean>()
    @Volatile private var lastToastAt = 0L
    @Volatile private var cachedPsmLayoutId = -1
    @Volatile private var cachedContainerId = -1

    fun handleSettings(lpparam: LoadPackageParam) {
        hookSettingsPreferenceInjection(lpparam)
        hookWatchFaceHardLock(lpparam)
        XposedBridge.log("$TAG armed in settings pkg=${lpparam.packageName} (native rows only, zero overlay pill)")
    }

    fun handleSysUi(lpparam: LoadPackageParam) {
        hookWatchFaceHardLock(lpparam)
        XposedBridge.log("$TAG armed in sysui pkg=${lpparam.packageName}")
    }

    private fun isUltraSaveActive(): Boolean =
        WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_ULTRA_POWER_SAVE_ACTIVE, false)

    private fun isUltraEnhanceEnabled(): Boolean =
        WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_ULTRA_ENHANCE_ENABLED, false)

    private fun isDailySaveActive(): Boolean =
        WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_DAILY_POWER_SAVE, false)

    private fun hookSettingsPreferenceInjection(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        if (lpparam.packageName == PKG_BATTERY_SAVING) {
            hookNativeBatterySavingApp(cl)
        }
        val pfcCls = XposedHelpers.findClassIfExists("androidx.preference.PreferenceFragmentCompat", cl)
        if (pfcCls != null) {
            // 仅 Hook 具体方法（onCreatePreferences 在 PreferenceFragmentCompat 为 abstract，Hook 会抛 IllegalArgumentException）
            for (method in listOf("setPreferenceScreen", "onResume")) {
                runCatching {
                    XposedBridge.hookAllMethods(pfcCls, method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val frag = param.thisObject ?: return
                            runCatching {
                                val screen = XposedHelpers.callMethod(frag, "getPreferenceScreen") ?: return
                                val act = runCatching { XposedHelpers.callMethod(frag, "getActivity") as? Activity }.getOrNull()
                                val ctx = runCatching { XposedHelpers.callMethod(frag, "getContext") as? Context }.getOrNull()
                                    ?: act ?: return
                                if (lpparam.packageName == PKG_WEAR_SETTINGS || lpparam.packageName == PKG_ANDROID_SETTINGS) {
                                    runCatching { injectModuleHomeEntriesIfMainSettings(cl, ctx, screen) }
                                        .onFailure { XposedBridge.log("$TAG injectModuleHomeEntries failed: $it") }
                                }
                                if (!isBatteryOrPowerScreen(lpparam.packageName, frag, act, screen)) return
                                injectOrSyncPowerSavePrefs(cl, ctx, screen)
                            }
                        }
                    })
                }.onFailure {
                    XposedBridge.log("$TAG hook $method failed: $it")
                }
            }
        }
    }

    private fun hookNativeBatterySavingApp(cl: ClassLoader) {
        // 1) 在 layout/battery_psm_item_view 膨胀时，直接往 id/container_power_saving 注入两条三星原厂 bss_switch_layout 开关行
        runCatching {
            XposedHelpers.findAndHookMethod(
                LayoutInflater::class.java,
                "inflate",
                Int::class.javaPrimitiveType,
                ViewGroup::class.java,
                Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (inflatingGuard.get() == true) return
                        val resId = param.args.getOrNull(0) as? Int ?: return
                        val inflated = param.result as? View ?: return
                        val ctx = inflated.context ?: return
                        var psmLayoutId = cachedPsmLayoutId
                        if (psmLayoutId == -1) {
                            psmLayoutId = ctx.resources.getIdentifier("battery_psm_item_view", "layout", PKG_BATTERY_SAVING)
                            cachedPsmLayoutId = psmLayoutId
                        }
                        if (psmLayoutId == 0 || resId != psmLayoutId) return
                        var containerId = cachedContainerId
                        if (containerId == -1) {
                            containerId = ctx.resources.getIdentifier("container_power_saving", "id", PKG_BATTERY_SAVING)
                            cachedContainerId = containerId
                        }
                        val container = (if (containerId != 0) inflated.findViewById<View>(containerId) else inflated) as? LinearLayout
                            ?: return
                        injectNativeBssRowsIfNeeded(ctx, container)
                    }
                }
            )
        }.onFailure {
            XposedBridge.log("$TAG hook LayoutInflater.inflate failed: $it")
        }

        // 2) 兜底：BatteryMainActivity.onResume 时检查并同步状态
        val bmaCls = XposedHelpers.findClassIfExists(
            "com.samsung.android.batterysavingsettings.battery.view.BatteryMainActivity",
            cl
        )
        if (bmaCls != null) {
            runCatching {
                XposedBridge.hookAllMethods(bmaCls, "onResume", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? Activity ?: return
                        val decor = act.window?.decorView ?: return
                        decor.postDelayed({
                            runCatching {
                                val containerId = act.resources.getIdentifier("container_power_saving", "id", PKG_BATTERY_SAVING)
                                if (containerId == 0) return@runCatching
                                val container = decor.findViewById<LinearLayout>(containerId) ?: return@runCatching
                                injectNativeBssRowsIfNeeded(act, container)
                            }
                        }, 180L)
                    }
                })
            }.onFailure {
                XposedBridge.log("$TAG hook BatteryMainActivity.onResume failed: $it")
            }
        }
    }

    private fun injectNativeBssRowsIfNeeded(ctx: Context, container: LinearLayout) {
        val bssSwitchLayoutId = ctx.resources.getIdentifier("bss_switch_layout", "layout", PKG_BATTERY_SAVING)
        val titleId = ctx.resources.getIdentifier("switch_title", "id", PKG_BATTERY_SAVING)
        val descId = ctx.resources.getIdentifier("switch_description", "id", PKG_BATTERY_SAVING)
        val widgetId = ctx.resources.getIdentifier("switch_widget", "id", PKG_BATTERY_SAVING)
        if (bssSwitchLayoutId == 0 || titleId == 0 || widgetId == 0) {
            XposedBridge.log("$TAG missing bss_switch_layout ids: layout=$bssSwitchLayoutId title=$titleId widget=$widgetId")
            return
        }

        val ultraOn = isUltraEnhanceEnabled()
        val dailyOn = isDailySaveActive()

        val psmDescId = ctx.resources.getIdentifier("psm_description_text", "id", PKG_BATTERY_SAVING)
        val descView = if (psmDescId != 0) container.findViewById<View>(psmDescId) else null
        var insertIdx = if (descView != null && descView.parent === container) {
            container.indexOfChild(descView)
        } else {
            container.childCount
        }

        val existingUltra = container.findViewWithTag<View>(TAG_ULTRA_ROW)
        val existingDaily = container.findViewWithTag<View>(TAG_DAILY_ROW)

        if (existingUltra != null) {
            existingUltra.findViewById<CompoundButton>(widgetId)?.isChecked = ultraOn
        }
        if (existingDaily != null) {
            existingDaily.findViewById<CompoundButton>(widgetId)?.isChecked = dailyOn
        }

        if (existingUltra == null && existingDaily == null) {
            val ultraRow = inflateBssRow(
                ctx = ctx,
                container = container,
                layoutId = bssSwitchLayoutId,
                titleId = titleId,
                descId = descId,
                widgetId = widgetId,
                rowTag = TAG_ULTRA_ROW,
                title = "让你的使用更省电",
                desc = "省电时锁纯黑表盘并冻结三方后台",
                initialChecked = ultraOn,
                onToggle = { nextVal ->
                    dispatchToggle(ctx, PowerSaveController.ACTION_TOGGLE_ULTRA_ENHANCE, nextVal)
                }
            )
            val dailyRow = inflateBssRow(
                ctx = ctx,
                container = container,
                layoutId = bssSwitchLayoutId,
                titleId = titleId,
                descId = descId,
                widgetId = widgetId,
                rowTag = TAG_DAILY_ROW,
                title = "日常省电",
                desc = "立即限制三方后台 · 不换表盘",
                initialChecked = dailyOn,
                onToggle = { nextVal ->
                    dispatchToggle(ctx, PowerSaveController.ACTION_TOGGLE_DAILY_POWER_SAVE, nextVal)
                }
            )
            if (ultraRow != null && dailyRow != null) {
                container.addView(makeNativeDivider(ctx, "wb_div_1"), insertIdx++)
                container.addView(ultraRow, insertIdx++)
                container.addView(makeNativeDivider(ctx, "wb_div_2"), insertIdx++)
                container.addView(dailyRow, insertIdx++)
                container.addView(makeNativeDivider(ctx, "wb_div_3"), insertIdx++)
                XposedBridge.log("$TAG injected native BssSwitch rows before psm_description_text: ultra=$ultraOn daily=$dailyOn")
            } else {
                if (ultraRow != null) {
                    container.addView(makeNativeDivider(ctx, "wb_div_1"), insertIdx++)
                    container.addView(ultraRow, insertIdx++)
                    XposedBridge.log("$TAG injected native BssSwitch row: 让你的使用更省电 (checked=$ultraOn)")
                }
                if (dailyRow != null) {
                    container.addView(makeNativeDivider(ctx, "wb_div_2"), insertIdx++)
                    container.addView(dailyRow, insertIdx++)
                    XposedBridge.log("$TAG injected native BssSwitch row: 日常省电 (checked=$dailyOn)")
                }
            }
        } else {
            if (existingUltra == null) {
                val ultraRow = inflateBssRow(
                    ctx = ctx,
                    container = container,
                    layoutId = bssSwitchLayoutId,
                    titleId = titleId,
                    descId = descId,
                    widgetId = widgetId,
                    rowTag = TAG_ULTRA_ROW,
                    title = "让你的使用更省电",
                    desc = "省电时锁纯黑表盘并冻结三方后台",
                    initialChecked = ultraOn,
                    onToggle = { nextVal ->
                        dispatchToggle(ctx, PowerSaveController.ACTION_TOGGLE_ULTRA_ENHANCE, nextVal)
                    }
                )
                if (ultraRow != null) {
                    val idx = container.indexOfChild(existingDaily).coerceAtLeast(0)
                    container.addView(ultraRow, idx)
                    if (container.findViewWithTag<View>("wb_div_2") == null) {
                        container.addView(makeNativeDivider(ctx, "wb_div_2"), idx + 1)
                    }
                    XposedBridge.log("$TAG injected native BssSwitch row: 让你的使用更省电 (checked=$ultraOn)")
                }
            }
            if (existingDaily == null) {
                val dailyRow = inflateBssRow(
                    ctx = ctx,
                    container = container,
                    layoutId = bssSwitchLayoutId,
                    titleId = titleId,
                    descId = descId,
                    widgetId = widgetId,
                    rowTag = TAG_DAILY_ROW,
                    title = "日常省电",
                    desc = "立即限制三方后台 · 不换表盘",
                    initialChecked = dailyOn,
                    onToggle = { nextVal ->
                        dispatchToggle(ctx, PowerSaveController.ACTION_TOGGLE_DAILY_POWER_SAVE, nextVal)
                    }
                )
                if (dailyRow != null) {
                    val idx = (container.indexOfChild(existingUltra) + 1).coerceAtLeast(0)
                    if (container.findViewWithTag<View>("wb_div_2") == null) {
                        container.addView(makeNativeDivider(ctx, "wb_div_2"), idx)
                        container.addView(dailyRow, idx + 1)
                    } else {
                        container.addView(dailyRow, idx)
                    }
                    XposedBridge.log("$TAG injected native BssSwitch row: 日常省电 (checked=$dailyOn)")
                }
            }
        }
    }

    private fun makeNativeDivider(ctx: Context, tag: String): View {
        val dp = ctx.resources.displayMetrics.density
        val h = maxOf(1, (0.75f * dp).toInt())
        val side = (18 * dp).toInt()
        return View(ctx).apply {
            this.tag = tag
            setBackgroundColor(0x26FFFFFF)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                h
            ).apply {
                marginStart = side
                marginEnd = side
            }
        }
    }

    private fun inflateBssRow(
        ctx: Context,
        container: LinearLayout,
        layoutId: Int,
        titleId: Int,
        descId: Int,
        widgetId: Int,
        rowTag: String,
        title: String,
        desc: String,
        initialChecked: Boolean,
        onToggle: (Boolean) -> Unit
    ): View? {
        val prev = inflatingGuard.get()
        inflatingGuard.set(true)
        return try {
            val row = LayoutInflater.from(ctx).inflate(layoutId, container, false)
            row.tag = rowTag
            row.isClickable = true
            row.isFocusable = false
            row.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 0
            }
            row.findViewById<TextView>(titleId)?.text = title
            if (descId != 0) {
                row.findViewById<TextView>(descId)?.apply {
                    text = desc
                    visibility = View.VISIBLE
                }
            }
            val sw = row.findViewById<CompoundButton>(widgetId)
            sw?.isClickable = false
            sw?.isFocusable = false
            sw?.isChecked = initialChecked
            row.setOnClickListener {
                val next = !(sw?.isChecked ?: false)
                sw?.isChecked = next
                onToggle(next)
            }
            row
        } catch (t: Throwable) {
            XposedBridge.log("$TAG inflateBssRow($rowTag) failed: $t")
            null
        } finally {
            inflatingGuard.set(prev)
        }
    }

    private fun newPrefInstance(cls: Class<*>, ctx: Context): Any? {
        return runCatching {
            cls.getConstructor(Context::class.java).newInstance(ctx)
        }.getOrElse {
            runCatching {
                cls.getConstructor(Context::class.java, android.util.AttributeSet::class.java).newInstance(ctx, null)
            }.getOrNull()
        }
    }

    private fun findMethodCompat(cls: Class<*>, name: String, paramTypes: Array<Class<*>>): java.lang.reflect.Method? {
        runCatching { return cls.getMethod(name, *paramTypes) }
        var c: Class<*>? = cls
        while (c != null && c != Any::class.java) {
            runCatching { return c.getDeclaredMethod(name, *paramTypes).apply { isAccessible = true } }
            c = c.superclass
        }
        return null
    }

    private fun invokeExact(target: Any, methodName: String, paramTypes: Array<Class<*>>, vararg args: Any?): Any? {
        val m = findMethodCompat(target.javaClass, methodName, paramTypes)
            ?: throw NoSuchMethodException("${target.javaClass.name}.$methodName ${paramTypes.contentToString()}")
        return m.invoke(target, *args)
    }

    private fun setPrefOrder(pref: Any, order: Int) {
        runCatching { invokeExact(pref, "setOrder", arrayOf(Int::class.javaPrimitiveType!!), order) }
    }

    private fun setPrefPersistent(pref: Any, persistent: Boolean) {
        runCatching { invokeExact(pref, "setPersistent", arrayOf(Boolean::class.javaPrimitiveType!!), persistent) }
    }

    private fun setPrefIcon(pref: Any, icon: android.graphics.drawable.Drawable?) {
        if (icon == null) return
        runCatching { invokeExact(pref, "setIcon", arrayOf(android.graphics.drawable.Drawable::class.java), icon) }
    }

    private fun setPrefTitle(pref: Any, title: CharSequence) {
        invokeExact(pref, "setTitle", arrayOf(CharSequence::class.java), title)
    }

    private fun setPrefSummary(pref: Any, summary: CharSequence) {
        runCatching { invokeExact(pref, "setSummary", arrayOf(CharSequence::class.java), summary) }
    }

    private fun setPrefKey(pref: Any, key: String) {
        invokeExact(pref, "setKey", arrayOf(String::class.java), key)
    }

    private fun setPrefChecked(pref: Any, checked: Boolean) {
        invokeExact(pref, "setChecked", arrayOf(Boolean::class.javaPrimitiveType!!), checked)
    }

    private fun getPrefAt(group: Any, index: Int): Any? {
        return invokeExact(group, "getPreference", arrayOf(Int::class.javaPrimitiveType!!), index)
    }

    private fun addPrefToGroup(group: Any, pref: Any, prefCls: Class<*>) {
        invokeExact(group, "addPreference", arrayOf(prefCls), pref)
    }

    private fun setPrefClickListener(pref: Any, listenerIf: Class<*>, listener: Any) {
        invokeExact(pref, "setOnPreferenceClickListener", arrayOf(listenerIf), listener)
    }

    private fun setPrefChangeListener(pref: Any, listenerIf: Class<*>, listener: Any) {
        invokeExact(pref, "setOnPreferenceChangeListener", arrayOf(listenerIf), listener)
    }

    private fun injectModuleHomeEntriesIfMainSettings(cl: ClassLoader, ctx: Context, screen: Any) {
        // 确认当前页同时存在主设置项（连接/电池/显示/通知/声音），避免误注入子页面
        val existingBetter = runCatching { XposedHelpers.callMethod(screen, "findPreference", PREF_KEY_HOME_BETTER) }.getOrNull()
        val tweaksLaunchIntent = runCatching { ctx.packageManager.getLaunchIntentForPackage(PKG_WATCH_TWEAKS) }.getOrNull()
        val hasTweaks = tweaksLaunchIntent != null
        val existingTweaks = if (hasTweaks && existingBetter != null) {
            runCatching { XposedHelpers.callMethod(screen, "findPreference", PREF_KEY_HOME_TWEAKS) }.getOrNull()
        } else null
        if (existingBetter != null && (!hasTweaks || existingTweaks != null)) return

        if (!hasMainSettingsSibling(screen, depth = 0)) return
        val accHit = findSamsungAccountPref(screen, depth = 0) ?: return
        val (parentGroup, accPref) = accHit

        val prefCls = XposedHelpers.findClassIfExists("androidx.preference.Preference", cl) ?: return
        val clickIf = XposedHelpers.findClassIfExists("androidx.preference.Preference\$OnPreferenceClickListener", cl) ?: return
        val accOrder = runCatching { XposedHelpers.callMethod(accPref, "getOrder") as? Int }.getOrNull() ?: 0
        val shift = if (hasTweaks) 2 else 1

        if (existingBetter == null) {
            val count = runCatching { XposedHelpers.callMethod(parentGroup, "getPreferenceCount") as? Int }.getOrNull() ?: 0
            for (i in 0 until count) {
                val child = runCatching { getPrefAt(parentGroup, i) }.getOrNull() ?: continue
                if (child === accPref) continue
                val key = runCatching { XposedHelpers.callMethod(child, "getKey")?.toString() }.getOrNull().orEmpty()
                if (key == PREF_KEY_HOME_BETTER || key == PREF_KEY_HOME_TWEAKS) continue
                val ord = runCatching { XposedHelpers.callMethod(child, "getOrder") as? Int }.getOrNull() ?: continue
                if (ord > accOrder) {
                    runCatching { setPrefOrder(child, ord + shift) }
                }
            }
        }

        if (existingBetter == null) {
            val prefBetter = newPrefInstance(prefCls, ctx) ?: return
            setPrefKey(prefBetter, PREF_KEY_HOME_BETTER)
            setPrefTitle(prefBetter, "Galaxy WatchBetter")
            setPrefOrder(prefBetter, accOrder + 1)
            setPrefPersistent(prefBetter, false)
            runCatching {
                setPrefIcon(prefBetter, createNativeSettingsIcon(ctx, android.graphics.Color.rgb(25, 184, 133), isTweaks = false))
            }
            val betterListener = Proxy.newProxyInstance(cl, arrayOf(clickIf)) { _, method, _ ->
                if (method.name == "onPreferenceClick") {
                    runCatching {
                        ctx.packageManager.getLaunchIntentForPackage(WatchBetterPrefs.MODULE_PKG)?.let { launch ->
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            ctx.startActivity(launch)
                        }
                    }
                    true
                } else null
            }
            setPrefClickListener(prefBetter, clickIf, betterListener)
            addPrefToGroup(parentGroup, prefBetter, prefCls)
        }

        if (hasTweaks && existingTweaks == null) {
            val prefTweaks = newPrefInstance(prefCls, ctx) ?: return
            setPrefKey(prefTweaks, PREF_KEY_HOME_TWEAKS)
            setPrefTitle(prefTweaks, "Galaxy WatchTweaks")
            setPrefOrder(prefTweaks, accOrder + 2)
            setPrefPersistent(prefTweaks, false)
            runCatching {
                setPrefIcon(prefTweaks, createNativeSettingsIcon(ctx, android.graphics.Color.rgb(91, 107, 255), isTweaks = true))
            }
            val tweaksListener = Proxy.newProxyInstance(cl, arrayOf(clickIf)) { _, method, _ ->
                if (method.name == "onPreferenceClick") {
                    runCatching {
                        ctx.packageManager.getLaunchIntentForPackage(PKG_WATCH_TWEAKS)?.let { launch ->
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            ctx.startActivity(launch)
                        }
                    }
                    true
                } else null
            }
            setPrefClickListener(prefTweaks, clickIf, tweaksListener)
            addPrefToGroup(parentGroup, prefTweaks, prefCls)
        }

        XposedBridge.log("$TAG injected Galaxy WatchBetter/WatchTweaks into Settings Home below 三星账号 (order=${accOrder + 1}, tweaks=$hasTweaks)")
    }

    /** 绘制对齐 One UI Watch 原厂「设置」首页圆图标风格的纯色圆底 + 极简纯白几何符号 */
    private fun createNativeSettingsIcon(ctx: Context, bgColor: Int, isTweaks: Boolean): android.graphics.drawable.Drawable {
        val size = 96
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val cx = size * 0.5f
        val cy = size * 0.5f

        p.style = android.graphics.Paint.Style.FILL
        p.color = bgColor
        c.drawCircle(cx, cy, size * 0.5f, p)

        p.color = android.graphics.Color.WHITE
        if (!isTweaks) {
            // Galaxy WatchBetter：极简实心白心 + 清晰镂空心电折线
            val heart = android.graphics.Path().apply {
                moveTo(cx, cy + 20f)
                cubicTo(cx - 26f, cy + 3f, cx - 28f, cy - 20f, cx - 11f, cy - 20f)
                cubicTo(cx - 4f, cy - 20f, cx, cy - 14f, cx, cy - 10f)
                cubicTo(cx, cy - 14f, cx + 4f, cy - 20f, cx + 11f, cy - 20f)
                cubicTo(cx + 28f, cy - 20f, cx + 26f, cy + 3f, cx, cy + 20f)
                close()
            }
            c.drawPath(heart, p)
            p.color = bgColor
            p.style = android.graphics.Paint.Style.STROKE
            p.strokeWidth = 4.6f
            p.strokeCap = android.graphics.Paint.Cap.ROUND
            p.strokeJoin = android.graphics.Paint.Join.ROUND
            val ecg = android.graphics.Path().apply {
                moveTo(cx - 16f, cy - 1f)
                lineTo(cx - 7f, cy - 1f)
                lineTo(cx - 3f, cy - 10f)
                lineTo(cx + 2f, cy + 8f)
                lineTo(cx + 6f, cy - 4f)
                lineTo(cx + 9f, cy - 1f)
                lineTo(cx + 16f, cy - 1f)
            }
            c.drawPath(ecg, p)
        } else {
            // Galaxy WatchTweaks：双行极简白色滑动调节开关符号（One UI 原厂工具风）
            val trackH = 5.4f
            val r = trackH * 0.5f
            val left = cx - 21f
            val right = cx + 21f
            val y1 = cy - 11f
            val y2 = cy + 11f
            p.style = android.graphics.Paint.Style.FILL
            c.drawRoundRect(android.graphics.RectF(left, y1 - r, right, y1 + r), r, r, p)
            c.drawRoundRect(android.graphics.RectF(left, y2 - r, right, y2 + r), r, r, p)
            // 圆滑块（先用底色描出微缝，再画白圆）
            val k1x = cx - 7f
            val k2x = cx + 8f
            p.color = bgColor
            c.drawCircle(k1x, y1, 9.6f, p)
            c.drawCircle(k2x, y2, 9.6f, p)
            p.color = android.graphics.Color.WHITE
            c.drawCircle(k1x, y1, 6.8f, p)
            c.drawCircle(k2x, y2, 6.8f, p)
        }
        return android.graphics.drawable.BitmapDrawable(ctx.resources, bmp)
    }

    private fun findSamsungAccountPref(group: Any, depth: Int): Pair<Any, Any>? {
        if (depth > 2) return null
        val count = runCatching { XposedHelpers.callMethod(group, "getPreferenceCount") as? Int }.getOrNull() ?: return null
        for (i in 0 until count) {
            val child = runCatching { getPrefAt(group, i) }.getOrNull() ?: continue
            val k = runCatching { XposedHelpers.callMethod(child, "getKey")?.toString()?.lowercase() }.getOrNull().orEmpty()
            val t = runCatching { XposedHelpers.callMethod(child, "getTitle")?.toString()?.lowercase() }.getOrNull().orEmpty()
            val s = runCatching { XposedHelpers.callMethod(child, "getSummary")?.toString()?.lowercase() }.getOrNull().orEmpty()
            if (k.contains("samsung_account") || k.contains("account_profile") || k.contains("sa_account") ||
                k.contains("account") || t.contains("三星账号") || t.contains("samsung account") ||
                s.contains("三星账号") || s.contains("samsung account")
            ) {
                return group to child
            }
            val subCount = runCatching { XposedHelpers.callMethod(child, "getPreferenceCount") as? Int }.getOrNull()
            if (subCount != null && subCount > 0) {
                findSamsungAccountPref(child, depth + 1)?.let { return it }
            }
        }
        if (depth == 0 && count > 0) {
            val first = runCatching { getPrefAt(group, 0) }.getOrNull()
            if (first != null) {
                val cls = first.javaClass.name.lowercase()
                val k = runCatching { XposedHelpers.callMethod(first, "getKey")?.toString()?.lowercase() }.getOrNull().orEmpty()
                if (cls.contains("account") || cls.contains("profile") || k.contains("profile") || k.contains("user")) {
                    return group to first
                }
            }
        }
        return null
    }

    private fun dumpFirstPrefsSummary(group: Any, maxItems: Int): String {
        val sb = StringBuilder()
        val count = runCatching { XposedHelpers.callMethod(group, "getPreferenceCount") as? Int }.getOrNull() ?: 0
        for (i in 0 until minOf(count, maxItems)) {
            val child = runCatching { getPrefAt(group, i) }.getOrNull() ?: continue
            val k = runCatching { XposedHelpers.callMethod(child, "getKey")?.toString() }.getOrNull().orEmpty()
            val t = runCatching { XposedHelpers.callMethod(child, "getTitle")?.toString() }.getOrNull().orEmpty()
            val s = runCatching { XposedHelpers.callMethod(child, "getSummary")?.toString() }.getOrNull().orEmpty()
            val o = runCatching { XposedHelpers.callMethod(child, "getOrder")?.toString() }.getOrNull().orEmpty()
            if (sb.isNotEmpty()) sb.append("; ")
            sb.append("(k=$k,t=$t,s=$s,o=$o)")
        }
        return sb.toString()
    }

    private fun hasMainSettingsSibling(group: Any, depth: Int): Boolean {
        if (depth > 2) return false
        val count = runCatching { XposedHelpers.callMethod(group, "getPreferenceCount") as? Int }.getOrNull() ?: return false
        for (i in 0 until count) {
            val child = runCatching { getPrefAt(group, i) }.getOrNull() ?: continue
            val t = runCatching { XposedHelpers.callMethod(child, "getTitle")?.toString()?.lowercase() }.getOrNull().orEmpty()
            if (t.contains("连接") || t.contains("connections") || t.contains("电池") || t.contains("battery") ||
                t.contains("显示") || t.contains("display") || t.contains("通知") || t.contains("notifications") ||
                t.contains("声音") || t.contains("sounds")
            ) {
                return true
            }
            val subCount = runCatching { XposedHelpers.callMethod(child, "getPreferenceCount") as? Int }.getOrNull()
            if (subCount != null && subCount > 0 && hasMainSettingsSibling(child, depth + 1)) {
                return true
            }
        }
        return false
    }

    private fun isBatteryOrPowerScreen(pkg: String, frag: Any, act: Activity?, screen: Any): Boolean {
        if (pkg == PKG_BATTERY_SAVING) return true
        val fragName = frag.javaClass.name.lowercase()
        val actName = act?.javaClass?.name?.lowercase().orEmpty()
        val screenTitle = runCatching { XposedHelpers.callMethod(screen, "getTitle")?.toString()?.lowercase() }.getOrNull().orEmpty()
        val screenKey = runCatching { XposedHelpers.callMethod(screen, "getKey")?.toString()?.lowercase() }.getOrNull().orEmpty()
        val combined = "$fragName $actName $screenTitle $screenKey"
        if (combined.contains("battery") || combined.contains("power_sav") || combined.contains("powersav") ||
            combined.contains("省电") || combined.contains("电池")
        ) {
            return true
        }
        val count = runCatching { XposedHelpers.callMethod(screen, "getPreferenceCount") as? Int }.getOrNull() ?: 0
        for (i in 0 until minOf(count, 18)) {
            val child = runCatching { getPrefAt(screen, i) }.getOrNull() ?: continue
            val k = runCatching { XposedHelpers.callMethod(child, "getKey")?.toString()?.lowercase() }.getOrNull().orEmpty()
            val t = runCatching { XposedHelpers.callMethod(child, "getTitle")?.toString()?.lowercase() }.getOrNull().orEmpty()
            if (k.contains("power_saving") || k.contains("watch_only") || k.contains("battery_saver") ||
                t.contains("省电模式") || t.contains("仅手表")
            ) {
                return true
            }
        }
        return false
    }

    private fun injectOrSyncPowerSavePrefs(cl: ClassLoader, ctx: Context, screen: Any) {
        val switchCls = XposedHelpers.findClassIfExists("androidx.preference.SwitchPreferenceCompat", cl)
            ?: XposedHelpers.findClassIfExists("androidx.preference.SeslSwitchPreference", cl)
            ?: return
        val prefBaseCls = XposedHelpers.findClassIfExists("androidx.preference.Preference", cl) ?: return
        val listenerIf = XposedHelpers.findClassIfExists("androidx.preference.Preference\$OnPreferenceChangeListener", cl)
            ?: return

        // 1) 「让你的使用更省电」
        val ultraOn = isUltraEnhanceEnabled()
        val existingUltra = runCatching { XposedHelpers.callMethod(screen, "findPreference", PREF_KEY_ULTRA) }.getOrNull()
        if (existingUltra != null) {
            runCatching { setPrefChecked(existingUltra, ultraOn) }
        } else {
            val pref = newPrefInstance(switchCls, ctx) ?: return
            setPrefKey(pref, PREF_KEY_ULTRA)
            setPrefTitle(pref, "让你的使用更省电")
            setPrefSummary(pref, "系统省电时锁纯黑表盘 + 冻结三方后台（保留相册/互传）")
            setPrefOrder(pref, 1)
            setPrefPersistent(pref, false)
            setPrefChecked(pref, ultraOn)
            val proxy = Proxy.newProxyInstance(cl, arrayOf(listenerIf)) { _, method, args ->
                if (method.name == "onPreferenceChange") {
                    val nextVal = (args?.getOrNull(1) as? Boolean) ?: !isUltraEnhanceEnabled()
                    dispatchToggle(ctx, PowerSaveController.ACTION_TOGGLE_ULTRA_ENHANCE, nextVal)
                    true
                } else null
            }
            setPrefChangeListener(pref, listenerIf, proxy)
            addPrefToGroup(screen, pref, prefBaseCls)
            XposedBridge.log("$TAG injected 让你的使用更省电 SwitchPreferenceCompat (checked=$ultraOn)")
        }

        // 2) 「日常省电」
        val dailyOn = isDailySaveActive()
        val existingDaily = runCatching { XposedHelpers.callMethod(screen, "findPreference", PREF_KEY_DAILY) }.getOrNull()
        if (existingDaily != null) {
            runCatching { setPrefChecked(existingDaily, dailyOn) }
        } else {
            val pref = newPrefInstance(switchCls, ctx) ?: return
            setPrefKey(pref, PREF_KEY_DAILY)
            setPrefTitle(pref, "日常省电")
            setPrefSummary(pref, "立即限制三方后台 · 息屏自动休眠（不换表盘）")
            setPrefOrder(pref, 2)
            setPrefPersistent(pref, false)
            setPrefChecked(pref, dailyOn)
            val proxy = Proxy.newProxyInstance(cl, arrayOf(listenerIf)) { _, method, args ->
                if (method.name == "onPreferenceChange") {
                    val nextVal = (args?.getOrNull(1) as? Boolean) ?: !isDailySaveActive()
                    dispatchToggle(ctx, PowerSaveController.ACTION_TOGGLE_DAILY_POWER_SAVE, nextVal)
                    true
                } else null
            }
            setPrefChangeListener(pref, listenerIf, proxy)
            addPrefToGroup(screen, pref, prefBaseCls)
            XposedBridge.log("$TAG injected 日常省电 SwitchPreferenceCompat (checked=$dailyOn)")
        }
    }

    private fun dispatchToggle(ctx: Context, action: String, enable: Boolean) {
        runCatching {
            ctx.sendBroadcast(
                Intent(action).apply {
                    setPackage(WatchBetterPrefs.MODULE_PKG)
                    putExtra(PowerSaveController.EXTRA_ENABLE, enable)
                }
            )
        }
    }

    private fun hookWatchFaceHardLock(lpparam: LoadPackageParam) {
        runCatching {
            val sgCls = XposedHelpers.findClassIfExists("android.provider.Settings\$Global", lpparam.classLoader)
            if (sgCls != null) {
                XposedBridge.hookAllMethods(sgCls, "putInt", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val name = param.args.getOrNull(1) as? String ?: return
                        if (name != "low_power") return
                        val value = param.args.getOrNull(2) as? Int ?: return
                        val ctx = runCatching {
                            XposedHelpers.callStaticMethod(
                                XposedHelpers.findClass("android.app.ActivityThread", lpparam.classLoader),
                                "currentApplication"
                            ) as? Context
                        }.getOrNull() ?: return
                        if (WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_ULTRA_ENHANCE_ENABLED, false)) {
                            dispatchToggle(ctx, PowerSaveController.ACTION_TOGGLE_ULTRA_POWER_SAVE, value == 1)
                        }
                    }
                })
            }
        }
        runCatching {
            XposedBridge.hookAllMethods(Activity::class.java, "startActivity", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val intent = param.args.firstOrNull() as? Intent ?: return
                    val act = param.thisObject as? Activity ?: return
                    val action = intent.action.orEmpty()
                    val cmp = intent.component?.flattenToShortString().orEmpty()
                    val isWatchFacePicker = action.contains("WATCH_FACE", true) ||
                        cmp.contains("WatchFacePicker", true) ||
                        cmp.contains("ClockPicker", true) ||
                        cmp.contains("WatchFaceSelect", true)
                    if (!isWatchFacePicker) return
                    if (!isUltraSaveActive()) return
                    if (cmp.contains("PowerSaveDigitalWatchFaceService")) return

                    param.result = null
                    showLockedToast(act.applicationContext)
                }
            })
        }

        runCatching {
            val wmCls = XposedHelpers.findClassIfExists("android.app.WallpaperManager", lpparam.classLoader)
            if (wmCls != null) {
                XposedBridge.hookAllMethods(wmCls, "setWallpaperComponent", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val comp = param.args.firstOrNull() as? ComponentName ?: return
                        if (!isUltraSaveActive()) return
                        if (comp.className.endsWith("PowerSaveDigitalWatchFaceService")) return
                        val ctx = runCatching {
                            XposedHelpers.getObjectField(param.thisObject, "mContext") as? Context
                        }.getOrNull()
                        param.result = false
                        if (ctx != null) showLockedToast(ctx.applicationContext)
                    }
                })
            }
        }
    }

    private fun showLockedToast(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - lastToastAt < 3_000L) return
        lastToastAt = now
        Handler(Looper.getMainLooper()).post {
            runCatching {
                Toast.makeText(
                    ctx,
                    "「让你的使用更省电」已锁定纯黑数字表盘，退出后自动恢复原表盘",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
}
