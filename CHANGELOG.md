# 更新日志 (Changelog)

本项目遵循语义化版本号；每次修改 `lynkco-app/app/build.gradle.kts` 中的 `versionName` 并推送至 `main` 时，GitHub Actions 会自动提取本文件中对应版本的详细中文说明并发布到 GitHub Releases。

## [1.3.10] - 2026-12-18

### ✨ 新增功能
- **登录页新增「导入 JSON」模式**：支持直接粘贴或通过文件选择器读取 App / Python 导出的 Session JSON（`.lynkco_session.json`、青龙账号 JSON 等），兼容 `snake_case` / `camelCase` 字段及 JSON 数组首项；导入后自动校验并刷新 UAA 会话、保存到本地 Keystore 加密存储并同步个人、签到与车况数据。
- **UAA 会话失效统一处理**：新增 `UaaSessionExpiredException`，对 HTTP 401 及 `user-login-invalid-expired`、`user-refresh-invalid-expired`、`user-login-invalid`、`user-crowded-out`、`user-not-login`、`invalid_token` 等业务码自动清除本地失效凭据并退回登录页；后台 `AutoSignWorker` 检测到失效同样清除凭据并发送通知，回到前台时自动同步登录状态。

### 🐛 问题修复
- **区分登录态失效与临时网络/业务异常**：`ensureValidUaaSession` 自动刷新失败后先判断是否为登录态失效，仅在确实失效时触发重新登录，其余校验失败保留原始错误信息，避免误清凭据。

---

## [1.3.9] - 2026-12-15

### 🐛 问题修复
- **修复「权益」页能量体数据与官方 App 不一致**：官方「能量体」与「成长值」共用 `all/count.growth` 字段，客户端此前误将 `/app/energy/myEnergy.incomePoint` 当作能量体展示（该接口实际返回 Co 积分累计获得值）。权益指标统一为官方口径：Co 积分、能量体、勋章、卡券；底部改为展示累计 Co 积分与最近过期 Co 积分，并修正「最近过期能量」文案错误。
- **同步修正 Python 脚本、GitHub Actions 云端脚本与采集 CSV**：`lynkco_ql.py` 与内置 `runner.py` 通知报告中的能量体改取 `growth`；`lynkco_collect.py` 将错误列名 `energy_income` 更正为 `point_income`（累计 Co 积分），旧 CSV 表头自动迁移；同步更新接口文档中的字段语义说明。

---

## [1.3.8] - 2026-12-15

### ✨ 品牌与界面更新
- **软件名称统一更新为「领克签到助手」**：同步更新 Android 桌面启动器名称（`strings.xml`）、登录页标题、主页默认名称、设置页「关于」卡片与关于子页标题、GitHub Releases 自动发布标题及项目文档（包名 `com.lynkco.assistant` 与签名保持不变，支持直接覆盖升级）。

---

## [1.3.7] - 2026-12-15

### ✨ 新增功能
- **自动化发布详细更新日志**：发布流水线支持优先提取 `CHANGELOG.md` 中对应版本的详细中文说明；若未手动编写条目，则自动汇总区间提交标题与提交正文、按功能/修复/优化分类，并生成变更模块与代码行数概览。
- **App 更新弹窗日志排版优化**：优化应用内更新弹窗（`AppUpdateSheet`）的更新日志阅读体验，自动去除冗余 Markdown 符号与底部校验代码块、扩大可滚动高度，清晰展示每条中文更新说明。

### 🔧 工程改进
- 新增可本地复用的发布说明生成脚本 `.github/scripts/generate_release_notes.py`，并与 `.github/workflows/release-apk.yml` 集成。
- 补全 `v1.3.1` 至 `v1.3.6` 历史 GitHub Releases 的详细中文更新说明。

---

## [1.3.6] - 2026-12-15

### ✨ 新增功能
- **自动发表评论全面可配置**：在「设置 → 定时策略」新增「自动发表评论」总开关（默认关闭，按需开启）与「自定义评论文案（多行随机抽取）」输入框；「设置 → 云端自动签到」顶部状态栏同步显示当前自动评论开关状态。
- **本机与云端联动**：开启后，本机后台定时任务与 GitHub Actions 云端主定时任务均会使用自定义文案池（或内置文案池）随机选文发表评论。

### 🐛 问题修复
- **修复首页「自动发表评论」发评后不显示「已完成」**：因领克官方任务表中的「评论加精」仅在被加精后才返回 `taskStatus=1`，客户端改为在发评成功后本地持久化记录当日日期，当天立即显示「已完成」，且未开启自动评论时不阻塞顶部「今日代办」待完成计数。
- **防止云端早晚重复刷评**：云端工作流新增 `# COMMENT_CONFIG_START ... # COMMENT_CONFIG_END` 动态渲染块与 `COMMENT_ONLY_PRIMARY` 保护，默认仅在主定时时段发表一次评论，补漏时段自动跳过；同时修复 `workflow_dispatch` 布尔开关取消勾选失效的问题。

