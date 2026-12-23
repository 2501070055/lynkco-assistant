# 领克 App NPatch 重打包 + 凭证提取模块 说明文档

本文档说明如何用 NPatch 重新打包领克 App（`com.lynkco.customer` 4.3.3），解决 Kiwi VM 启动自杀问题，并通过内嵌模块抓取登录凭证。

---

## 1. 背景与问题

领克 App 4.3.3 使用 Kiwi VM 加固，直接 NPatch 重打包后会遇到两个问题：

1. **NPatch 360 误判（已修）**
   - NPatch v1.1.0 正式版（857）的 `SigBypass.is360ProtectedApk()` 使用裸 `name.contains("360")` 扫描 ZIP 条目名。
   - 领克 APK 里有 6 个哈希命名的 `assets/eyrie/cloudres/*360*.xml` / `assets/svg/horus_e360...svg` 被误命中，NPatch 误以为是 360 加固，降级为 `minimal_file_hook_mode`（只 hook `open/open64/__open_2/fopen`），Kiwi 反篡改读取到重打包后的 APK 后自杀。
   - 修复：使用 NPatch 上下游修复 commit（`efecf304`）之后的 dev CI 构建 `jar-v1.1.0-876-release.jar`（`out/npatch-build/`）。

2. **Kiwi VM `UniverseSecNo2` 启动自杀（已绕过）**
   - 启动约 6 秒打印 `E UniverseSecNo2: [hit] NoX`（X 视检查项为 1/12/7 等），随后进程被 `SIGKILL`/`SIGXCPU`。
   - 逆向后确认：检查代码位于 `libKwProtectSDK.so` 运行时解密出的匿名可执行区，通过内联 `svc #0` 直接发系统调用：
     - `kill(getpid(), 24)`（SIGXCPU）
     - `kill(getpid(), 9)`（SIGKILL）
     - 然后调用 `_exit(0)`
   - 这些 raw syscall 不经过 libc `kill`/`tgkill` 导出符号，普通 libc hook 拦不到。
   - kill 包装函数在 `libKwProtectSDK.so + 0x7301d0`，命中日志调用者 LR 在 `+0x732d08` / `+0x73d30c`。

---

## 2. 产物与环境

### 2.1 最终产物

| 文件 | 说明 |
| --- | --- |
| `lynkco-64-v4.3.3.apk` | 原版领克 App 4.3.3（`versionCode=403222140`） |
| `out/npatch-build/jar-v1.1.0-876-release.jar` | NPatch 876 版打包器 |
| `out/npatch-build/NPatch-v1.1.0-876-release.apk` | NPatch 876 版 Manager（可选） |
| `lynkco-npatch-module/lynkco-npatch-cred-v1.1.0.apk` | 凭证提取模块（独立安装包，可单独安装） |
| `out/npatch-build/patched-433x/lynkco-64-v4.3.3-876-npatched.apk` | 最终可安装包（内嵌模块 + Frida Gadget + Kiwi 守卫） |
| `out/npatch-build/lynkco-64-v4.3.3-876-npatched-kiwi-guard.apk` | 上述最终包的副本 |
| `out/npatch-build/extracted/origin.apk` | 4.3.1 原包备份（旧版，仅备用） |

### 2.2 源码

| 路径 | 说明 |
| --- | --- |
| `lynkco-npatch-module/` | NPatch/Xposed 旧版 API 模块工程（Gradle + Java） |
| `lynkco-npatch-module/app/src/main/assets/frida/libgadget.so` | Frida Gadget 17.9.1（android arm64） |
| `lynkco-npatch-module/app/src/main/assets/frida/kiwi_guard.js` | Kiwi UniverseSecNo2 自杀拦截脚本（v2） |
| `out/npatch-src/` | NPatch 源码参考（commit `624973e`，用于分析/验证 360 误判修复） |

### 2.3 测试环境

- 手机：Redmi 2602BRT18C（HyperOS OS4.0.5.0.XPLCNXM / Android 17 / arm64 / PAC 开启 / 未 root）
- ADB 序列：`JREABMZDOFG6UKDU`
- 安装限制：MIUI/HyperOS 对 Shell 安装可能提示 `INSTALL_FAILED_USER_RESTRICTED`，需在手机系统安装器里手动允许安装；已安装过相同签名的包后用 `adb install -r -d` 可覆盖。

---

## 3. 工作原理

### 3.1 最终 APK 的组成

```
原版 lynkco-64-v4.3.3.apk
  └─ NPatch 876 重打包（-l 3 --hidelibs，对 Kiwi 的签名/文件校验做重定向与隐藏）
      └─ 内嵌模块 lynkco-npatch-cred-v1.1.0.apk（-m）
          ├─ 旧版 Xposed API 模块 LynkcoCredModule（凭证 Hook + 状态上报）
          ├─ 独立界面 MainActivity（桌面「LynkCo凭证提取」）
          ├─ ContentProvider（content://com.lynkco.npatch.cred.creds）
          └─ Frida Gadget + kiwi_guard.js（启动最早阶段加载，绕过 Kiwi 自杀）
```

