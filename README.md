<div align="center">

# Galaxy WatchBetter

**Galaxy Watch 7 原生融合三星健康全身体检 · SHM 区域解锁 · 深度省电与 OTA 防砖守护 · 双端协同模块**

![Device](https://img.shields.io/badge/Device-Galaxy%20Watch%207%20(SM--L300)-1428A0?style=flat-square)
![OS](https://img.shields.io/badge/Wear%20OS-Android%2016%20%2F%20SDK%2036-3DDC84?style=flat-square)
![Root](https://img.shields.io/badge/Support-KernelSU%20%2B%20LSPosed%201.11-19B885?style=flat-square)
![Version](https://img.shields.io/badge/Watch-v1.9.23-19B885?style=flat-square)
![Phone](https://img.shields.io/badge/Phone-v2.0.13-4269FF?style=flat-square)
![License](https://img.shields.io/badge/License-MIT-blue?style=flat-square)

**作者：酷安 @雪糕 OVo**

<br>

<img src="docs/posters/GalaxyWatchBetter-Poster-Phone.png" width="420" alt="Galaxy WatchBetter Phone Poster"/>
&nbsp;&nbsp;
<img src="docs/posters/GalaxyWatchBetter-Poster-Watch.png" width="420" alt="Galaxy WatchBetter Watch Poster"/>

</div>

---

## 核心功能

1. **三星健康全身体检（Watch + Phone 双端原生融合）**
   - 手机端与手表端首页卡片对齐原生能量得分样式与配色，7 日趋势与统一 `1.9dp` 折线图。
   - 手表端 AGSL 流畅光效测量页，分阶段引导心率、血氧、体脂率、心电图、血压、抗氧化指数等项目检测，支持手机端远程拉起手表测量。
   - 内置 AI 健康解读路由与历史报告同步（零廉价提示条）。
2. **SHM 区域解锁与按应用区域分流**
   - 解锁心电图（ECG）、血压与睡眠呼吸暂停地区限制。
   - 支持按应用自定义国内/国际区域分流及天气区域适配。
3. **设置页原生注入**
   - 手表设置首页「三星账号」下方直达 `Galaxy WatchBetter` 主页。
   - 三星健康设置「压力」下方原生注入「全身体检」选项，支持测量频率设置与蓝字状态显示。
4. **省电模式、极简黑表盘与防砖护航**
   - 独立极简黑底大数字省电表盘 + 日常省电开关。
   - 一键禁用 OTA 自动更新（`wssyncmldm` / `soagent` / `fota`），防止系统误升变砖。
   - 屏蔽充电弹窗防误触、防自动翻转、偏好与视图高频缓存、开机自启与 Doze 白名单低功耗保活。
5. **日程 / 提醒 / 课程表联动**
   - 健康建议一键添加到三星提醒（重复项智能覆盖），课程表直导入三星日程。
6. **环境噪音监测、快捷磁贴与文件选择器**
   - 提供全身体检、报告与噪音监测表盘磁贴，并为 Wear OS 补齐 `DocumentsProvider` 与可视文件管理选择界面。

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
- 安装步骤：
  1. 分别安装手表端与手机端 APK；
  2. 在 LSPosed 管理器中启用模块并勾选作用域（系统框架、三星健康、SHM、设置、日历/提醒等）；
  3. 重启手表生效，并建议开启手表端低功耗保活与 Doze 白名单。

---

## 目录结构

```
GalaxyWatchBetter/
├── watch/              # 手表端 LSPosed 模块源码 (com.watchbetter)
├── phone/              # 手机端协同 App 与 Hook 源码 (com.watchbetter.companion)
├── docs/posters/       # 手机版与手表版宣传海报
└── docs/screenshots/   # 实机脱敏截图
```

---

## 反馈与免责声明

- **没有日志不要来反馈！** 提交 Issue 请务必附带：机型、系统版本、LSPosed / Root 版本、复现步骤与完整 `logcat` / LSPosed 日志。
- 本项目仅限学习交流，**请在下载后 24 小时内删除**；修改系统与健康组件存在风险，请自行评估并备份数据。
- 如果觉得好用，**请顺手点个 Star ★** 支持一下！
- 基于 [MIT License](LICENSE) 开源 · Copyright © 2026 **酷安 @雪糕 OVo**
