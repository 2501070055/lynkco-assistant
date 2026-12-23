# 领克 APP 青龙面板 (QingLong) 部署与使用指南

> 对应脚本：[`lynkco_ql.py`](./lynkco_ql.py)（单文件、零强制外部依赖、多账号隔离、双层 Token 续期保活、原生对接青龙 `notify.py`）。

---

## 目录

- [1. 功能特性](#1-功能特性)
- [2. 环境要求](#2-环境要求)
- [3. 安装到青龙面板（两种方式）](#3-安装到青龙面板两种方式)
- [4. 获取账号凭据（4 种途径）](#4-获取账号凭据4-种途径)
- [5. 配置环境变量与多账号格式](#5-配置环境变量与多账号格式)
- [6. 全部环境变量速查表](#6-全部环境变量速查表)
- [7. 双层 Token 续期保活机制](#7-双层-token-续期保活机制)
- [8. 通知推送与静默策略](#8-通知推送与静默策略)
- [9. 可选：开启 GRIC 实时车况与低油量/低电瓶提醒](#9-可选开启-gric-实时车况与低油量低电瓶提醒)
- [10. 命令行调试与离线自检](#10-命令行调试与离线自检)
- [11. 常见问题与排错](#11-常见问题与排错)

---

## 1. 功能特性

[`lynkco_ql.py`](./lynkco_ql.py) 专为青龙面板（QingLong v2.10+ / v2.15+ / v2.17+）设计，单次运行即可自动完成以下流程：

1. **每日原生安全签到**：使用原生渠道签名（`X-Ca-Key=203760416`）+ KeyVault 动态场景签名（`SIGN_IN`），遇动态密钥轮转 `40002` 自动重试，失败自动回退旧版接口；今日已签自动幂等跳过。
2. **分享热爱任务闭环**：自动检测任务完成状态，未完成时从探索文章列表过滤无效动态并随机选文，依次完成 `getShareCode → reporting?type=99 → ShareCount → shareReporting`。
3. **随机文章自动评论（默认关闭，按需开启）**：支持自定义多行评论池（文本或 Base64），内置本地日期去重，确保早晚双定时**每天至多评论 1 次**。
4. **领地伙伴到店打卡**：自动检测活动与筛选今日可用门店；无头环境如遇极验风控（`need.validate.check`）自动温和跳过，不触发报错。
5. **领券中心免费优惠券一键拉取**：全分类扫描在架券，**强制拦截跳过 Co 积分兑换券**（`couponGetType == 2` 或 `integralNumber > 0`），自动温和跳过车型/等级门槛不符券。
6. **可选 GRIC 车况速览与告警**：自动换取 GRIC JWT，推送油量、续航、里程、12V 电瓶电压、未读告警数，并在油量或电瓶电压低于阈值时高亮告警。
7. **多账号独立隔离**：单账号 Token 过期或网络波动不影响其余账号继续执行。

---

## 2. 环境要求

- **Python 3.8+**（青龙官方 Docker 镜像均已自带）
- **零强制 pip 依赖**：脚本仅依赖 Python 标准库即可完整运行全部 UAA 与 GRIC 功能（内置标准库 `urllib` 与经向量校验的纯 Python `AES-128-CBC` 实现）。
- 若青龙容器内已安装 `requests` 或 `cryptography`，脚本会自动优先使用以获得更高性能，无需额外配置。

---

## 3. 安装到青龙面板（两种方式）

### 方式一：订阅管理一键拉库（推荐，自动更新）

1. 登录青龙面板 → 左侧菜单 **订阅管理** → 点击右上角 **创建订阅**。
2. 按以下参考填写：
   - **名称**：`领克APP自动任务`
   - **类型**：`公开仓库`
   - **链接**：`https://github.com/STlxx-lin/lynkco-assistant.git`（国内网络可在前面拼接镜像前缀，如 `https://gh-proxy.org/`）
   - **定时类型**：`crontab`
   - **定时规则**：`0 8 * * *`（每天拉取一次最新脚本）
   - **白名单**：`lynkco_ql\.py`（只拉取青龙脚本，不把 Android 源码加进任务列表）
   - **文件后缀**：`py`
3. 保存后点击 **运行**，青龙会自动识别脚本头部声明：
   - 任务名：`领克APP每日任务`
   - 默认定时：`17 9,21 * * *`（北京时间每天 `09:17` 主执行、`21:17` 幂等补漏，避开整点与整 5 分钟高峰）

### 方式二：单文件手动上传（最简单，免配置拉库）

1. 下载本仓库根目录的 [`lynkco_ql.py`](./lynkco_ql.py)。
2. 进入青龙面板 → **脚本管理** → 点击右上角 **+**（新建或上传文件），将 `lynkco_ql.py` 放到根目录（`/ql/data/scripts/lynkco_ql.py`）。
3. 进入 **定时任务** → **创建任务**：
   - **名称**：`领克APP每日任务`
   - **命令/脚本**：`task lynkco_ql.py`
   - **定时规则**：`17 9,21 * * *`

---

## 4. 获取账号凭据（4 种途径）

青龙脚本核心需要 **UAA `uaa_token`** 与 **`uaa_refresh_token`**（强烈建议同时提供 `uaa_refresh_token` 和 `uaa_device_id`，否则 30 分钟后短期 Token 过期无法自动续期）：

| 途径 | 操作步骤 | 推荐度 |
| --- | --- | :---: |
| **1. Android 客户端一键导出（最省事）** | 在手机安装本仓库的 `lynkco-app` 并用短信验证码登录 → 进入 **设置 → 导出与维护** → 点击 **复制标准 Session JSON**，直接粘贴到青龙环境变量 `LYNKCO_ACCOUNTS` | ⭐⭐⭐⭐⭐ |
| **2. Python 登录脚本导出** | 运行 `python lynkco_login.py --sms --mobile 138xxxx --code <验证码>` 完成登录，然后运行 `python lynkco_login.py --export-ql` 复制输出 | ⭐⭐⭐⭐ |
| **3. 无线 ADB 同步导出（已 Root 手机）** | 运行 `python lynkco_collect.py --adb-sync --adb-target 192.168.x.x:5555` 后运行 `python lynkco_collect.py --export-ql` | ⭐⭐⭐⭐ |
| **4. 抓包 HAR 文件提取** | 使用 mitmproxy/Charles 抓取领克 App 解密流量导出 `.har`，运行 `python har_extract.py capture.har --export-ql` 复制输出 | ⭐⭐⭐ |

> **注意**：请确保填入的是 **UAA 会话（形如 `bearerxxxxxxxx-...`）**，不要误填车机 GRIC 的 `eyJ...` JWT。若只填 `uaa_token` 不填 `uaa_refresh_token`，Token 将在约 30 分钟后过期；提供 `uaa_refresh_token` 后可连续自动续期约 30 天，且每次续期都会重置有效期。

---

## 5. 配置环境变量与多账号格式

进入青龙面板 → **环境变量** → **创建变量**，名称填写 **`LYNKCO_ACCOUNTS`**。

脚本支持以下**全部**格式，按习惯任选一种即可：

### 格式 A：青龙推荐 —— 同名多条变量（每条填一个账号）
直接在青龙新建多条名称均为 `LYNKCO_ACCOUNTS` 的环境变量（青龙运行时会自动用 `&` 拼接，脚本原生无损拆分）：
- 第 1 条值（直接粘贴 App 导出的 JSON）：
  ```json
  {"uaa_token":"bearer...","uaa_refresh_token":"bearer...","uaa_device_id":"32位hex","remark":"主号"}
  ```
- 第 2 条值（或紧凑 `#` 格式）：
  ```text
  bearer_token2#bearer_refresh2#32位deviceId#家里另一台车
  ```

### 格式 B：单条变量配置多个账号
支持 **JSON 数组**、**换行分隔**、**`&` 分隔** 或 **`@` 分隔**：
```text
bearer_token1#bearer_refresh1#dev_id_1#主号
bearer_token2#bearer_refresh2#dev_id_2#副号
```
或标准 JSON 数组：
```json
[
  {"uaa_token":"bearer1","uaa_refresh_token":"ref1","uaa_device_id":"dev1","remark":"主号"},
  {"uaa_token":"bearer2","uaa_refresh_token":"ref2","uaa_device_id":"dev2","remark":"副号"}
]
```

### 格式 C：键值对 / 极简格式
- 键值对：`token=bearer...;refresh=bearer...;deviceId=...;remark=主号`
- 仅单账号 JSON：也可直接使用变量名 `LYNKCO_SESSION`（与 GitHub Actions 模板 100% 互通）
- 仅单账号纯 Token：使用 `LYNKCO_TOKEN`（可选配 `LYNKCO_REFRESH_TOKEN`、`LYNKCO_DEVICE_ID`、`LYNKCO_REMARK`）

---

## 6. 全部环境变量速查表

### 6.1 账号与基础控制

| 变量名 | 默认值 | 说明 |
| --- | --- | --- |
| `LYNKCO_ACCOUNTS` | *(必需其一)* | 多账号配置（支持 JSON / `#` 紧凑串 / 键值对 / 纯 Token，支持青龙同名多条） |
| `LYNKCO_SESSION` | *(备选)* | 单/多账号 Session JSON（兼容 GitHub Actions `runner.py`） |
| `LYNKCO_TOKEN` | *(备选)* | 单账号 UAA Token（配合 `LYNKCO_REFRESH_TOKEN` / `LYNKCO_DEVICE_ID` / `LYNKCO_REMARK`） |
| `LYNKCO_MAX_JITTER` | `60` | 启动随机延迟上限（秒），防整点并发风控；设为 `0` 关闭 |
| `LYNKCO_SKIP_JITTER` | `false` | 设为 `true` 跳过启动随机延迟（调试时建议开启） |
| `LYNKCO_ACCOUNT_DELAY` | `5` | 多账号依次执行时的基准间隔（秒，实际随机 `1.0x~1.8x`） |
| `LYNKCO_DRY_RUN` | `false` | 设为 `true` 仅校验登录态和预览，不执行写操作 |
| `LYNKCO_DEBUG` | `false` | 设为 `true` 打印详细网关请求状态与业务码 |

### 6.2 任务开关与内容定制

| 变量名 | 默认值 | 说明 |
| --- | --- | --- |
| `LYNKCO_ENABLE_SIGN` | `true` | 是否执行每日原生安全签到 |
| `LYNKCO_ENABLE_SHARE` | `true` | 是否执行「分享热爱」任务闭环 |
| `LYNKCO_ENABLE_COMMENT` | `false` | 是否执行探索文章随机自动评论（默认关闭，需主动开启） |
| `LYNKCO_COMMENT_ONCE_DAILY` | `true` | 开启评论时，通过本地状态记录保证每日至多评论 1 次 |
| `LYNKCO_COMMENT_CONTENT` | *(内置车主文案池)* | 自定义评论文案池，支持**换行**或 **`\|\|`** 分隔多条随机抽取 |
| `LYNKCO_COMMENT_CONTENT_B64` | *(空)* | Base64 编码的多行评论文案（适合避免特殊字符转义） |
| `LYNKCO_COMMENT_TARGET_ID` | *(空=随机选文)* | 指定评论目标文章 ID，留空自动拉取探索文章列表随机选择 |
| `LYNKCO_ENABLE_PARTNER_CLOCKIN` | `true` | 是否执行领地伙伴到店打卡（遇极验风控自动温和跳过） |
| `LYNKCO_PARTNER_CONTENT` | `环境不错，领克车主到店打卡体验很好！` | 领地伙伴打卡评价文案 |
| `LYNKCO_PARTNER_ID` | *(空=自动筛选)* | 指定门店 `hbId`，留空自动遍历可用门店 |
| `LYNKCO_PARTNER_STAR` | `5` | 领地伙伴打卡星级评分（1~5 整数，映射为 20~100 分） |
| `LYNKCO_SHARE_CONTENT_ID` | *(空=自动选文)* | 指定「分享热爱」任务的分享文章 ID，留空自动从探索广场取最新文章 |
| `LYNKCO_ENABLE_COUPONS` | `true` | 是否扫描领券中心并自动领取全部免费优惠券（永久跳过 Co 积分券，领取后核对券数量是否真正增加） |

### 6.3 可选：GRIC 实时车况监控

| 变量名 | 默认值 | 说明 |
| --- | --- | --- |
| `LYNKCO_ENABLE_VEHICLE` | `false` | 设为 `true` 在每日报告中附加绑定车辆油量/续航/里程/电瓶/未读告警 |
| `LYNKCO_LOW_FUEL_ALERT` | `15` | 低油量提醒阈值（%），低于或等于该值时触发高亮提醒 |
| `LYNKCO_LOW_BATTERY_ALERT` | `11.8` | 12V 蓄电池低电压提醒阈值（V），低于或等于该值时触发高亮提醒 |

### 6.4 会话持久化与青龙 OpenAPI 回写

| 变量名 | 默认值 | 说明 |
| --- | --- | --- |
| `LYNKCO_STATE_FILE` | `脚本目录/.lynkco_ql_state.json` | 本地持久化状态文件路径（默认自动开启，免配置保活） |
| `QL_CLIENT_ID` | *(可选)* | 青龙 OpenAPI 应用 Client ID（配置后自动回写刷新后的青龙环境变量） |
| `QL_CLIENT_SECRET` | *(可选)* | 青龙 OpenAPI 应用 Client Secret |
| `QL_URL` | `http://127.0.0.1:5700` | 青龙面板内网 API 地址 |
| `QL_ENV_NAME` | *(自动匹配来源变量名)* | 指定 OpenAPI 回写的目标环境变量名 |

### 6.5 通知推送控制

| 变量名 | 默认值 | 说明 |
| --- | --- | --- |
| `LYNKCO_QL_NOTIFY` | `true` | 是否自动调用青龙全局 `notify.py` 推送通知 |
| `QL_NOTIFY_PATH` | *(自动探测)* | 手动指定 `notify.py` 绝对路径（默认自动搜索脚本目录及 `/ql/data/scripts/notify.py`） |
| `LYNKCO_NOTIFY_MODE` | `always` | 通知时机：`always`（每次推送）/ `on_change`（仅新完成任务、领券、告警或报错时推送）/ `on_error`（仅失败或登录失效推送）/ `never`（静默） |
| `PUSHPLUS_TOKEN` / `SERVERCHAN_SENDKEY` / `WECOM_WEBHOOK` / `FEISHU_WEBHOOK` / `DINGTALK_WEBHOOK` / `BARK_URL` / `TG_BOT_TOKEN`+`TG_CHAT_ID` / `NTFY_URL`+`NTFY_TOKEN` | *(均可选)* | 与 GitHub Actions 完全一致的 8 渠道直推，填哪个自动启用哪个 |

---

## 7. 双层 Token 续期保活机制

领克 UAA `uaa_token` 有效期约 30 分钟，`uaa_refresh_token` 有效期约 30 天且刷新时会发生轮转。`lynkco_ql.py` 提供两层保活机制：

1. **第一层：本地持久化状态文件（默认零配置生效）**
   - 每次运行后，若 Token 发生刷新，脚本会将其原子写入 `.lynkco_ql_state.json`（权限 `0600`），同时记录原始环境变量的 SHA-256 指纹。
   - **下次运行时**：
     - 如果你**没有改过**青龙面板里的环境变量，脚本会自动加载状态文件里最新轮转的 Token 与 RefreshToken，实现无缝长期保活；
     - 如果你**手动更新了**青龙面板里的环境变量（例如重新登录后替换了旧 Token），脚本检测到指纹变化，会立刻丢弃旧缓存并启用你的新凭据！
2. **第二层：青龙 OpenAPI 自动回写环境变量（可选增强）**
   - 如果希望青龙面板 UI 的「环境变量」页面也实时同步最新 Token：
     1. 打开青龙面板 → **系统设置 → 应用设置 → 创建应用**。
     2. 权限只需勾选 **`环境变量`**（`envs`）。
     3. 在青龙 **环境变量** 中新增 `QL_CLIENT_ID` 和 `QL_CLIENT_SECRET` 填入刚刚创建的密钥即可。

---

## 8. 通知推送与静默策略

- **开箱即用**：如果你已经在青龙面板的 **配置文件 (`config.sh`)** 中配好了推送（如企业微信、Server酱、PushPlus、Telegram、Bark、钉钉、飞书等），`lynkco_ql.py` 会自动加载青龙全局 `notify.py` 并直接推送，**无需重复配置**。
- **减少晚间补漏打扰**：如果设置了早晚双定时（`17 9,21 * * *`），建议在青龙环境变量中添加：
  ```text
  LYNKCO_NOTIFY_MODE=on_change
  ```
  这样上午 `09:17` 完成签到/分享/领券后会推送完整报告；晚上 `21:17` 若全部任务均为「已跳过」且无告警，则自动静默不发推送，只有补漏成功、新领到优惠券、低油量/低电瓶或登录失效时才通知你！

---

## 9. 可选：开启 GRIC 实时车况与低油量/低电瓶提醒

只需添加环境变量：
```text
LYNKCO_ENABLE_VEHICLE=true
```
脚本将自动利用 UAA OAuth2 `accessCode` 换取 GRIC JWT 并加密 VIN 查询绑定车辆最新车况，在报告中展示类似内容：
```text
🚗 领克03(浙A***45): 油量 42% | 续航 310km | 里程 18420km | 电瓶 12.6V | 未读告警 0
```
当油量 `<= 15%`（可通过 `LYNKCO_LOW_FUEL_ALERT` 调整）或 12V 电瓶电压 `<= 11.8V`（可通过 `LYNKCO_LOW_BATTERY_ALERT` 调整）时，报告会自动追加 `🚨 提醒` 并在 `on_change` 模式下强制推送。

---

## 10. 命令行调试与离线自检

在青龙容器终端（`docker exec -it qinglong bash`）或本地电脑均可执行：

```bash
# 1. 离线自检（不发网络请求，验证全部加密/签名/解析/状态保活逻辑）
python3 lynkco_ql.py --selftest

# 2. 跳过延迟并以演习模式验证账号是否有效（不产生写操作）
python3 lynkco_ql.py --no-jitter --dry-run --debug

# 3. 只读查询：今日签到/连签/任务状态 + 权益（能量体/Co 积分/券数量/我的能量），不执行写操作
python3 lynkco_ql.py --no-jitter --query

# 4. 使用本地 .lynkco_session.json 测试运行一次
python3 lynkco_ql.py --accounts-file .lynkco_session.json --no-jitter
```

退出码约定：
- `0`：全部账号执行成功（含幂等跳过与风控温和跳过）
- `1`：存在任务硬失败或未配置账号
- `2`：至少一个账号登录态彻底失效（无法通过 `refreshToken` 续期），需重新登录更新环境变量

---

## 11. 常见问题与排错

| 现象 | 原因 | 解决方法 |
| --- | --- | --- |
| 提示 `UAA 登录态已失效且续期失败`（退出码 `2`） | 同账号在官方领克 App 或其他端重新登录顶掉了旧会话，或超过 30 天未刷新 | 用 `lynkco-app` 或 `lynkco_login.py` 重新登录并更新青龙 `LYNKCO_ACCOUNTS`（脚本检测到变量变更会自动覆盖旧状态缓存） |
| 领地伙伴打卡显示 `⚠️ 触发极验风控 (need.validate.check)` | 领克风控对该次打卡要求极验滑块二次校验 | 无头服务器无法人工滑块，脚本已温和跳过不影响其他任务；可在手机端 `lynkco-app` 点一次打卡完成极验，或设 `LYNKCO_ENABLE_PARTNER_CLOCKIN=false` |
| 免费优惠券提示 `跳过条件不符 X 张、积分券 Y 张` | 部分活动券限特定车型/等级，且脚本强制拦截一切 Co 积分兑换券 | 属于正常安全护栏行为，确保绝不会误扣 Co 积分 |
| 晚间定时没收到通知 | 设置了 `LYNKCO_NOTIFY_MODE=on_change` 且晚间所有任务均为幂等跳过 | 预期行为；如需每次都收到请改为 `LYNKCO_NOTIFY_MODE=always` |
| 日志显示 `未找到 notify.py` | 脚本位于子目录且青龙 `notify.py` 路径非默认 | 设置环境变量 `QL_NOTIFY_PATH=/ql/data/scripts/notify.py`，或直接配置 8 渠道推送变量 |
| 两个账号填在同一个变量里被拆坏了 | JSON 中误用了非法引号或未闭合花括号 | 推荐在青龙新建**多条同名** `LYNKCO_ACCOUNTS` 变量，每条填一个账号最稳妥 |