### 3.2 凭证提取模块 Hook 点

- `okhttp3.Request$Builder.build()`：解析 URL/Query/Header
  - UAA：`token`、`authorization` 头；`refreshToken`、`deviceId` query 参数
  - GRIC：`authorization`（JWT Access/Refresh）、`x-device-id`
- `okhttp3.internal.http.RealInterceptorChain.proceed(...)`：请求前 + 响应后解析
  - UAA 登录/刷新响应：`centerTokenDto`、`centerUserInfoDto`、`/auth/user/info`
  - GRIC 响应：`accessToken`、`refreshToken`、`accessExpiresTimestamp` + JWT payload
- `com.geely.lynkco.weex.core.uc.UserToken`：构造 / `setAccessToken` / `setRefreshToken`
- `com.geely.lynkco.weex.core.uc.SWUserSessionComponent`：`getTokenEntity` / `readToken` / `getToken` / `getUserInfo` / `login` / `refreshToken` / `saveToken` / `saveUserInfo`
- `com.geely.lynkco.weex.core.push.DeviceIdObserver`：`getDeviceId`

输出文件（与仓库根目录 `.lynkco_session.json` 字段一致）：

```text
/sdcard/Android/data/com.lynkco.customer/files/lynkco_session.json
```

字段：`uaa_token`、`uaa_refresh_token`、`uaa_expire_at`、`uaa_refresh_expire_at`、`uaa_device_id`、`account_id`、`gric_access_token`、`gric_refresh_token`、`gric_expire_at`、`gric_device_id`、`gric_user_id`、`extra`。

模块同时通过 `ContentProvider` 把状态/凭证同步给独立界面「LynkCo凭证提取」：

```bash
adb shell content call --uri content://com.lynkco.npatch.cred.creds --method get_state
adb shell cat /sdcard/Android/data/com.lynkco.customer/files/lynkco_session.json
```

### 3.3 Kiwi 自杀拦截（`kiwi_guard.js` v2）

Frida Gadget 以 `script` 交互模式在应用进程启动时自动执行 `kiwi_guard.js`，做三件事：

1. **Hook kill 包装函数入口** `libKwProtectSDK.so + 0x7301d0`
   - 进入时读取 `x0`（pid）和 `x1`（信号），把信号 24/9 改写为 0（`kill(pid, 0)` 无害）。
2. **库调用方限定的 exit 拦截**
   - 对 libc `exit/_exit/__exit/abort` 使用 `Interceptor.attach`（**不是**全局 `Interceptor.replace`），
     只当返回地址 LR 落在 `libKwProtectSDK.so` 地址范围内时，调用 `pthread_exit(0)` 结束触发检查的那个线程；
   - 其他库（尤其 Weex/JSC 的 `libweexjss.so`、`libjsc.so`）正常调用 exit/abort 完全不受影响。
   - ⚠️ 历史坑：早期版本用 `Interceptor.replace` 全局替换 libc exit/abort，导致 Weex JS 引擎初始化失败——
     表现就是「社区」页不加载、启动直接 SIGSEGV 或卡在 LYNK&CO 启动页。务必使用 v2 的 attach + LR 限定写法。
3. **libc kill/tgkill/syscall 兜底**
   - 拦截 9/24 信号的自杀调用（只限制 9/24，保留 RT 信号 33 等系统正常用途）；
   - Kiwi 模块内发出的 `syscall(93/94)` 也通过 `pthread_exit` 结束检查线程。

> 说明：Kiwi 检查仍会在 logcat 打印 `UniverseSecNo2 [hit] NoX`，但 kill/exit 都被拦下，App 正常进入
> `LynkCoTabMainActivity`，可正常浏览「探索/社区」等页面。

---

## 4. 构建步骤

### 4.1 构建模块 APK

```bash
cd lynkco-npatch-module
./gradlew assembleDebug    # 本地调试
./gradlew assembleRelease  # 发布构建（优先持久化签名，否则回退 debug 签名）
cp app/build/outputs/apk/release/app-release.apk lynkco-npatch-cred-v1.1.0.apk
```

- `app/libs/xposed-api-stub.jar` 仅编译期桩（`compileOnly`），不会打进 APK；运行时使用 NPatch/Vector 的 `de.robv.android.xposed.*`。
- 修改了 `kiwi_guard.js` 后务必重新构建并重新打包。
- 推送到 `main` 且模块版本变更时，`.github/workflows/release-module-apk.yml` 会自动构建并发布 `module-v<versionName>` GitHub Release（含 APK、`SHA256SUMS.txt` 与中文发布说明）。

