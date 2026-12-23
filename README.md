# 领克签到助手 (LynkCo Assistant)

<p align="center">
  <strong>领克车主全栈自动化套件：原生 Android 客户端 · GitHub Actions 云端无人值守 · 青龙面板多账号脚本 · Python 车况采集 CLI · NPatch 凭证提取模块 · UAA / GRIC 完整协议文档</strong>
</p>

<p align="center">
  <a href="https://github.com/STlxx-lin/lynkco-assistant/releases"><img src="https://img.shields.io/badge/Release-v1.3.10-orange?logo=github" alt="Release v1.3.10" /></a>
  <img src="https://img.shields.io/badge/Android-Jetpack%20Compose%20%2B%20M3-3DDC84?logo=android&logoColor=white" alt="Android Jetpack Compose" />
  <img src="https://img.shields.io/badge/Kotlin-2.x%20%7C%20API%2026%2B-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Python-3.8%2B%20Zero--Dep-3776AB?logo=python&logoColor=white" alt="Python 3.8+ Zero-Dep" />
  <a href="./QINGLONG_GUIDE.md"><img src="https://img.shields.io/badge/QingLong-Multi--Account-00B42A" alt="QingLong Multi-Account" /></a>
  <a href="./NPATCH_GUIDE.md"><img src="https://img.shields.io/badge/NPatch-Credential%20Module-6366F1" alt="NPatch Credential Module" /></a>
  <img src="https://img.shields.io/badge/GitHub%20Actions-Cloud%20Auto%20Check--in-2088FF?logo=githubactions&logoColor=white" alt="GitHub Actions" />
  <img src="https://img.shields.io/badge/Tests-6%20Python%20%2B%2027%20JUnit%20Pass-brightgreen" alt="Tests Passing" />
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-MIT-green" alt="MIT License" /></a>
</p>

<p align="center">
  <a href="https://github.com/STlxx-lin/lynkco-assistant/releases">下载最新 APK</a> ·
  <a href="./QINGLONG_GUIDE.md">青龙面板部署指南</a> ·
  <a href="./PYTHON_GUIDE.md">Python 脚本手册</a> ·
  <a href="./NPATCH_GUIDE.md">NPatch 重打包与凭证提取指南</a> ·
  <a href="./API_DOCUMENTATION.md">UAA / GRIC 协议文档</a> ·
  <a href="./CHANGELOG.md">版本更新日志</a>
</p>

---

## 目录

