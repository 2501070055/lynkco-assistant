# 领克 App NPatch 凭证提取模块

NPatch / LSPosed 旧版 Xposed API 模块，作用域 `com.lynkco.customer`，用于提取领克 App 的登录凭据并合并写入 `lynkco_session.json`。

> 完整重打包、安装、使用与排障说明见仓库根目录 [`NPATCH_GUIDE.md`](../NPATCH_GUIDE.md)。

## 输出文件

优先写入 App 外部文件目录：

```
/sdcard/Android/data/com.lynkco.customer/files/lynkco_session.json
```

同时尝试写入（若系统权限允许）：

```
/sdcard/Download/lynkco_session.json
```

字段结构与仓库根目录 `.lynkco_session.json` 一致：

```json
{
  "uaa_token": "bearer...",
  "uaa_refresh_token": "bearer...",
  "uaa_expire_at": 0,
  "uaa_refresh_expire_at": 0,
  "uaa_device_id": "32位十六进制",
  "account_id": "6356...",
  "gric_access_token": "eyJ...",
  "gric_refresh_token": "eyJ...",
  "gric_expire_at": 1797827094000,
  "gric_device_id": "uuid",
  "gric_user_id": "22994207",
  "extra": {}
}
```

拉取命令：

```bash
adb pull /sdcard/Android/data/com.lynkco.customer/files/lynkco_session.json
```

## Hook 点

- `okhttp3.Request$Builder.build()`：解析请求 URL / Query / 请求头
  - UAA：`token`、`authorization` 头；`refreshToken`、`deviceId` query 参数
  - GRIC：`authorization`（JWT Access / Refresh）、`x-device-id`
- `okhttp3.internal.http.RealInterceptorChain.proceed(...)`：请求前 + 响应后解析
  - UAA 登录/刷新响应：`centerTokenDto`、`centerUserInfoDto`、`/auth/user/info`
  - GRIC 响应：`accessToken`、`refreshToken`、`accessExpiresTimestamp` + JWT payload
- `com.geely.lynkco.weex.core.uc.UserToken`：构造 / `setAccessToken` / `setRefreshToken`
- `com.geely.lynkco.weex.core.uc.SWUserSessionComponent`：`getTokenEntity` / `readToken` / `getToken` / `getUserInfo` / `login` / `refreshToken` / `saveToken` / `saveUserInfo`
- `com.geely.lynkco.weex.core.push.DeviceIdObserver`：`getDeviceId`

## 构建

```bash
cd lynkco-npatch-module
./gradlew assembleDebug    # 本地调试
./gradlew assembleRelease  # 发布构建（优先使用持久化签名，否则回退 debug 签名）
```

产物：`app/build/outputs/apk/debug/app-debug.apk` / `app/build/outputs/apk/release/app-release.apk`（复制为 `lynkco-npatch-cred-v1.1.0.apk`）。

`app/libs/xposed-api-stub.jar` 只是编译期桩（compileOnly），不会打进 APK；运行时使用 NPatch/Vector 提供的 `de.robv.android.xposed.*` 实现。

## 自动构建与发布

`.github/workflows/release-module-apk.yml`（GitHub Actions）在以下场景自动运行：

- 推送到 `main` 且改动涉及 `lynkco-npatch-module/**` 或该工作流 / 发布说明脚本：自动构建 Release APK 并上传 Actions 产物（`lynkco-npatch-cred-module-v<version>-run<N>`）；
- 修改 `lynkco-npatch-module/app/build.gradle.kts` 中的 `versionName` 并推送：自动创建 `module-v<versionName>` Tag 与 GitHub Release，发布 `lynkco-npatch-cred-v<versionName>.apk`、`SHA256SUMS.txt`，并由 `.github/scripts/generate_module_release_notes.py` 从 `lynkco-npatch-module/CHANGELOG.md` 生成中文发布说明；
- 手动 `workflow_dispatch`：可勾选 `force_release` 强制重新构建并覆盖已有 Tag / Release。

签名优先使用与主 APP 共用的仓库 Secrets（`ANDROID_KEYSTORE_BASE64` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD`）；未配置时回退为临时 debug 签名（仅供测试，跨版本无法覆盖安装）。

## 使用

安装 `lynkco-npatch-cred-v1.1.0.apk` 后桌面会出现独立应用「LynkCo凭证提取」，打开后包含：

- 模块状态卡片（是否已在目标进程加载、进程 / 最近心跳 / Hook、最近写入）
- 捕获开关（可随时启用/停用，模块 2 秒内生效）
- 当前凭证（UAA / GRIC token、设备号、账号、过期时间，按字段分行单行预览，每项右侧「复制」可单独复制完整值）
- 底部固定操作栏：复制 JSON、刷新数据；卡片下方另有清空、打开 NPatch 管理器
- 请求抓包卡片（见下，查看抓包记录 / 清空记录）
- Kiwi 守卫配置卡片（见下）
- 使用说明（含写入位置与 adb 日志命令）

模块通过自己的 `ContentProvider`（`content://com.lynkco.npatch.cred.creds`）把状态和凭证同步到软件界面，同时仍会写入上面的 `lynkco_session.json` 文件。

界面里的「Kiwi 守卫 (kiwi_guard.js)」卡片可以直接配置守卫：

- **启用 Kiwi 守卫** 开关：关闭后目标进程不再加载 Frida Gadget 守卫（重启领克 App 生效）。
- **查看 / 编辑守卫脚本**：弹出编辑器，默认载入内置 `assets/frida/kiwi_guard.js`，可改成自定义脚本并保存。
- **恢复内置默认脚本**：清除自定义脚本，回到 APK 内置版本。
- 开关与自定义脚本存在共享偏好 `lynkco_cred_store`（`kiwi_guard_enabled` / `kiwi_guard_script`），
  模块在目标进程启动时通过 Provider 的 `get_config` 读取；若自定义脚本非空则写入目标
  `code_cache/kiwi_guard.js`，否则使用内置资源。改动需重启领克 App 生效。