### 4.2 用 NPatch 重打包并嵌入模块

```bash
java -Xmx4g -jar out/npatch-build/jar-v1.1.0-876-release.jar \
  -l 3 --hidelibs --outputLog true -f \
  -o out/npatch-build/patched-433x \
  lynkco-64-v4.3.3.apk \
  -m lynkco-npatch-module/lynkco-npatch-cred-v1.1.0.apk
```

注意：
- `-m` 是变长列表参数，**目标 APK 必须写在 `-m` 前面**，否则会把后续参数当模块列表。
- 本级去签必须 `-l 3`（Extreme）；`-l 4`（seccomp）会更快触发 `UniverseSecNo2 [hit] No13`，不要用。
- `--hidelibs` 用于隐藏 NPatch 库，规避 Kiwi 的 `dl_iterate_phdr` 检查。

产物：`out/npatch-build/patched-433x/lynkco-64-v4.3.3-876-npatched.apk`

### 4.3 官方本地模式（NPatch Manager 模式）

也可以用官方本地模式（`--manager`，不嵌入模块，由 NPatch Manager 动态下发模块）：

```bash
java -Xmx4g -jar out/npatch-build/jar-v1.1.0-876-release.jar \
  --manager -l 3 --hidelibs --outputLog true -f \
  -o out/npatch-build/patched-mgr \
  lynkco-64-v4.3.3.apk
```

要求与注意：
- `--manager` 不能与 `-m` 同时使用；必须**单独安装最新的模块 APK**（`lynkco-npatch-cred-v1.1.0.apk`）并在 NPatch Manager 中启用「LynkCo凭证提取」、作用域勾选 `com.lynkco.customer`。
- 仍要带 `-l 3 --hidelibs`（不要用默认 1/2 级去签）；之前本地模式闪退的原因之一是用了 2 级去签 + 旧版模块重型日志 Hook（ANR）+ `:channel` 未加载守卫，这些已修复。
- 模块必须是最新版（去掉重型日志 Hook、守卫覆盖所有子进程）。
- 产物：`out/npatch-build/patched-mgr/lynkco-64-v4.3.3-876-npatched.apk`（副本 `out/npatch-build/lynkco-64-v4.3.3-876-manager-mode.apk`）。
- 实测：`Use manager: true`、`Signature bypass level: 3`、`Loaded cached module com.lynkco.npatch.cred`，主进程和 `:channel` 均加载守卫并拦下 `UniverseSecNo2`，无 ANR。

---

## 5. 安装

```bash
# 如有旧进程先停掉
adb shell am force-stop com.lynkco.customer

# 覆盖安装（签名相同，可 -r -d）
adb install -r -d out/npatch-build/patched-433x/lynkco-64-v4.3.3-876-npatched.apk
```

如果 `adb install` 被 MIUI/HyperOS 拒绝（`INSTALL_FAILED_USER_RESTRICTED`），改用系统安装器：

```bash
adb push out/npatch-build/patched-433x/lynkco-64-v4.3.3-876-npatched.apk /sdcard/Download/lynkco-patched.apk
adb shell am start -a android.intent.action.VIEW -d file:///sdcard/Download/lynkco-patched.apk -t application/vnd.android.package-archive
```

在手机屏幕上允许「通过 USB 安装」、勾选「已了解此安装包未经安全检测」、继续安装并完成锁屏验证。

可选：单独安装模块 APK 以获得独立界面应用「LynkCo凭证提取」（桌面图标）：

```bash
adb install -r -d lynkco-npatch-module/lynkco-npatch-cred-v1.1.0.apk
```

> 最终 patched APK 已内嵌模块，无需在 NPatch Manager 里再手动启用；独立安装模块 APK 只是为了界面查看。

---

## 6. 使用与验证

1. 解锁手机，打开领克 App（如从桌面图标启动）。
2. 启动约 6 秒左右，Kiwi 检查会打印命中日志，但被守卫拦下；App 进入首页/主 Tab。
3. 首次进入可能弹「通知权限使用说明 / 允许领克发送通知」，点同意或拒绝均可。
4. 在 App 内完成登录（我的 → 登录，手机号 + 验证码）。
5. 查看凭证：
   - 桌面应用「LynkCo凭证提取」：可看模块状态、开关、当前凭证、复制 JSON、清空、刷新、打开 NPatch Manager。
   - 同界面的「请求抓包」卡片可开关 OkHttp 请求记录（默认开启，保留最近 60 条）；「查看抓包记录」展示方法 / URL / 状态码 / 耗时，点击条目可查看请求头、请求体、响应头、响应体与错误，支持单段复制和「复制 cURL」导出。
   - 同界面的「Kiwi 守卫 (kiwi_guard.js)」卡片可配置守卫：启用/停用开关、查看/编辑脚本（默认内置 `assets/frida/kiwi_guard.js`，可保存自定义内容）、恢复内置默认脚本。配置存于本 APP 的 SharedPreferences，模块启动时通过 Provider `get_config` 读取，**重启领克 App 后生效**。
   - 或直接命令：

