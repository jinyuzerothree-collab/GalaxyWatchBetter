package com.watchbetter

/**
 * 区域预设档案（供 WatchBetter 各个大板块独立分流复用）。
 */
enum class RegionProfile(
    val code: String,
    val displayName: String,
    val shortLabel: String,
    val iso: String,
    val salesCode: String,
    val countryName: String,
    val mcc: String,
    val weatherCp: String
) {
    CN("CN", "中国大陆 (国行)", "国行 CN", "CN", "CHC", "China", "460", "HUA"),
    US("US", "美国 (国际全功能)", "美版 US", "US", "XAA", "United States", "310", "TWC"),
    KR("KR", "韩国 (原厂首发)", "韩版 KR", "KR", "KOO", "KOREA", "450", "KOR"),
    HK("HK", "中国香港 (港版)", "港版 HK", "HK", "TGY", "Hong Kong", "454", "TWC"),
    JP("JP", "日本 (日版)", "日版 JP", "JP", "XJP", "Japan", "440", "JPN"),
    EU("EU", "欧洲 (欧版)", "欧版 EU", "DE", "EUX", "Germany", "262", "TWC"),
    SYSTEM("SYSTEM", "跟随系统原版", "跟随系统", "", "", "", "", "");

    companion object {
        fun fromCode(code: String?, fallback: RegionProfile): RegionProfile {
            if (code.isNullOrBlank()) return fallback
            return entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) } ?: fallback
        }
    }
}

/**
 * 手表端可独立分流的大板块。
 */
enum class RegionSection(
    val id: String,
    val prefKey: String,
    val legacyBoolKey: String?,
    val title: String,
    val shortTitle: String,
    val summaryDesc: String,
    val optimalDefault: RegionProfile
) {
    WEATHER(
        id = "weather",
        prefKey = "region_profile_weather",
        legacyBoolKey = WatchBetterPrefs.KEY_WEATHER_REGION_CN,
        title = "三星天气与表盘天气",
        shortTitle = "天气",
        summaryDesc = "控制手表天气服务商与气象数据源（推荐国行华风爱科）",
        optimalDefault = RegionProfile.CN
    ),
    SHEALTH_MAP(
        id = "shealth_map",
        prefKey = "region_profile_shealth_map",
        legacyBoolKey = WatchBetterPrefs.KEY_SHEALTH_MAP_REGION_CN,
        title = "运动 / 跑步与地图",
        shortTitle = "地图",
        summaryDesc = "控制三星健康户外运动与 GPX 路线地图引擎（推荐国行高德）",
        optimalDefault = RegionProfile.CN
    ),
    SHEALTH_HEALTH(
        id = "shealth_health",
        prefKey = "region_profile_shealth_health",
        legacyBoolKey = null,
        title = "三星健康核心与解锁",
        shortTitle = "健康",
        summaryDesc = "控制健康策略、用药提醒、能量分与 W8/Ultra 门禁（推荐美版）",
        optimalDefault = RegionProfile.US
    ),
    SHM(
        id = "shm",
        prefKey = "region_profile_shm",
        legacyBoolKey = null,
        title = "健康监测器 (SHM)",
        shortTitle = "SHM",
        summaryDesc = "控制血压 / 心电 / 呼吸暂停地区策略（推荐韩版 KOO）",
        optimalDefault = RegionProfile.KR
    ),
    CALENDAR_REMINDER(
        id = "calendar",
        prefKey = "region_profile_calendar",
        legacyBoolKey = null,
        title = "三星日历与提醒",
        shortTitle = "日历",
        summaryDesc = "控制日历与提醒的区域属性（推荐跟随系统，按需切国行）",
        optimalDefault = RegionProfile.SYSTEM
    );

    companion object {
        fun fromId(id: String?): RegionSection? =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}

fun RegionSection.describeOption(profile: RegionProfile): String = when (profile) {
    RegionProfile.SYSTEM -> "不改区，保持设备原本系统区域"
    RegionProfile.CN -> when (this) {
        RegionSection.WEATHER -> "华风爱科 (HUA) 国内高速源，加载快且支持国内城市"
        RegionSection.SHEALTH_MAP -> "启用内置高德地图 (AMap)，国内定位无偏移"
        RegionSection.SHEALTH_HEALTH -> "国行 CHC（注意：可能触发用药/部分健康功能政策限制）"
        RegionSection.SHM -> "国行 CHC（可能仅限 ECG1，不含部分海外检测项）"
        RegionSection.CALENDAR_REMINDER -> "国行 CHC / China（460），启用国内日历本地化特性"
    }
    RegionProfile.US -> when (this) {
        RegionSection.WEATHER -> "美版 TWC 国际天气源（国内访问较慢）"
        RegionSection.SHEALTH_MAP -> "Google 地图源（国内需网络与坐标注意）"
        RegionSection.SHEALTH_HEALTH -> "美版 XAA · 解锁用药/能量分/W8 与手机端对齐"
        RegionSection.SHM -> "美版 XAA · 兼容 ECG/IHRN/呼吸暂停"
        RegionSection.CALENDAR_REMINDER -> "美版 XAA / US 区域属性"
    }
    RegionProfile.KR -> when (this) {
        RegionSection.WEATHER -> "韩版 KOR 气象源（国内覆盖有限）"
        RegionSection.SHEALTH_MAP -> "国际/韩版地图策略"
        RegionSection.SHEALTH_HEALTH -> "韩版 KOO · 完整支持首发健康特性"
        RegionSection.SHM -> "韩版 KOO · 血压/ECG2/呼吸暂停最全"
        RegionSection.CALENDAR_REMINDER -> "韩版 KOO / KR 区域属性"
    }
    RegionProfile.HK -> when (this) {
        RegionSection.WEATHER -> "港版 TWC 天气源（国内可能加载较慢）"
        RegionSection.SHEALTH_MAP -> "Google 地图源（港版区域）"
        RegionSection.SHEALTH_HEALTH -> "港版 TGY · 与当前港版硬件一致"
        RegionSection.SHM -> "港版 TGY 策略"
        RegionSection.CALENDAR_REMINDER -> "港版 TGY / HK 区域属性"
    }
    RegionProfile.JP -> when (this) {
        RegionSection.WEATHER -> "日版 JPN 气象源"
        RegionSection.SHEALTH_MAP -> "日版地图策略"
        RegionSection.SHEALTH_HEALTH -> "日版 XJP 策略"
        RegionSection.SHM -> "日版 XJP 策略"
        RegionSection.CALENDAR_REMINDER -> "日版 XJP / JP 区域属性"
    }
    RegionProfile.EU -> when (this) {
        RegionSection.WEATHER -> "欧版 TWC 国际天气源"
        RegionSection.SHEALTH_MAP -> "欧版地图策略"
        RegionSection.SHEALTH_HEALTH -> "欧版 EUX 策略"
        RegionSection.SHM -> "欧版 EUX 策略"
        RegionSection.CALENDAR_REMINDER -> "欧版 EUX / DE 区域属性"
    }
}