### 请求抓包

模块在目标进程的 OkHttp 链路上记录每一笔请求 / 响应，通过 Provider 的 `put_capture` 追加写入本 APP 私有文件 `files/captures.jsonl`（每行一条 JSON，最新在前展示）：

- **记录内容**：方法、URL、Host / Path、状态码、耗时、进程；请求头 / 请求体（文本类型、≤ 8 KB 且非 one-shot）；响应头 / 响应体（JSON / XML / 文本等，读取 8 KB 预览）；网络异常。
- **截断与上限**：正文最多保存 2 KB、请求头最多 1500 字符；保留最近 60 条，文件超过 512 KB 时自动压缩到最近 60 条。
- **开关**：首页「请求抓包」卡片中的「启用请求抓包」（`capture_requests_enabled`，默认开启），模块每 2 秒通过 Provider `get_config` 同步。
- **查看**：首页「查看抓包记录」进入列表页，点击条目查看 URL、请求头、请求体、响应头、响应体与错误；每个区块可单独复制，详情页支持「复制 cURL」。
- **范围**：只抓 OkHttp 流量；WebView / WebSocket / `text/event-stream` / 二进制响应正文不记录。

步骤：

1. 安装 `lynkco-npatch-cred-v1.1.0.apk`。
2. 在 NPatch Manager 中启用模块「LynkCo凭证提取」，作用域勾选领克 App（`com.lynkco.customer`）。
3. 打开领克 App，触发登录或任意需要登录的页面后，回到「LynkCo凭证提取」界面点刷新查看，或读取上面的 JSON 文件。
   - 若已登录，模块会在 App 读取持久化 token（`UserToken` / `SWUserSessionComponent`）或发出任意带 `token` / `authorization` 请求时自动捕获。

也可在重新打包时直接把模块嵌入目标 APK：

```bash
java -jar jar-v1.1.0-876-release.jar --embed -l 3 --hidelibs \
  -m lynkco-npatch-cred-v1.1.0.apk -o out extracted/origin.apk
```

## Kiwi UniverseSecNo2 启动自杀拦截处理

原始问题：NPatch 重打包后，App 启动约 6 秒即打印 `UniverseSecNo2: [hit] NoX` 并被 `SIGKILL`。

排查结论（对 4.3.3 / libKwProtectSDK.so 运行期解密内存分析）：

- 该检查运行在 `libKwProtectSDK.so` 运行时解密出的匿名可执行区（模块内偏移 `base + 0x7301d0`），
  通过内联 `svc #0` 调用 `kill(getpid(), 24)`（SIGXCPU）、`kill(getpid(), 9)`（SIGKILL），
  随后调用 `_exit(0)`，全程不经过 libc 的 `kill`/`tgkill` 导出符号。
- 从日志返回地址可定位：`LR = libKwProtectSDK.so+0x73d30c` / `+0x732d08` 均落在同一个解密代码区。

处理方式（模块 `assets/frida/kiwi_guard.js`，由 Frida Gadget 在 Application 启动前加载）：

1. Hook `libKwProtectSDK.so + 0x7301d0`（kill 包装函数入口），把信号参数 `x1` 从 9/24 改写为 0
   （`kill(pid, 0)` 为空操作）。
2. 对 libc `exit/_exit/__exit/abort` 用 `Interceptor.attach`（不是全局 replace），只在调用方
   `LR` 落在 `libKwProtectSDK.so` 地址范围内时才调用 `pthread_exit` 结束该检查线程；
   其他库（Weex/JSC 等）正常调用 exit/abort 不受影响。
   注意：之前版本用 `Interceptor.replace` 全局替换 libc exit/abort，导致 Weex JS 引擎
   (`libweexjss.so`/`libjsc.so`) 初始化异常，表现为「社区」页不加载甚至启动 SIGSEGV。
3. 同时拦截 libc `kill/tgkill/syscall` 的自杀信号（9/24），保留 RT 信号 33 等系统正常用途。

效果：`UniverseSecNo2` 各检查（No1/No12/No7）仍会打印，但 `kill` 与 `_exit` 都被拦下，
App 可正常进入 `LynkCoTabMainActivity` 主界面并持续存活；`kiwi_guard.log` 可见 `BLOCK kill via wrapper`。

注意：设备解锁后可正常操作登录；如遇系统重启等导致 Frida Gadget 未加载，需要重新启动一次 App。

### 已知坑（闪退/ANR 排查）

1. **必须用正确重打包参数**：`-l 3 --hidelibs`，并把模块 `-m` 嵌入目标 APK（或直接使用 `patched-433x`）。
   不要用 NPatch Manager 本地模式 + 默认 2 级去签，日志里会显示 `Use manager: true` / `Signature bypass level: 2`。
2. **不要在守卫脚本里 hook liblog**（`__android_log_print` 等），也不要用 Xposed 全局 hook `android.util.Log`：
   应用日志量巨大，每次日志调用都进一次 Frida JS / Xposed 会造成主线程卡顿（`Choreographer: Skipped xxx frames`），
   用户一操作就报 `Input dispatching timed out` → ANR → 看起来像闪退。已移除这两处 hook，并默认关闭启动期 dump。
3. **`:channel` 等子进程也要加载守卫**：Kiwi 的 `UniverseSecNo2` 在 `com.lynkco.customer:channel` 也会触发（如 `[hit] No5 TO`）并杀进程；
   现 `startFridaGadget` 会对目标包所有进程各加载一套 Gadget（每进程独立文件名），主进程与 `:channel` 都被保护。