```bash
adb shell cat /sdcard/Android/data/com.lynkco.customer/files/lynkco_session.json
adb pull /sdcard/Android/data/com.lynkco.customer/files/lynkco_session.json
```

6. 验证守卫是否生效：

```bash
adb shell cat /sdcard/Android/data/com.lynkco.customer/files/kiwi_guard.log
# 期望看到: hooked Kiwi kill wrapper / HITLOG UniverseSecNo2 / BLOCK kill via wrapper
#            BLOCK kiwi-caller libc _exit(0) lr=... -> pthread_exit
adb logcat -d | grep -E "UniverseSecNo2|exited due to signal"
```

7. 验证模块加载：

```bash
adb logcat -d | grep -E "LynkcoCred|NPatchLegacyBridge" | tail
adb shell content call --uri content://com.lynkco.npatch.cred.creds --method get_state
```

---

## 7. 常见问题排查

| 现象 | 原因与处理 |
| --- | --- |
| 启动约 6 秒闪退 / `UniverseSecNo2 [hit]` 后 `SIGKILL` | 守卫未加载或未生效：检查 `kiwi_guard.log` 是否有 `hooked Kiwi kill wrapper`；确认模块 APK 中 `assets/frida/kiwi_guard.js` 为最新 v2，且重新打包过 |
| 启动卡在 LYNK&CO 启动页、ANR | 旧版守卫全局替换 libc exit/abort 导致；用 v2 脚本重新构建打包 |
| 「探索/社区」空白、Weex 页不加载、SIGSEGV | 同上，旧版全局 exit 替换破坏 Weex/JSC；使用 v2（LR 限定）并清除旧日志重试 |
| `INSTALL_FAILED_USER_RESTRICTED` | 用系统安装器手动放行（见第 5 节） |
| `INSTALL_FAILED_VERSION_DOWNGRADE` | 目标包版本低于已安装版本：先 `adb uninstall com.lynkco.customer` 或使用同版本 4.3.3 打包 |
| `ClassNotFoundException: androidx.core.app.CoreComponentFactory` 等日志 | NPatch 加载期正常日志，不影响运行 |
| App 在后台被系统冻结/锁屏 | 解锁后重新切到 App 即可；守卫只在进程存活期间有效，系统重启 App 后 Gadget 会重新加载 |
| 模块没抓到 token | 确认已真正登录过（需要发一次登录/刷新请求）；查看 `lynkco_diag.log`、`get_state` 的 `session_json`；确认模块加载日志 `module loaded in com.lynkco.customer` |
| `adb shell content call` 参数需要带 extra | 该命令不支持复杂 extra；测试可直接看 `lynkco_session.json` 或模块 UI |

---

## 8. 回滚

- 回滚到未加守卫的旧 patched 包：
  `adb install -r -d out/npatch-build/patched-433u/lynkco-64-v4.3.3-876-npatched.apk`
  （或更早的 `patched-433t/` 等）
- 回滚到原版：先 `adb uninstall com.lynkco.customer`，再安装 `lynkco-64-v4.3.3.apk`。
- 原版备份另见 `out/npatch-build/extracted/origin.apk`（4.3.1）。
- 模块卸载：`adb uninstall com.lynkco.npatch.cred`。

---

## 9. 关键常量速查

| 项 | 值 |
| --- | --- |
| 目标包名 | `com.lynkco.customer` |
| 模块包名 | `com.lynkco.npatch.cred` |
| 模块 Provider | `content://com.lynkco.npatch.cred.creds` |
| 凭证输出 | `/sdcard/Android/data/com.lynkco.customer/files/lynkco_session.json` |
| 守卫日志 | `/sdcard/Android/data/com.lynkco.customer/files/kiwi_guard.log` |
| 守卫配置存储 | `lynkco_cred_store`：`kiwi_guard_enabled`（默认 true）、`kiwi_guard_script`（空=内置脚本） |
| 模块诊断日志 | `/sdcard/Android/data/com.lynkco.customer/files/lynkco_diag.log` |
| Kiwi kill 包装函数 | `libKwProtectSDK.so + 0x7301d0`（`mov x8,#0x81; svc #0`） |
| 命中日志 LR | `libKwProtectSDK.so + 0x732d08` / `+0x73d30c` |
| 模块开关 | `CredStore`（SharedPreferences `lynkco_cred_store`，`enabled`） |
