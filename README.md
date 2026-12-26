<div align="center">

# Galaxy WatchBetter

**Galaxy Watch 7 突破 Watch 8 / Ultra 机型限制 · SHM 医疗全解锁 · 三星健康原生全身体检 · 省电与 OTA 防砖守护**

![Device](https://img.shields.io/badge/Device-Galaxy%20Watch%207%20(SM--L300)-1428A0?style=flat-square)
![OS](https://img.shields.io/badge/Wear%20OS-Android%2016%20%2F%20SDK%2036-3DDC84?style=flat-square)
![Root](https://img.shields.io/badge/Support-KernelSU%20%2B%20LSPosed%201.11-19B885?style=flat-square)
![Version](https://img.shields.io/badge/Watch-v1.9.23-19B885?style=flat-square)
![Phone](https://img.shields.io/badge/Phone-v2.0.13-4269FF?style=flat-square)
![License](https://img.shields.io/badge/License-MIT-blue?style=flat-square)

**作者：酷安 @雪糕 OVo**

<br>

<img src="docs/posters/GalaxyWatchBetter-Poster-Phone.png" width="380" alt="Galaxy WatchBetter Phone Poster"/>
&nbsp;&nbsp;
<img src="docs/posters/GalaxyWatchBetter-Poster-Watch.png" width="460" alt="Galaxy WatchBetter Watch Poster"/>

</div>

---

## 实机原生已解锁截图一览

> 以下均为港版 `Galaxy Watch 7 (SM-L300)` 真机解锁后的 **三星健康 / SHM 原生界面**（零兜底页，设置首页个人三星账号名已脱敏为「三星账号」）。

| 抗氧化指数（Watch 8 解锁） | 血管负荷（Watch 8 解锁） | SHM 原生已解锁主页 | 原生「听力」环境噪音 | 全身体检（内嵌主屏） | 设置首页双入口 |
| :---: | :---: | :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/wb_watch_antioxidant.png" width="130"/> | <img src="docs/screenshots/wb_watch_vascular.png" width="130"/> | <img src="docs/screenshots/wb_watch_shm_unlocked.png" width="130"/> | <img src="docs/screenshots/wb_watch_hearing_native.png" width="130"/> | <img src="docs/screenshots/wb_watch_checkup.png" width="130"/> | <img src="docs/screenshots/watch_settings_both.png" width="130"/> |

| 手机端三星健康原生卡片 | 手机端总览 | 手表端三星健康首页 | 手表端模块主页 | 省电模式 | 内置文件选择 |
| :---: | :---: | :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/wb_phone_shealth_home.png" width="150"/> | <img src="docs/screenshots/wb_phone_home.png" width="150"/> | <img src="docs/screenshots/wb_watch_shealth.png" width="115"/> | <img src="docs/screenshots/wb_watch_home.png" width="115"/> | <img src="docs/screenshots/wb_watch_battery.png" width="115"/> | <img src="docs/screenshots/wb_watch_files.png" width="115"/> |

---

## 模块核心功能详解

1. **突破机型限制 · 下放 Watch 8 / Ultra 专属健康功能**
   - 绕过 Samsung Health 机型白名单，为 **Galaxy Watch 7** 直接原生解锁 **抗氧化指数** 与 **血管负荷** 检测页面（实机已验证可正常打开测量与基线记录）。
2. **SHM 医疗限制全链路解锁 & 按应用区域分流**
   - 解除地区与非三星手机限制，在原厂三星健康监测器（SHM）中完整解锁 **心电图（ECG）、血压、睡眠呼吸暂停** 与免过期锁。
   - 支持按应用自定义国内/国际区域分流规则，兼顾天气与健康功能互不干扰。
3. **三星健康全身体检（Watch + Phone 双端原生融合）**
   - 手机端与手表端首页卡片完全对齐原生能量得分样式与配色，7 日趋势与统一 `1.9dp` 折线图。
   - 分阶段引导心率、血氧、体脂率、心电图、血压、抗氧化指数等项目检测，支持手机端一键远程拉起手表测量与 11+ 份历史报告同步。
4. **原生「听力」环境噪音 & 设置页双入口注入**
   - 噪音磁贴直连三星健康 7.1.4 原生 `HearingMainActivity` 环境噪音监测。
   - 手表设置首页「三星账号」下方直达 `Galaxy WatchBetter`（与 `Galaxy WatchTweaks` 并排）；三星健康设置「压力」下方原生注入「全身体检」测量频率与状态蓝字。
5. **极简黑表盘、省电模式与 OTA 防砖护航**
   - 独立纯黑底大数字省电表盘 + 日常省电开关。
   - 一键禁用 OTA 自动更新（`wssyncmldm` / `soagent` / `fota`），防止系统误升变砖；屏蔽充电弹窗防误触、防自动翻转。
6. **日程 / 提醒 / 课程表联动 & 文件选择器**
   - 健康建议一键写入三星提醒（重复项智能覆盖），课程表直导入三星日程。
   - 为 Wear OS 补齐 `DocumentsProvider` 与可视文件管理器（支持转交 MT 管理器）。
7. **低功耗直连与性能缓存调优**
   - 偏好读取与 7.1.4 视图高频缓存、开机自启与 Doze 白名单保活，彻底杜绝后台轮询耗电与卡顿。

---

## 测试环境

| 项目 | 配置 |
| :--- | :--- |
| **手表端** | Galaxy Watch 7 40mm 港版 (`SM-L300`) · Android 16 / SDK 36 (`armeabi-v7a`) · KernelSU + LSPosed 1.11.0 |
| **手机端** | Xiaomi 15 (`24129PN74C`) · Android 15/16 |
| **模块版本** | Watch `v1.9.23` (`vc71`) · Phone `v2.0.13` (`vc44`) |

---

## 下载与安装

- **GitHub Releases**：[前往 Releases 下载](../../releases)
- **雪糕云盘直链**：
  - 手表端 APK：`https://pan.xuegaogame.cn/d/雪糕/GalaxyWatchBetter/GalaxyWatchBetter-v1.9.23-release.apk`
  - 手机端 APK：`https://pan.xuegaogame.cn/d/雪糕/GalaxyWatchBetter/GalaxyWatchBetterPhone-v2.0.13-release.apk`

---

## 反馈与免责声明

- **没有日志不要来反馈！** 提交 Issue 请务必附带：机型、系统版本、LSPosed / Root 版本、复现步骤与完整 `logcat` / LSPosed 日志。
- 本项目仅限学习交流，**请在下载后 24 小时内删除**；修改系统与健康组件存在风险，请自行评估并备份数据。
- 如果觉得好用，**请顺手点个 Star ★** 支持一下！
- 基于 [MIT License](LICENSE) 开源 · Copyright © 2026 **酷安 @雪糕 OVo**