---

## [1.3.5] - 2026-12-15

### ✨ 新增功能
- **随机文章自动发表评论（三端同步）**：Android 客户端、GitHub Actions 云端运行器（`runner.py`）与 Python CLI（`lynkco_collect.py`）统一升级为拉取 20 条探索列表、过滤非文章动态后随机选择一篇文章发表评论。
- **评论弹窗新增多条自然文案与「换一句」**：默认从内置车主文案池随机带入一条文案，支持一键「换一句」切换，发布结果清晰展示所选文章标题与 ID。

### 🐛 问题修复
- **过滤探索流无 `id` 社区动态**：实测 `/app/explore/home-page/v3/list` 混杂 `id: null`（`origin: 2`）的社区动态，三端统一剔除无效动态并支持第 1 页无有效文章时自动回退第 2 页，避免随机选中动态导致发评/分享失败。

---

## [1.3.4] - 2026-12-15

### ✨ 新增功能
- **应用内更新默认启用国内多节点加速**：内置实测可用的国内加速节点池（`edgeone.gh-proxy.org`、`cdn.gh-proxy.org`、`hk.gh-proxy.org`、`gh-proxy.com`、`ghfast.top`）并自动故障切换，所有节点不可用时自动回退 GitHub 直连。
- **命中节点透明展示**：检查更新结果提示实际命中的加速节点域名；「设置 → 关于」展示当前更新通道状态，仍保留可选自定义加速前缀配置。

### 🔒 安全与可靠性
- **防代理劫持三重校验**：检查更新强制校验返回合法 Release JSON（拦截异常节点返回 HTTP 200 HTML 页）；下载安装包实时校验非 `text/html`、ZIP/APK 魔数头（`PK\x03\x04`）与完整 SHA-256 哈希，任一校验不通过自动删除临时文件并切换下一节点。

---

## [1.3.3] - 2026-12-15

### ✨ 新增功能
- **设置页新增独立「关于」分区**：在设置首页直接展示应用品牌标识、应用名、当前版本号与 Build 号，并放置一键「检查更新 / 更新 vX.Y.Z」快捷按钮。
- **完善「关于」详情子页**：集中展示当前版本号、应用包名、开源仓库地址、上次检查时间、手动检查更新、一键下载安装、浏览器打开 Releases 与启动自动检查开关。

---

## [1.3.2] - 2026-12-15

### ✨ 新增功能
- **原生应用内自动更新**：新增 `AppUpdateClient`、`ApkInstaller` 与 `AppUpdateSheet`，支持启动每 6 小时静默检测 GitHub 最新正式 Release、流式进度条下载、取消下载与复用已校验缓存包。
- **SHA-256 完整性校验与无缝覆盖安装**：配置 `FileProvider` 与 `REQUEST_INSTALL_PACKAGES` 权限，下载完成后强制比对 Release 哈希，自动引导并承接「允许安装未知应用」权限（授权返回后自动继续拉起系统安装器）。

---

## [1.3.1] - 2026-12-15

### ✨ 优化与新增
- **云端默认定时错开高峰时段**：将默认 GitHub Actions 调度时间由 `08:15 / 20:15` 调整为 **`09:17`（UTC `01:17`）+ `21:23`（UTC `13:23`）**，避开 UTC `00:xx / 12:xx` 全球高峰及整 5 分钟拥堵刻度；App「定时策略」新增高峰时段实时提醒。
- **配置版本号变更自动打包发布流水线**：新增 `.github/workflows/release-apk.yml`，推送提升后的 `versionName` 至 `main` 后自动执行全部单测、使用仓库一致签名密钥编译 Release APK、生成 `SHA256SUMS.txt` 并创建 Tag 与 GitHub Release。

---

## [1.3.0] - 2026-12-15

### ✨ 首个公开开源版本
- **原生 Android 客户端 (`com.lynkco.assistant`)**：Jetpack Compose + Material 3 极简工业风界面，涵盖极验 v4 登录、每日原生安全签到（`KeyVault SIGN_IN` + `40002` 轮转重试）、月度补签日历、日常任务自动化、免费券一键拉取与 GRIC TSP v2.1 实时车况看板。
- **GitHub 云端无人值守自动签到模板**：支持手机端纯 JVM `crypto_box_seal` 加密同步 `LYNKCO_SESSION` 与 8 种推送渠道、自动续期回写 Secret 与失效 Issue 告警自愈。
- **Python 采集 CLI 与完整网关协议文档**：提供 `lynkco_collect.py` 等 4 个脚本及完整 `API_DOCUMENTATION.md`。
