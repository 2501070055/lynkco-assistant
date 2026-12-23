# 更新日志 (LynkCo NPatch 凭证提取模块)

本模块遵循语义化版本号；每次修改 `lynkco-npatch-module/app/build.gradle.kts` 中的 `versionName` 并推送至 `main` 时，GitHub Actions 会自动提取本文件中对应版本的详细中文说明并发布到 GitHub Releases（Tag 前缀 `module-v`）。

## [1.1.0] - 2026-12-18

### ✨ 新增功能
- **OkHttp 请求抓包模块**：在 `RealInterceptorChain.proceed()` Hook 中记录请求方法、URL、Host / Path、状态码、耗时、进程、请求头 / 请求体、响应头 / 响应体与网络异常；仅捕获文本类型内容，正文统一截断至 2 KB，保留最近 60 条，通过 Provider `put_capture` 写入本 APP 私有文件 `files/captures.jsonl`。
- **请求抓包界面 (`CaptureActivity`)**：列表按时间倒序展示方法徽标、域名、路径、状态码、耗时与进程；点击条目查看详情弹窗，每个区块可单独复制，并支持「复制 cURL」导出。
- **首页「请求抓包」卡片**：显示已捕获条数，提供「启用请求抓包」开关（`capture_requests_enabled`，默认开启）、「查看抓包记录」与「清空记录」入口。

### 💄 界面优化
- **首页排版整体重做**：统一为仓库内的「纯白 Gallery + 领克橙」视觉体系（`#F5F5F7` 背景、白色圆角卡片、`#E8521A` 强调色）；模块状态徽标、键值行、步骤编号与代码块层级清晰；主题 `AppTheme` 同步状态栏 / 导航栏配色，模块图标同步换为领克橙。
- **当前凭证改为单行预览 + 单字段复制**：超长 UAA / GRIC Token 单行折叠，每项右侧「复制」直接复制完整原值；底部固定操作栏保留「复制 JSON / 刷新数据」。
- **Kiwi 守卫操作区改版**：脚本编辑按钮通栏排列，恢复默认脚本改为次级文字操作，修复 360dp / 大字体下的换行问题。

### 🐛 问题修复
- 修复窄屏与大字体 (`font_scale=1.25`) 下按钮文字折行、字段标签被 JSON key 挤压换行的问题。

### 🔧 工程改进
- 新增 `.github/workflows/release-module-apk.yml` 自动构建与发布工作流，支持版本 Tag `module-v<versionName>`、APK 产物、SHA256SUMS 与中文 Release Notes 自动生成。
- 模块 `release` 构建支持仓库持久化签名 Secrets（`ANDROID_KEYSTORE_BASE64` 等），未配置时回退为 debug 签名。

## [1.0.0] - 2026-12-16

### 初始版本
- **凭证提取模块**：Hook OkHttp 请求 / 响应、`UserToken`、`SWUserSessionComponent`、`DeviceIdObserver`，提取 UAA / GRIC 登录凭证并合并写入 `lynkco_session.json`。
- **Kiwi 守卫 (`kiwi_guard.js` v2)**：通过 Frida Gadget 拦截 `UniverseSecNo2` 启动自杀检查（按返回地址 LR 限定 `exit` 拦截，覆盖主进程与 `:channel` 子进程）。
- **独立桌面界面「LynkCo凭证提取」**：模块状态、捕获开关、当前凭证、Kiwi 守卫配置与使用说明。