- [1. 项目简介与方案选型](#1-项目简介与方案选型)
- [2. 系统架构](#2-系统架构)
- [3. 四端核心能力对比矩阵](#3-四端核心能力对比矩阵)
- [4. 核心组件全览](#4-核心组件全览)
  - [4.1 原生 Android 客户端 (`lynkco-app` v1.3.10)](#41-原生-android-客户端-lynkco-app-v1310)
  - [4.2 GitHub Actions 云端无人值守模板 (`github_template`)](#42-github-actions-云端无人值守模板-github_template)
  - [4.3 青龙面板脚本与 Python 命令行套件（5 个脚本）](#43-青龙面板脚本与-python-命令行套件5-个脚本)
  - [4.4 配套说明与全量协议文档](#44-配套说明与全量协议文档)
  - [4.5 NPatch 重打包与凭证提取模块（官方 App 会话提取，进阶）](#45-npatch-重打包与凭证提取模块官方-app-会话提取进阶)
- [5. 关键工程打磨与特性亮点](#5-关键工程打磨与特性亮点)
- [6. 仓库目录结构与代码地图](#6-仓库目录结构与代码地图)
- [7. 快速开始](#7-快速开始)
  - [7.1 使用 Android 客户端（推荐）](#71-使用-android-客户端推荐)
  - [7.2 青龙面板多账号部署（单文件零依赖）](#72-青龙面板多账号部署单文件零依赖)
  - [7.3 手动部署 GitHub Actions 云端模板](#73-手动部署-github-actions-云端模板)
  - [7.4 使用 Python 命令行采集与自动化工具](#74-使用-python-命令行采集与自动化工具)
  - [7.5 从官方 App 提取最新会话（NPatch 进阶方案）](#75-从官方-app-提取最新会话npatch-进阶方案)
- [8. 离线测试与算法验证](#8-离线测试与算法验证)
- [9. 安全与隐私设计](#9-安全与隐私设计)
- [10. 常见排错速查](#10-常见排错速查)
- [11. 版本日志、免责声明与开源许可](#11-版本日志免责声明与开源许可)

---

## 1. 项目简介与方案选型

**领克签到助手 (`LynkCo Assistant`)** 是一套面向量产领克车主的非官方开源全栈自动化工具集。项目完整打通并经实机抓包与联调验证了领克官方 App (`com.lynkco.customer` v4.3.x) 背后的两套核心网关体系：

1. **UAA 个人 / 积分 / 签到 / 任务 / 社区 / 领券中心网关**
   - 完整支持 **H5 渠道签名**（AliCloud API Gateway `HmacSHA256`，`X-Ca-Key=204644386`）与 **原生 Android 渠道签名**（`X-Ca-Key=203760416` + `SWGeelyCode` + `Content-MD5` + RFC 1123 `Date`）。
   - 完整实现安全签到所需的 **KeyVault 动态防重放场景签名 (`X-Signature`)** 及动态密钥 `40002` 轮转自动重试机制。
2. **GRIC 车联网 TSP v2.1 网关**
   - 完整实现 **GRIC v2.1 `HMAC-SHA256`** 21 白名单请求头签名、**`AES-128-CBC` VIN 车架号加密 (`X-VEHICLE-IDENTIFIER`)**、多车型 `tspHost` 动态路由以及通过 UAA OAuth2 `accessCode` 自动换取/续期 **RS256 JWT**。

基于上述底层协议，项目提供 **6 大完整组件**，所有端共用标准 `.lynkco_session.json` 会话格式，可按需单用或组合联动：

| 你的使用场景 | 推荐方案 | 一句话说明 |
| --- | --- | --- |
| 日常看车况、可视化补签、领券、**免电脑配云端签到** | **Android 客户端 (`lynkco-app`)** | 安装 APK 登录即用，支持应用内国内多节点加速自动升级与一键部署 GitHub 云端签到 |
| 零服务器、单账号免费全自动托管 | **GitHub Actions 云端模板** | 由手机 App 一键加密部署，早晚双定时幂等执行、Token 续期回写 Secret、8 渠道推送与 Issue 告警自愈 |
| 有 NAS / 服务器 / 青龙面板，需**多账号集中管理** | **青龙面板脚本 (`lynkco_ql.py`)** | 单文件零强制依赖、支持同名多条变量、`notify.py` 原生推送、本地状态+OpenAPI 双层保活与可选车况低油量告警 |
| 长期记录车况时序 CSV、ADB 提取或对接 Home Assistant / Grafana | **Python CLI (`lynkco_collect.py` 等)** | 全量 UAA + GRIC 采集（JSON + Excel 友好 CSV）、`--daily` 一键日常、补签与定时循环采集 |
| 需要直接沿用**官方领克 App（4.3.3 Kiwi VM 加固）**的登录会话 | **NPatch 凭证提取模块 (`lynkco-npatch-module`)** | 重打包官方 App 内嵌 Xposed 模块 + Frida 守卫，登录后自动落盘标准 `lynkco_session.json`，供青龙 / Python CLI / 客户端使用 |
| 二次开发或协议研究 | **完整文档体系** | [QINGLONG_GUIDE.md](./QINGLONG_GUIDE.md) · [PYTHON_GUIDE.md](./PYTHON_GUIDE.md) · [NPATCH_GUIDE.md](./NPATCH_GUIDE.md) · [API_DOCUMENTATION.md](./API_DOCUMENTATION.md) |

---

## 2. 系统架构

```mermaid
flowchart LR
    subgraph Clients["客户端与执行端（共用标准 Session JSON）"]
        APP["Android 客户端 (v1.3.10)<br/>lynkco-app · Compose + M3 + WorkManager"]
        GHA["GitHub Actions 云端模板<br/>runner.py + daily_checkin.yml"]
        QL["青龙面板多账号脚本<br/>lynkco_ql.py（零强制依赖）"]
        CLI["Python 命令行套件<br/>lynkco_collect / login / sign / har_extract"]
        NPATCH["官方领克 App 4.3.3 (Kiwi VM)<br/>+ NPatch 凭证提取模块 / Frida 守卫"]
    end

    subgraph SyncNotify["同步保活与通知矩阵"]
        SECRETS["GitHub Secrets / 青龙环境变量<br/>SealedBox 加密 · 本地状态 / OpenAPI 保活"]
        PUSH["青龙 notify.py + 8 渠道推送 + Issue 自愈<br/>PushPlus / Server酱 / 企微 / 飞书<br/>钉钉 / ntfy / Telegram / Bark"]
    end

    subgraph Gateways["领克 / 吉利云端网关"]
        UAA_H5["UAA H5 网关 (204644386)<br/>登录 / 极验 / 资产 / 任务 / 分享 / 评论 / 领券"]
        UAA_NATIVE["UAA 原生网关 (203760416) + KeyVault<br/>动态密钥 / 安全签到 / 补签"]
        GRIC["GRIC TSP v2.1 网关<br/>车辆列表 / 实时车况 / 能力集 / 车联消息"]
    end

    APP -- "一键部署 & SealedBox 加密同步" --> SECRETS
    APP -- "导出 Session JSON" --> QL
    APP -- "导出 .lynkco_session.json" --> CLI
    NPATCH -- "落盘 lynkco_session.json" --> APP
    NPATCH -- "落盘 lynkco_session.json" --> QL
    NPATCH -- "落盘 lynkco_session.json" --> CLI
    SECRETS <--> GHA
    SECRETS <--> QL
    GHA --> PUSH
    QL --> PUSH
    APP -. "每 30 分钟轮询云端回执弹本机通知" .-> GHA

    APP --> UAA_H5 & UAA_NATIVE & GRIC
    NPATCH --> UAA_H5 & UAA_NATIVE & GRIC
    GHA --> UAA_H5 & UAA_NATIVE
    QL --> UAA_H5 & UAA_NATIVE & GRIC
    CLI --> UAA_H5 & UAA_NATIVE & GRIC
```

---

## 3. 四端核心能力对比矩阵

| 功能模块 | Android 客户端 (`lynkco-app`) | GitHub Actions 云端模板 | 青龙面板 (`lynkco_ql.py`) | Python CLI (`lynkco_collect.py` 等) |
| --- | :---: | :---: | :---: | :---: |
| 手机号短信 / 密码登录（极验 v4） | ✅（四模式：密码 / 短信 / Token / 导入 JSON） | 使用加密同步 Session | 使用环境变量 / 导出的 Session | ✅（交互式 + `lynkco_login.py`） |
| 无线 ADB 同步 / HAR 抓包提取 | 导出标准 Session JSON | — | 支持直接粘贴导出结果 | ✅（`--adb-sync` / `har_extract.py`） |
| **多账号批量隔离执行** | 单账号 | 单仓库单账号 | ✅（`LYNKCO_ACCOUNTS` 多格式） | 支持 `--session` 指定多文件 |
| UAA Token 自动续期 & 会话保活 | ✅（Keystore 加密存储） | ✅（PyNaCl 回写 Secret） | ✅（本地状态文件 + 可选 OpenAPI 回写） | ✅（自动刷新并回写会话文件） |
| 每日原生安全签到（`SIGN_IN` + `40002` 重试） | ✅（启动/刷新/后台定时） | ✅（早晚错峰幂等） | ✅（早晚错峰幂等） | ✅（`--daily` / `--do-sign` / `lynkco_sign.py`） |
| 月度签到日历 & 消耗补签卡补签 | ✅（可视化月历补签） | — | — | ✅（`lynkco_sign.py` / `lynkco_collect.py --supplement`） |
| 「分享热爱」任务 4 步闭环 | ✅（一键触发） | ✅（幂等检测 + 自动执行） | ✅（幂等检测 + 自动执行） | ✅（`--daily` / `--do-share`） |
| 探索文章随机自动评论 | ✅（可开关 + 多行文案池 + 当日状态） | ✅（可开关 + 文案池 + 仅主定时执行） | ✅（默认关闭 + 文案池 + 本地每日去重） | ✅（`--do-comment` / `--comment-file`） |
| 领地伙伴筛选门店 & 到店打卡 | ✅（风控自动拉起极验滑块） | ✅（无头遇风控温和跳过） | ✅（无头遇风控温和跳过） | ✅（`--daily` / `--do-partner-clockin`） |
| 领券中心扫描 & 免费券一键拉取 | ✅（永久跳过 Co 积分券） | ✅（永久跳过 Co 积分券） | ✅（永久跳过 Co 积分券） | ✅（`--list-coupons` / `--pull-coupons`） |
| GRIC 实时车况与告警 | ✅（多车实时看板） | — | ✅（可选车况摘要 + 低油量/低电瓶告警） | ✅（JSON 快照 + 19 列 CSV 时序） |
| 定时调度 & 防风控随机延迟 | ✅（WorkManager 每日定时） | ✅（双定时 + 随机抖动） | ✅（青龙 Cron + 抖动 + 账号间隔） | ✅（`--loop --interval`） |
| 多渠道通知 & 登录失效告警 | ✅（本机通知 + 云端 30min 轮询） | ✅（8 渠道 + Issue 自愈） | ✅（青龙 `notify.py` + 8 渠道 + 静默模式） | 控制台 / `--json` 管道输出 |
| 外部依赖要求 | Android 8.0+ 独立 APK | `PyNaCl` | **零强制依赖（Python 3.8+ 标准库）** | **零强制依赖**（可选装加速库） |

> **会话获取补充通道**：除各端自带登录方式外，仓库还提供 **NPatch 重打包 + 凭证提取模块**（详见 [NPATCH_GUIDE.md](./NPATCH_GUIDE.md)），可从官方领克 App 4.3.3（Kiwi VM 加固）中捕获 UAA / GRIC 登录凭据并输出标准 `.lynkco_session.json`，供青龙面板、Python CLI 与 Android 客户端直接使用。

---

## 4. 核心组件全览

### 4.1 原生 Android 客户端 (`lynkco-app` v1.3.10)

独立 Android 工程（包名 `com.lynkco.assistant`，支持 Android 8.0+ / `minSdk 26`，`compileSdk 37`，Kotlin 2.x + Jetpack Compose + Material 3 + WorkManager + OkHttp + BouncyCastle）：

#### 1. 界面设计体系 (`ui/theme/GalleryTheme.kt` · `ui/components/GalleryComponents.kt`)
- 采用 **Apple Pure-White Gallery** 极简工业风视觉语言：纯白画布 (`#FFFFFF`)、四阶中性表面 (`#F5F5F7` / `#EAEAEF`)、高对比墨黑文字 (`#111113`) 与全局领克橙强调色 (`#E8521A`)。
- 内置克制减速动效曲线 `RamsEasing = cubic-bezier(0.22, 1, 0.36, 1)`、全局数据等宽数字排版 (`tnum`) 与 Edge-to-Edge 沉浸式状态栏/导航栏适配。
- 封装统一自定义组件库：`GallerySurface`、`GalleryButton`、`GalleryIconButton`、`GalleryTextField`、`GallerySwitch`、`GalleryPill`、`GalleryHairline`、`GallerySectionHeader`、`GalleryInlineAlert`、`GalleryBottomSheet`、`GalleryToastHost`、`UserAvatar`。

#### 2. 登录与极验风控 (`ui/LoginScreen.kt` · `ui/GeetestWebViewDialog.kt`)
- 支持 **4 种登录模式**：
  1. **短信验证码登录（推荐）**：内置极验 v4 原生 WebView 滑块 → 服务端二次校验并发送短信 → 60 秒倒计时 → 完成登录并自动绑定设备。
  2. **账号密码登录**：内置领克 `AesCrypto` 密码加密；若新设备触发 `untrusted.device` 设备风控，自动引导转入短信登录绑定。
  3. **手动导入 Token**：支持直接粘贴已有 `uaa_token` 与 `uaa_refresh_token` 快速接入会话。
  4. **导入 JSON**：支持粘贴或选择 App / Python 导出的 Session JSON 文件（`.lynkco_session.json`、青龙账号 JSON 等），兼容 `snake_case` / `camelCase` 字段与 JSON 数组首项；自动校验并刷新 UAA 会话后接入。
- **登录态失效自愈**：统一识别 HTTP 401 与 `user-login-invalid-expired` / `user-refresh-invalid-expired` / `user-crowded-out` 等业务码，自动清除本地失效凭据并退回登录页；后台定时任务同样会清除凭据并推送失效通知。
- 同一极验 WebView 组件统一复用于「发送短信」「密码登录」「领地伙伴打卡二次风控验证」三大场景。

#### 3. 主看板四大页签 (`ui/DashboardScreen.kt` · `ui/MainViewModel.kt`)
- **今日 (`TODAY`)**：打开或下拉刷新自动同步并执行每日安全签到；展示连续签到天数、补签卡余量、本周滚动签到条 (`WeekRollingStrip`) 与日常任务一键自动化区域（分享热爱、带「换一句」与自定义文案池的随机选文评论、领地伙伴打卡）。发评后本地记录当日完成状态，未开启自动评论时不阻塞顶部待办计数。
- **车况 (`VEHICLE`)**：多车画廊展示车牌、昵称、车型、车系、颜色、VIN、T-Box ID / ICCID；核心车况大字指标（剩余油量%、预估续航、总里程、平均油耗、12V 蓄电池电压、车内温度、引擎状态）；四轮胎压、车门锁、驻车制动、GPS 定位与车联未读告警/提醒消息。
- **权益 (`ASSETS`)**：Co 积分余额与累计获得、能量体（官方与成长值同一字段）、会员等级、勋章数、卡券、即将过期 Co 积分；**月度签到日历**支持点击漏签日期消耗补签卡一键补签；**领券中心**清晰区分免费可领 / 已领 / 积分券，支持一键拉取全部符合条件的免费券。
- **记录 (`RECORDS`)**：展示本机定时与 GitHub 云端签到运行状态，按时间倒序记录所有签到、补签、任务、云端部署、同步与云端回执日志。

#### 4. 设置七大子页 (`ui/SettingsScreen.kt`)
采用目录总览 + 独立子页导航架构，所有可编辑子页具备草稿状态管理与退出保护：
1. **云端自动签到 (`CLOUD`)**：填写 GitHub 仓库与 PAT，提供 3 步闭环操作（一键部署云端脚本与定时/评论配置 → 本地 SealedBox 加密同步 Secrets → 远程触发测试并拉取回执），顶部同步展示定时与自动评论状态，支持登录自动同步与 30 分钟后台轮询回执。
2. **定时策略 (`TIMER`)**：统一管理本机 WorkManager 每日定时、GitHub Actions 云端早晚双定时（带高峰时段提醒）、以及**自动发表评论总开关（默认关闭）与多行自定义评论文案池**。
3. **结果推送 (`PUSH`)**：可视化配置 8 种推送渠道（PushPlus / Server酱 / 企业微信 / 飞书 / 钉钉 / ntfy / Telegram Bot / Bark），一键同步到 GitHub Secrets。
4. **账号与车辆 (`ACCOUNT`)**：展示登录账号信息、会员属性与已绑定车辆列表详情。
5. **会话凭据 (`CREDENTIALS`)**：支持掩码/明文切换查看并逐项复制 UAA / GRIC 全部凭据及过期时间。
6. **导出与维护 (`EXPORT`)**：一键复制标准 `.lynkco_session.json`（与青龙脚本 / Python CLI 100% 互通）、复制状态摘要、立即触发本机 Worker 测试与安全登出。
7. **关于与更新 (`ABOUT`)**：设置首页直显版本与快捷更新入口；默认内置国内 5 节点加速池（`edgeone / cdn / hk.gh-proxy.org`、`gh-proxy.com`、`ghfast.top` + GitHub 直连兜底），启动每 6 小时自动检测最新 Release，支持排版清洗后的中文更新日志弹窗、进度条下载、JSON/APK 魔数/SHA-256 三重校验与 FileProvider 无缝覆盖安装。

#### 5. 后台任务与本地安全 (`worker/` · `util/` · `data/SessionStore.kt`)
- **`AutoSignWorker`**：基于 `WorkManager` 的 24 小时周期联网后台任务，按设定时间执行签到及已开启的自动评论，支持网络异常自动重试与高优先级系统通知。
- **`GitHubRunMonitorWorker`**：每 30 分钟轮询云端最新运行状态，新完成任务自动记录日志并弹本机通知。
- **`SessionStore`**：Android Keystore (`AES-256-GCM`) 强加密持久化本地凭据、PAT、配置与运行日志。

---

### 4.2 GitHub Actions 云端无人值守模板 (`github_template`)

位于 [`lynkco-app/app/src/main/assets/github_template/`](./lynkco-app/app/src/main/assets/github_template/)，既内置于 Android 客户端供一键部署，也可直接复制到个人私有仓库使用：

- **工作流编排 ([daily_checkin.yml](./lynkco-app/app/src/main/assets/github_template/daily_checkin.yml))**：
  - **早晚双定时错峰调度**：默认北京时间 `09:17` 主执行（`17 1 * * *`，UTC `01:17`）+ `21:23` 幂等补漏（`23 13 * * *`，UTC `13:23`），避开 GitHub Actions UTC 00/12 点高峰及整 5 分钟刻度；预留 `# SCHEDULE_START ... # SCHEDULE_END` 与 `# COMMENT_CONFIG_START ... # COMMENT_CONFIG_END` 锚点供 App 动态改写。
  - **防风控与幂等保护**：定时触发附带 `0–180s` 随机抖动 (`MAX_JITTER_SECONDS`)；配置 `concurrency` 互斥锁；`COMMENT_ONLY_PRIMARY=true` 确保自动评论仅在主定时时段执行一次，晚间补漏不重复发评；`workflow_dispatch` 支持精确切换全部单项开关（默认关闭 `enable_comment`）。
- **云端执行器 ([runner.py](./lynkco-app/app/src/main/assets/github_template/runner.py))**：
  - **自动续期与 Secret 回写保活**：探测 UAA Token 有效性，过期时自动刷新并通过 `GH_PAT` + `PyNaCl SealedBox` 加密回写 `LYNKCO_SESSION`。
  - **五项任务全幂等执行**：每日安全签到、分享热爱、可配置开关与 Base64 多行文案池的随机文章评论、领地伙伴打卡（无头遇风控温和跳过）、免费优惠券一键拉取（永久拦截积分券）。
  - **多渠道通知与 Issue 自愈**：每次输出 Markdown 至 `GITHUB_STEP_SUMMARY`，支持 8 渠道直推；登录态彻底失效时自动创建/追加告警 Issue，手机重新同步恢复后自动关闭该 Issue。

---

### 4.3 青龙面板脚本与 Python 命令行套件（5 个脚本）

> 详细部署与参数文档：👉 **[QINGLONG_GUIDE.md](./QINGLONG_GUIDE.md)**（青龙面板专项指南） · **[PYTHON_GUIDE.md](./PYTHON_GUIDE.md)**（Python 套件完整手册）

| 脚本文件 | 定位与核心能力 |
| --- | --- |
| [`lynkco_ql.py`](./lynkco_ql.py) | **青龙面板专用多账号脚本（单文件零强制依赖）**：内置青龙标准任务名 `new Env('领克APP每日任务')` 与错峰 Cron `17 9,21 * * *`；支持 `LYNKCO_ACCOUNTS` 全格式多账号解析（同名多条 `&` 拼接 / JSON / `#` 紧凑串 / 键值对）；本地持久化状态文件（带环境变量指纹热替换）+ 可选青龙 OpenAPI 双层 Token 保活；幂等执行安全签到、分享热爱、本地按日去重随机评论、领地伙伴打卡、免费领券与可选 GRIC 车况低油量/低电瓶告警；原生调用青龙 `notify.py` 并内置 8 渠道推送与按需静默模式。 |
| [`lynkco_collect.py`](./lynkco_collect.py) | **全功能采集与自动化主 CLI**：覆盖 UAA + GRIC 双网关签名（内置纯 Python AES-128-CBC 兜底）、无线 ADB 会话同步、交互登录与设备绑定、一键全套每日任务 (`--daily`)、补签 (`--supplement`)、日常任务/领券操作、青龙变量导出 (`--export-ql`)、实时车况与能力集采集（支持 `--no-gric` 仅采 UAA）、定时循环采集（JSON + Excel 友好 19 列 CSV）与 `--selftest` 离线自检。 |
| [`lynkco_login.py`](./lynkco_login.py) | **独立 UAA 登录与会话管理工具**：默认对接 `app-services.lynkco.com.cn`，支持极验 v4 配置查询 (`--geetest-config`)、自动二次校验 (`--gt-json`)、发短信 (`--send-sms`)、短信登录自动绑定设备 (`--sms`)、`AesCrypto` 密码登录 (`--pwd`)、Token 校验 (`--check`)、续期刷新 (`--refresh`) 与导出青龙变量 (`--export-ql`)，同步维护 `.lynkco_session.json` 与 `.lynkco_token`。 |
| [`lynkco_sign.py`](./lynkco_sign.py) | **轻量级社区签到 / 补签 CLI**：完整支持原生 `203760416` + KeyVault `SIGN_IN` 动态安全签到与 `40002` 重试、过期 Token 自动续期回写、本月签到日历 (`--calendar`)、补签卡补签 (`--supplement`) 与独立离线自检 (`--selftest`)。 |
| [`har_extract.py`](./har_extract.py) | **HAR 抓包全量凭据提取脚本**：解析 mitmproxy / Charles HAR 文件，自动剔除 Aliyun SLS 日志 token (`LOG STS.*`)，同时提取 UAA (`token` / `refreshToken` / `deviceId` / `accountId`) 与 GRIC RS256 JWT，支持 `--save-session` 直接写入 `.lynkco_session.json` 及 `--export-ql` 输出青龙变量。 |

<details>
<summary>展开查看 <code>lynkco_collect.py</code> 常用命令行参数速查表（全部 5 个脚本详解见 PYTHON_GUIDE.md）</summary>

| 参数 | 说明 |
| --- | --- |
| `--session <path>` | 会话持久化文件路径（默认 `.lynkco_session.json`） |
| `--out-dir <dir>` | 采集结果输出目录（默认 `collected_data/`） |
| `--adb-sync` / `--adb-target <addr>` | 从已 root 且登录领克 App 的无线 ADB 设备同步 UAA / GRIC 在线会话 |
| `--token` / `--refresh-token` | 手动导入 UAA 凭据（也支持 `LYNKCO_SESSION` / `LYNKCO_TOKEN` 环境变量） |
| `--login <mobile>` | 通过手机号 + Geetest v4 参数进行交互式登录（自动绑定设备） |
| `--daily` | 一键幂等执行全套每日任务（签到 + 分享热爱 + 领地伙伴打卡 + 免费领券；支持 `--with-comment`、`--comment-file`、`--dry-run`） |
| `--do-sign` / `--supplement <YYYY-MM-DD>` | 执行原生安全签到（可与其它任务参数自由组合）/ 消耗补签卡按日期补签 |
| `--list-tasks` / `--do-share` / `--do-comment` | 查询任务清单 / 执行分享热爱闭环 / 对随机或指定文章发表评论（传 `auto` 随机选文案） |
| `--do-partner-clockin` / `--partner-id <hbId>` | 自动筛选可用领地伙伴门店并提交到店打卡评价 |
| `--list-coupons` / `--pull-coupons` | 扫描领券中心全部在架券 / 一键领取全部免费优惠券（永久跳过 Co 积分券） |
| `--export-ql` / `--ql-format` / `--remark` | 将当前会话导出为青龙面板 `LYNKCO_ACCOUNTS` 格式（支持 `json` / `hash`） |
| `--no-gric` / `--include-capabilities` | 跳过 GRIC 仅采 UAA / 在车况采集中附带车辆完整能力集 |
| `--loop` / `--interval <sec>` / `--json` | 开启定时循环采集（默认 300s）/ 仅输出原始 JSON 便于管道集成 |
| `--debug` / `--selftest` | 打印网关 HTTP 状态与业务码 / 运行离线算法与逻辑自检 |

</details>

---

### 4.4 配套说明与全量协议文档

| 文档文件 | 定位与核心内容 |
| --- | --- |
| **[QINGLONG_GUIDE.md](./QINGLONG_GUIDE.md)** | **青龙面板部署与多账号指南**：订阅拉库与单文件上传、4 种凭据获取途径、多账号环境变量全格式、25+ 环境变量速查表、本地状态 + OpenAPI 双层保活、`notify.py` 静默策略、GRIC 低油量/低电瓶提醒与排错 FAQ。 |
| **[PYTHON_GUIDE.md](./PYTHON_GUIDE.md)** | **Python 脚本套件完整手册**：5 个脚本能力矩阵、零依赖兜底架构、`.lynkco_session.json` 跨端互通规范、各脚本全量参数与实战示例、19 列 CSV 输出字典与一键离线自检。 |
| **[NPATCH_GUIDE.md](./NPATCH_GUIDE.md)** | **NPatch 重打包与凭证提取指南**：官方 App 4.3.3 Kiwi VM 加固分析、NPatch 360 误判修复、`UniverseSecNo2` 自杀拦截原理、模块构建、重打包命令、安装验证、常见排障与回滚步骤。 |
| **[API_DOCUMENTATION.md](./API_DOCUMENTATION.md)** | **双网关逆向与全量接口手册（9 大章节）**：UAA H5/原生 + KeyVault、GRIC TSP v2.1 签名与加密校验向量、登录风控与会话生命周期、资产/签到/任务/分享/评论/领地伙伴打卡/领券中心/实时车况已验证接口及 APK 扩展接口索引。 |
| **[CHANGELOG.md](./CHANGELOG.md)** | **版本更新日志**：按语义化版本记录 `v1.3.0` 至 `v1.3.10` 的详细中文更新说明，并由 CI 自动同步至 GitHub Releases。 |

---

### 4.5 NPatch 重打包与凭证提取模块（官方 App 会话提取，进阶）

> 完整背景、逆向分析、构建/安装/排障/回滚步骤见 👉 **[NPATCH_GUIDE.md](./NPATCH_GUIDE.md)** · 模块源码与构建说明见 [`lynkco-npatch-module/`](./lynkco-npatch-module/)

官方领克 App (`com.lynkco.customer` 4.3.3) 使用 **Kiwi VM** 加固，直接重打包会被 `UniverseSecNo2` 反篡改检查在启动约 6 秒时通过内联 `svc #0` 发出 `kill(getpid(), 24/9)` 自杀。仓库提供一套已验证的 NPatch 重打包 + 凭证提取模块方案：

- **凭证提取模块 (`lynkco-npatch-module/`)**：旧版 Xposed API 模块，作用域 `com.lynkco.customer`，包名 `com.lynkco.npatch.cred`，带独立桌面界面「LynkCo凭证提取」。
  - **Hook 点**：`okhttp3.Request$Builder.build()`、`RealInterceptorChain.proceed()`、`UserToken`、`SWUserSessionComponent`、`DeviceIdObserver`。
  - **捕获内容**：UAA `token` / `refreshToken` / `deviceId` / `accountId`、GRIC RS256 JWT（Access / Refresh）及过期时间，合并写入 `/sdcard/Android/data/com.lynkco.customer/files/lynkco_session.json`（字段与仓库标准会话一致，并尝试写 `/sdcard/Download/lynkco_session.json`）。
  - **独立界面**：查看模块状态与当前凭证、开关捕获、复制 JSON、清空/刷新、打开 NPatch 管理器；并可配置内置 **Kiwi 守卫**（启用开关、查看/编辑脚本、恢复默认），配置存于 SharedPreferences `lynkco_cred_store`，重启领克 App 后生效。
  - **请求抓包**：Hook `RealInterceptorChain.proceed()` 记录 OkHttp 请求 / 响应（方法、URL、状态码、耗时、进程、头与文本正文，正文截断 2 KB、保留最近 60 条），通过 Provider `put_capture` 写入本 APP `files/captures.jsonl`；首页「查看抓包记录」进入列表页查看详情，支持单段复制与「复制 cURL」导出，默认开启（`capture_requests_enabled`）。
  - **状态同步**：通过 `content://com.lynkco.npatch.cred.creds`（`get_state` / `get_config` / `put_capture` 等）在模块进程与独立界面间同步状态、配置与抓包记录。
- **Kiwi 守卫 (`app/src/main/assets/frida/kiwi_guard.js` v2)**：随 Frida Gadget 17.9.1 在目标进程启动最早阶段加载，拦截 `libKwProtectSDK.so + 0x7301d0` 的 kill 包装函数，并仅对来自 Kiwi 模块调用方的 `exit/_exit/abort`（按返回地址 LR 限定）与 9/24 信号调用做拦截；主进程与 `:channel` 等子进程均加载守卫，且不 hook liblog / `android.util.Log` 以避免主线程卡顿与 ANR。
- **重打包要点**：使用包含 360 误判修复的 NPatch 876 构建（`jar-v1.1.0-876-release.jar`）；去签等级必须 `-l 3 --hidelibs`（`-l 4` 会更快触发 `UniverseSecNo2 No13`），可 `-m` 内嵌模块或 `--manager` 本地模式（模块单独安装并在 NPatch Manager 中启用）。`-m` 为变长参数，目标 APK 必须写在 `-m` 前面。
- **模块构建**：

```bash
cd lynkco-npatch-module
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk（复制为 lynkco-npatch-cred-v1.1.0.apk 供 -m 嵌入）
```

> 模块 APK、重打包产物、Frida 守卫日志与本地 Gradle 构建目录均已由 `.gitignore` 排除，仓库只保留模块源码、资产与文档。

---

## 5. 关键工程打磨与特性亮点

从早期脚本原型迭代至 **v1.3.10**，项目重点打磨并验证了以下关键工程细节：

1. **双渠道 AliCloud 网关签名与 OkHttp `Content-Type` 精确匹配**：完整分离 H5 Key (`204644386`) 与原生 Key (`203760416` + `SWGeelyCode` + `Content-MD5` + RFC 1123 `Date`)，修复字节流 `Content-Type` 隐式追加 charset 导致的验签失败与 `HTTP 403 Unauthorized Consumer`。
2. **KeyVault 动态防重放签名与 `40002` 轮转自愈**：还原 `libkeyvault.so` `SIGN_IN` 场景签名算法（`SHA-256` 绑定 `ts|nonce|sceneParams|SIGN_IN|secret`），在 Android、GitHub Actions、青龙面板与 Python CLI 四端统一实现 `code == "40002"` 自动刷新动态密钥重试及旧版降级兜底。
3. **纯 JVM Libsodium `crypto_box_seal` 零 Native 依赖加密 (`GitHubSealedBox.kt`)**：基于 BouncyCastle 纯 JVM 实现 `X25519 + Blake2b + XSalsa20-Poly1305`，通过与真实 `PyNaCl` 的跨语言互解密与防篡改单测，让 Android 端免 `.so` 直连 GitHub Secrets 公钥加密 API。
4. **手机端零电脑一键部署与云端配置热更新 (`GitHubSecretsClient.kt`)**：支持初始化空仓库或增量更新云端模板；修改定时或自动评论配置后自动完成北京时间到 UTC 跨日换算与 YAML 锚点块替换，确保云端默认错峰且仅在主定时时段发评防重复刷评。
5. **零强制依赖青龙面板多账号套件 (`lynkco_ql.py`)**：内置经向量逐字节校验的纯 Python `AES-128-CBC` 与 `urllib` 兜底，在无第三方库的容器中也可运行全部 UAA + GRIC 任务；独创环境变量指纹热替换状态文件 + 可选青龙 OpenAPI 双层保活、本地按日评论去重与低油量/低电瓶提醒。
6. **领券中心 `POST {}` 协议修正与双重安全护栏**：全端统一使用 `POST {}` 拉取与领券，强制拦截一切 Co 积分兑换券（`couponGetType == 2` 或 `integralNumber > 0`），自动温和跳过车型/等级门槛不符券，绝不误扣积分。
7. **极验 Geetest v4 真环境对接与多场景复用 (`GeetestWebViewDialog.kt`)**：直接加载 `captcha4.geely.com` 官方验证页彻底消除设备环境异常风控，并统一复用于短信、密码与领地伙伴打卡二次校验。
8. **应用内国内多节点加速自动更新 & 自动化中文 Release 流水线**：内置国内 5 节点加速池自动故障切换与直连回退，结合 Release JSON / APK 魔数 / SHA-256 三重防劫持校验与 `CHANGELOG.md` 自动生成发布说明。
9. **全链路脱敏与跨端离线测试闭环**：全仓库源码、脚本与文档零个人凭据残留；**6 套 Python 离线自检 + 27 项 Android JUnit 单元测试**全部采用合成向量并通过验证。
10. **Kiwi VM 反篡改逆向与 NPatch 重打包自愈**：定位 `UniverseSecNo2` 运行时解密区中的 raw-syscall kill 包装（`libKwProtectSDK.so + 0x7301d0`）与命中日志 LR（`+0x732d08` / `+0x73d30c`），用「Frida Gadget + LR 限定 exit 拦截 + 全子进程加载」绕过启动自杀；同时升级 NPatch 至 876 构建修复 `is360ProtectedApk()` 对 `assets` 中 `*360*` 条目的误判，实现重打包版官方 App 正常登录并自动导出标准会话。

---

## 6. 仓库目录结构与代码地图

```text
lynkco-assistant/
├── .github/
│   ├── workflows/release-apk.yml              # 版本号变更自动测试、构建 APK 并发布 GitHub Release
│   └── scripts/generate_release_notes.py      # 优先提取 CHANGELOG.md 详细中文日志 + 自动汇总提交统计
├── CHANGELOG.md                               # 语义化版本中文更新日志
├── README.md                                  # 项目全景说明与快速开始指南
├── QINGLONG_GUIDE.md                          # 青龙面板多账号部署、环境变量与双层保活指南
├── PYTHON_GUIDE.md                            # Python 脚本套件完整参数与使用手册
├── API_DOCUMENTATION.md                       # 领克 UAA / GRIC 网关签名与全量接口文档
├── NPATCH_GUIDE.md                            # 官方 App NPatch 重打包 + 凭证提取模块说明与排障
├── LICENSE                                    # MIT 开源许可证
├── requirements.txt                           # Python CLI 可选加速依赖清单 (cryptography, requests)
├── lynkco_ql.py                               # 青龙面板专用多账号无人值守脚本（单文件零强制依赖）
├── lynkco_collect.py                          # 全功能 UAA + GRIC 采集与自动化主 CLI
├── lynkco_login.py                            # 独立 UAA 登录、刷新与青龙变量导出工具
├── lynkco_sign.py                             # 轻量级社区原生安全签到 / 日历 / 补签 CLI
├── har_extract.py                             # 从 HAR 抓包提取 UAA + GRIC 完整会话工具
├── lynkco-npatch-module/                      # NPatch / Xposed 凭证提取模块 (com.lynkco.npatch.cred v1.1.0)
│   ├── README.md                              # 模块说明、Hook 点、请求抓包、构建与使用
│   ├── CHANGELOG.md                           # 模块更新日志（自动发布说明数据源）
│   ├── app/build.gradle.kts                   # compileSdk 37 / minSdk 28 / Java 17
│   ├── app/libs/xposed-api-stub.jar           # 编译期 Xposed API 桩（compileOnly）
│   ├── app/src/main/
│   │   ├── AndroidManifest.xml                # 独立界面 + ContentProvider + xposed 元数据
│   │   ├── assets/
│   │   │   ├── xposed_init                    # 模块入口 LynkcoCredModule
│   │   │   └── frida/
│   │   │       ├── kiwi_guard.js              # Kiwi UniverseSecNo2 自杀拦截脚本 (v2)
│   │   │       └── libgadget.so               # Frida Gadget 17.9.1 (android arm64)
│   │   ├── java/com/lynkco/npatch/cred/
│   │   │   ├── LynkcoCredModule.java          # Xposed Hook 主体、凭证合并与 OkHttp 请求抓包
│   │   │   ├── CredentialProvider.java        # content://...creds 状态/凭证/配置/抓包同步
│   │   │   ├── CredStore.java                 # SharedPreferences 状态配置 + captures.jsonl 存储
│   │   │   ├── MainActivity.java              # 「LynkCo凭证提取」独立界面
│   │   │   └── CaptureActivity.java           # 「请求抓包」列表 / 详情 / cURL 导出界面
│   │   └── res/
│   │       ├── drawable/ic_module.xml
│   │       └── values/styles.xml              # 品牌主题 AppTheme
│   └── tools/xposed-stub/src/                 # 旧版 Xposed API 桩源码（编译用）
└── lynkco-app/                                # 原生 Android 客户端工程 (com.lynkco.assistant v1.3.10)
    ├── build.gradle.kts / settings.gradle.kts / gradle.properties
    ├── gradlew / gradlew.bat / gradle/wrapper/
    └── app/
        ├── build.gradle.kts                   # Gradle 配置 (minSdk 26, targetSdk 34, compileSdk 37)
        └── src/
            ├── main/
            │   ├── AndroidManifest.xml        # INTERNET + POST_NOTIFICATIONS，禁用明文流量与云备份
            │   ├── assets/github_template/    # 内置 GitHub Actions 云端模板（一键部署源）
            │   │   ├── daily_checkin.yml      #   早晚双定时 + 评论配置块 + 手动开关 Workflow
            │   │   ├── runner.py              #   云端幂等执行 / 自动续期回写 / 8 渠道推送 / Issue 告警
            │   │   ├── requirements.txt       #   PyNaCl 依赖
            │   │   └── README.md              #   模板独立使用说明
            │   └── java/com/lynkco/assistant/
            │       ├── LynkCoApp.kt           #   Application 初始化（通知渠道与定时 Worker 调度）
            │       ├── MainActivity.kt        #   Edge-to-Edge 入口、通知权限引导与路由编排
            │       ├── crypto/
            │       │   ├── LynkCoCrypto.kt    #   UAA H5/原生、KeyVault、AesCrypto、GRIC v2.1、VIN AES
            │       │   └── GitHubSealedBox.kt #   纯 JVM Libsodium crypto_box_seal 实现
            │       ├── data/
            │       │   ├── Models.kt          #   会话/车况/权益/领券/推送渠道/任务数据模型
            │       │   └── SessionStore.kt    #   Android Keystore AES-GCM 加密持久化
            │       ├── network/
            │       │   ├── LynkCoApiClient.kt #   UAA & GRIC 全业务 API 客户端
            │       │   ├── GitHubSecretsClient.kt # GitHub Secrets/Contents/Actions API & YAML 块渲染
            │       │   └── AppUpdateClient.kt #   Releases 检测、国内多节点加速下载与 SHA-256 校验
            │       ├── ui/
            │       │   ├── MainViewModel.kt   #   单向状态流与全场景业务编排
            │       │   ├── LoginScreen.kt     #   短信 / 密码 / Token / JSON 四模式登录页
            │       │   ├── GeetestWebViewDialog.kt # 极验 Geetest v4 原生 WebView 对话框
            │       │   ├── AppUpdateSheet.kt  #   应用内自动更新日志排版、进度与安装弹窗
            │       │   ├── DashboardScreen.kt #   今日 / 车况 / 权益 / 记录四大主页签
            │       │   ├── SettingsScreen.kt  #   云端 / 定时 / 推送 / 账号 / 凭据 / 导出 / 关于七大子页
            │       │   ├── components/GalleryComponents.kt # 统一 Gallery UI 组件库
            │       │   └── theme/GalleryTheme.kt           # Apple Pure-White Gallery 主题与动效
            │       ├── worker/
            │       │   ├── AutoSignWorker.kt           # 本机 WorkManager 每日定时自动签到/评论
            │       │   └── GitHubRunMonitorWorker.kt   # 每 30 分钟轮询云端结果弹本机通知
            │       └── util/
            │           ├── Notifier.kt        #   系统高优先级通知封装
            │           └── ApkInstaller.kt    #   FileProvider 覆盖安装与未知来源权限引导
            └── test/java/com/lynkco/assistant/
                ├── LynkCoCryptoTest.kt        # 10 项加密/签名/会话导出/有效文章列表与评论池单元测试
                ├── GitHubSealedBoxTest.kt     # 9 项 PyNaCl 互通/防篡改/推送/Cron 与评论块渲染单元测试
                └── AppUpdateClientTest.kt     # 8 项版本比对/Release 解析/加速池/APK 头/日志与哈希单元测试
```

---

## 7. 快速开始

### 7.1 使用 Android 客户端（推荐）

#### 1. 安装 APK 或从源码构建
- **直接安装**：前往 [GitHub Releases](https://github.com/STlxx-lin/lynkco-assistant/releases) 下载 `lynkco-assistant-v1.3.10-release.apk`（附 `SHA256SUMS.txt` 校验文件），安装到 Android 8.0+ 设备即可使用；后续新版本可在 App 内默认走国内加速节点自动检测并覆盖升级。
- **自动发版流水线**：在 [CHANGELOG.md](./CHANGELOG.md) 补充新版本说明并在 [build.gradle.kts](./lynkco-app/app/build.gradle.kts) 中提升 `versionName` / `versionCode` 推送至 `main` 后，[.github/workflows/release-apk.yml](./.github/workflows/release-apk.yml) 会自动运行单测、编译签名 APK 并发布 GitHub Release。
- **模块自动发版流水线**：在 [lynkco-npatch-module/CHANGELOG.md](./lynkco-npatch-module/CHANGELOG.md) 补充说明并在 [模块 build.gradle.kts](./lynkco-npatch-module/app/build.gradle.kts) 中提升 `versionName` / `versionCode` 推送至 `main` 后，[.github/workflows/release-module-apk.yml](./.github/workflows/release-module-apk.yml) 会自动构建并发布 `module-v<versionName>` Release（APK / `SHA256SUMS.txt` / 中文发布说明）；仅改动模块源码时也会自动构建并上传 Actions 产物。
- **源码自行编译**（需 JDK 17+ 与 Android SDK）：

```bash
cd lynkco-app
# 新建 local.properties 并指定本机 Android SDK 路径，例如：
# sdk.dir=/path/to/Android/sdk
./gradlew assembleRelease
# 编译产物路径：lynkco-app/app/build/outputs/apk/release/
```

#### 2. 登录领克账号
打开 **领克签到助手**，选择 **短信验证码登录**（推荐）、**账号密码登录**、**手动导入 Token** 或 **导入 JSON**（支持粘贴或选择 App / Python 导出的 Session JSON 文件）完成登录；登录后自动同步个人积分、能量体、任务、月度签到状态与实时车况。

#### 3. 3 步开启 GitHub 云端每天自动签到（免手机后台保活）
1. 在 GitHub 新建一个**私有仓库**（例如 `my-lynkco-checkin`）。
2. 生成一个仅授权该仓库的 **Fine-grained PAT**（`Settings → Developer settings → Personal access tokens → Fine-grained tokens`），勾选 4 项 `Read and write` 权限：
   - `Secrets`、`Actions`、`Contents`、`Workflows`
   - *(部署完成后日常运行仅需 `Secrets` + `Actions`；若用 Classic PAT 则勾选 `repo` 与 `workflow`)*
3. 在手机 **领克签到助手 → 设置 → 云端自动签到** 填入仓库名 (`owner/repo`) 与 PAT：
   - 点击 **第 1 步「部署自动签到脚本」** 推送模板与定时/评论策略；
   - 按需在 **定时策略** 与 **结果推送** 子页设置时间、自动评论与通知渠道；
   - 点击 **第 2 步「同步登录信息到 GitHub」** 本地加密写入 Secrets；
   - 点击 **第 3 步「立即云端测试」**，约 30 秒后点 **「查结果并弹通知」** 验证通过即可长期无人值守。

---

### 7.2 青龙面板多账号部署（单文件零依赖）

仓库根目录提供青龙面板专用脚本 **[`lynkco_ql.py`](./lynkco_ql.py)**（Python 3.8+ 零强制外部依赖），完整图文步骤、25+ 环境变量表、OpenAPI 回写与排错指南见 👉 **[QINGLONG_GUIDE.md](./QINGLONG_GUIDE.md)**：

1. **添加脚本（二选一）**：
   - **订阅拉库（推荐）**：青龙「订阅管理 → 创建订阅」，链接填 `https://github.com/STlxx-lin/lynkco-assistant.git`（国内可加镜像前缀），白名单填 `lynkco_ql\.py`，文件后缀填 `py`。运行后自动生成定时任务 `领克APP每日任务`（默认错峰 Cron `17 9,21 * * *`）。
   - **单文件上传**：直接上传 `lynkco_ql.py` 至 `/ql/data/scripts/`，手动新建定时任务 `task lynkco_ql.py`。
2. **配置环境变量 `LYNKCO_ACCOUNTS`**：
   - 最简方式：在手机 `lynkco-app`「设置 → 导出与维护」复制标准 Session JSON，直接粘贴到青龙环境变量 `LYNKCO_ACCOUNTS`。
   - 多账号方式：在青龙新建**多条同名** `LYNKCO_ACCOUNTS` 变量（每条一个账号，支持 JSON 或 `uaa_token#uaa_refresh_token#uaa_device_id#备注`）。
3. **可选常用增强变量**：
   - `LYNKCO_NOTIFY_MODE=on_change`：晚间补漏若无新增完成项或告警则静默，避免重复打扰；
   - `LYNKCO_ENABLE_COMMENT=true`：开启随机文章评论（内置本地每日去重，最多每天 1 次）；
   - `LYNKCO_ENABLE_VEHICLE=true`：在推送中附加绑定车辆油量/续航/里程/电瓶电压与低油量告警；
   - `QL_CLIENT_ID` & `QL_CLIENT_SECRET`：启用青龙 OpenAPI 自动同步回写刷新后的 Token（不配也默认通过本地状态文件自动保活）。

---

### 7.3 手动部署 GitHub Actions 云端模板

若不通过手机 App 一键部署，可将 [`lynkco-app/app/src/main/assets/github_template/`](./lynkco-app/app/src/main/assets/github_template/) 中的文件复制到个人私有仓库（`daily_checkin.yml` 置于 `.github/workflows/daily_checkin.yml`），详情见 [模板 README](./lynkco-app/app/src/main/assets/github_template/README.md)。

<details>
<summary>展开查看 GitHub Actions 全部 Secrets 速查表</summary>

| Secret 名称 | 必需 | 说明 |
| --- | :---: | --- |
| `LYNKCO_SESSION` | ✅ | 领克登录会话 JSON（推荐由 Android 客户端加密同步或从本地 `.lynkco_session.json` 导出） |
| `GH_PAT` | 推荐 | 用于续期 Token 后自动加密回写最新 `LYNKCO_SESSION` 到 Secret 实现长期保活 |
| `PUSHPLUS_TOKEN` | 可选 | PushPlus 微信推送 Token |
| `SERVERCHAN_SENDKEY` | 可选 | Server酱 Turbo SendKey |
| `WECOM_WEBHOOK` | 可选 | 企业微信群机器人 Webhook URL |
| `FEISHU_WEBHOOK` | 可选 | 飞书自定义机器人 Webhook URL |
| `DINGTALK_WEBHOOK` | 可选 | 钉钉自定义机器人 Webhook URL |
| `NTFY_URL` / `NTFY_TOKEN` | 可选 | ntfy 跨平台推送主题地址（如 `https://ntfy.sh/随机主题名`），公共主题 Token 可留空 |
| `TG_BOT_TOKEN` / `TG_CHAT_ID` | 可选 | Telegram Bot Token 与目标 Chat ID |
| `BARK_URL` | 可选 | Bark iOS 推送地址（如 `https://api.day.app/你的Key`） |

</details>

---

### 7.4 使用 Python 命令行采集与自动化工具

需要 Python 3.8+（推荐 3.10+；零第三方库即可运行，安装 `requirements.txt` 可启用连接池与原生 OpenSSL 加速），全部 5 个脚本的详细参数与输出字段说明见 👉 **[PYTHON_GUIDE.md](./PYTHON_GUIDE.md)**：

```bash
pip install -r requirements.txt  # 可选加速依赖

# 1. 登录或从无线 ADB / HAR 获取会话（自动保存标准 .lynkco_session.json）
python lynkco_login.py --sms --mobile 138xxxxxxxx --code 123456
python lynkco_collect.py --adb-sync --adb-target 192.168.1.100:5555
python har_extract.py capture.har --save-session

# 2. 一键幂等执行全套每日任务 / 单独签到与补签 / 导出青龙面板变量
python lynkco_collect.py --daily
python lynkco_sign.py --calendar
python lynkco_sign.py --supplement 2026-12-10
python lynkco_collect.py --export-ql --remark 主号

# 3. 采集一次个人资产、签到状态与实时车况（写入 collected_data/lynkco_latest.json 与 lynkco_metrics.csv）
python lynkco_collect.py
python lynkco_collect.py --loop --interval 300   # 每 5 分钟定时循环记录
```

---

### 7.5 从官方 App 提取最新会话（NPatch 进阶方案）

当不方便在第三方客户端重新登录、或需要直接沿用官方领克 App 会话时，可使用 **[NPATCH_GUIDE.md](./NPATCH_GUIDE.md)** 中的 NPatch 重打包 + 凭证提取方案（仅建议在个人车主自有设备上用于学习研究）：

1. **构建模块**：`cd lynkco-npatch-module && ./gradlew assembleDebug`（或 `assembleRelease`），把生成 APK 复制为 `lynkco-npatch-cred-v1.1.0.apk`；也可直接使用 GitHub Release（`module-v*`）中的自动构建产物。
2. **重打包官方 APK**：使用 NPatch 876 构建（`jar-v1.1.0-876-release.jar`）按 `-l 3 --hidelibs` 去签重打包，并用 `-m` 内嵌模块（或 `--manager` 本地模式单独安装模块后在 NPatch Manager 启用），详见 [NPATCH_GUIDE.md §4](./NPATCH_GUIDE.md#4-构建步骤)。
3. **安装并登录**：安装重打包后的 APK，打开官方 App 登录；内置 Frida 守卫会拦下 `UniverseSecNo2` 自杀检查，模块自动将 UAA / GRIC 凭据写入 `/sdcard/Android/data/com.lynkco.customer/files/lynkco_session.json`，桌面应用「LynkCo凭证提取」可查看、复制、清空凭证并配置守卫。
4. **导出给其它端使用**：

```bash
adb pull /sdcard/Android/data/com.lynkco.customer/files/lynkco_session.json .lynkco_session.json
python lynkco_collect.py --daily
```

---

## 8. 离线测试与算法验证

项目内置 **6 套 Python 离线自检 + 27 项 Android JUnit 单元测试**，无需登录真实账号即可验证全部加密、签名、解析与业务护栏：

```bash
# 1. 青龙面板脚本离线自检（纯 Python AES + 多账号解析 + 本地状态保活热更新 + 免费券护栏 + 评论去重）
python lynkco_ql.py --selftest

# 2. Python 主采集器离线自检（AES VIN + AesCrypto + GRIC v2.1 + UAA H5/原生 + SIGN_IN + 任务/领券/青龙导出）
python lynkco_collect.py --selftest

# 3. 轻量签到 / 登录 / HAR 提取脚本离线自检
python lynkco_sign.py --selftest
python lynkco_login.py --selftest
python har_extract.py --selftest

# 4. GitHub Actions 云端脚本离线自检（原生签名 + KeyVault + 免费/积分券拦截 + PyNaCl SealedBox）
python lynkco-app/app/src/main/assets/github_template/runner.py --selftest

# 5. Android 客户端 27 项 JUnit 单元测试
cd lynkco-app
./gradlew testDebugUnitTest
```

Android 单元测试覆盖清单（共 27 项）：
- **`LynkCoCryptoTest`（10 项）**：AES-128-CBC VIN 加密、GRIC v2.1 POST 签名、GRIC GET Query 规范化、UAA H5 Query 排序与占位空行、登录密码 `AesCrypto` 小写十六进制输出、原生 UAA (`203760416`) GET/POST (`Content-MD5`) 签名、`KeyVault SIGN_IN` 动态场景签名、Python 兼容 Session JSON 导出格式、探索文章列表过滤（剔除无 `id` 社区动态）与自定义多行评论文案池解析。
- **`GitHubSealedBoxTest`（9 项）**：真实 `PyNaCl` 跨语言密文解密、UTF-8 JSON 往返加解密与开销校验、Poly1305 密文篡改拒绝、仓库 URL 规范化、8 渠道推送 Secrets 映射、北京时间转 UTC 跨日 Cron 换算、Workflow YAML `# SCHEDULE_START ... # SCHEDULE_END` 与 `# COMMENT_CONFIG_START ... # COMMENT_CONFIG_END` 块渲染、以及默认云端定时错峰校验。
- **`AppUpdateClientTest`（8 项）**：语义化版本与预发布号比对、GitHub Release JSON 解析与 Release APK 优选、草稿/无 APK 过滤、`SHA256SUMS.txt` 与 Release 正文哈希提取、默认国内多节点加速池优先级/去重与直连回退、APK ZIP 魔数防劫持校验、更新弹窗日志清洗排版、文件名安全清洗与真实文件 SHA-256 计算。

---

## 9. 安全与隐私设计

1. **零个人凭据残留**：仓库源码、文档、内置模板与 Release APK 均已完成脱敏审计，不包含任何真实手机号、VIN 车架号、账号 ID、在线 Token 或本机路径；青龙与云端推送日志自动对昵称、车牌、VIN 脱敏。
2. **本地强加密与最小权限**：Android 端使用 Android Keystore (`AES-256-GCM`) 加密存储全部凭据，`AndroidManifest.xml` 显式声明 `allowBackup="false"` 与 `usesCleartextTraffic="false"`；Python 端保存的会话与状态文件自动尝试设置 `0600` 权限。
3. **云端端到端加密**：手机端通过纯 JVM Libsodium `crypto_box_seal` 使用目标仓库公钥本地加密后再上传至 GitHub Actions Secrets，明文凭据永不写入 Git 历史。
4. **防误提交保护**：根目录 [`.gitignore`](./.gitignore) 已默认屏蔽 `.lynkco_session.json`、`.lynkco_token`、`.lynkco_ql_state.json`、`collected_data/`、`*.har`、`*.apk`、`lynkco-app/local.properties`、`lynkco-npatch-module/` 的 Gradle 构建目录与 `local.properties` 等本地运行与构建产物。
5. **NPatch 重打包方案边界**：`lynkco-npatch-module` 仅在本地设备上捕获凭据并写入官方 App 外部私有目录（`/sdcard/Android/data/com.lynkco.customer/files/lynkco_session.json`），不向任何第三方服务器上传；模块 APK、重打包产物、Frida 守卫日志与 UI 调试文件均不进入版本库，仓库只保留源码、资产与文档。

---

## 10. 常见排错速查

| 常见现象 | 原因说明 | 处理方式 |
| --- | --- | --- |
| `code: "user-crowded-out"` / `"user-login-invalid-expired"` | 同一账号在官方领克 App 或其他设备重新登录，旧端会话被服务端顶掉 | Android 端自动清除失效凭据并退回登录页，可重新登录或使用「导入 JSON」快速接入；GitHub 端点击「同步登录信息到 GitHub」；青龙端更新 `LYNKCO_ACCOUNTS`（脚本检测到变量变更会自动覆盖旧缓存） |
| `code: "untrusted.device"` | 密码登录在新生成 `deviceId` 上触发设备风控 | 按提示改用短信验证码登录一次完成设备绑定 |
| `code: "40002"`（安全签到时） | `SIGN_IN` 动态密钥已轮转 | 全端脚本与客户端均已内置自动重新拉取 `/app/signature/secret` 并重试机制 |
| `code: "need.validate.check"`（领地伙伴打卡） | 门店打卡触发极验风控滑块 | Android 端自动拉起极验滑块二验；GitHub Actions 与青龙面板无头环境自动温和跳过不报错 |
| 领券返回 `"抱歉，您不符合领取条件呢~"` | 优惠券带有特定车型、能量体等级或新老车主门槛 | 全端自动归类跳过，不影响其余免费券领取；Co 积分券永久拦截跳过 |
| 自动发表评论后官方任务列表仍显示未完成 | 官方「评论加精」任务需评论被加精才变绿，并非普通发评 | Android 与青龙端均已改为本地记录当日日期去重与展示完成状态，云端默认仅主定时执行一次 |
| 青龙晚间定时未收到通知 | 设置了 `LYNKCO_NOTIFY_MODE=on_change` 且晚间全部任务均为幂等跳过 | 预期行为；如需每次运行都推送请改为 `always`，更多青龙排错见 [QINGLONG_GUIDE.md §11](./QINGLONG_GUIDE.md#11-常见问题与排错) |
| NPatch 重打包版启动约 6 秒闪退 / `UniverseSecNo2 [hit]` 后被杀 | Kiwi VM 反篡改检查未被守卫拦下，或 NPatch 版本/去签等级不对 | 确认使用 NPatch 876 构建、`-l 3 --hidelibs`、模块 APK 为最新 v2 守卫，并检查 `kiwi_guard.log` 是否有 `hooked Kiwi kill wrapper`；详见 [NPATCH_GUIDE.md §7](./NPATCH_GUIDE.md#7-常见问题排查) |
| NPatch 重打包版「社区」页空白 / 启动 ANR | 旧版守卫全局替换 libc exit/abort 破坏 Weex/JSC，或 hook 了 liblog/`android.util.Log` | 换用 v2 守卫（按 LR 限定 attach）并移除日志 Hook，重新构建打包后重启 App；详见 [NPATCH_GUIDE.md](./NPATCH_GUIDE.md) |
| NPatch 重打包版 `INSTALL_FAILED_USER_RESTRICTED` | MIUI/HyperOS 限制 Shell 安装 | 推送 APK 到 `/sdcard/Download/` 后用系统安装器手动放行，或已安装同签名包后使用 `adb install -r -d`；详见 [NPATCH_GUIDE.md §5](./NPATCH_GUIDE.md#5-安装) |

更多协议级错误码与抓包排错细节，请查阅 [API_DOCUMENTATION.md §9.2](./API_DOCUMENTATION.md#92-常见错误与排错对照表)。

---

## 11. 版本日志、免责声明与开源许可

- **版本更新记录**：查看 **[CHANGELOG.md](./CHANGELOG.md)** 或访问 **[GitHub Releases](https://github.com/STlxx-lin/lynkco-assistant/releases)** 获取各版本详细中文变更说明与安装包。
- **免责声明**：本项目为非官方开源工具，与领克汽车（Lynk & Co）及吉利控股集团无任何官方关联。所有代码、脚本与接口文档仅供**个人车主学习研究、个人车况记录与日常自动化便利**使用，请遵守目标平台服务条款并合理控制调用频率，严禁用于商业用途、恶意刷接口或违反法律法规的场景。使用本项目产生的一切后果由使用者自行承担。
- **开源许可**：本项目采用 **[MIT License](./LICENSE)** 开源许可协议。
