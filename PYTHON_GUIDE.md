# 领克签到助手 Python 脚本套件完整使用说明

> 本文档面向本地电脑、NAS、服务器及青龙面板用户，系统介绍本仓库根目录全部 **5 个 Python 脚本** 的定位、安装方式、标准会话互通规范、完整命令行参数、数据输出格式与离线自检方法。
>
> - 如需**青龙面板专项保姆级部署教程**，请直接阅读 👉 **[QINGLONG_GUIDE.md](./QINGLONG_GUIDE.md)**
> - 如需**底层双网关签名算法与全量接口协议规范**，请查阅 👉 **[API_DOCUMENTATION.md](./API_DOCUMENTATION.md)**

---

## 目录

- [1. 5 个脚本定位与能力对比](#1-5-个脚本定位与能力对比)
- [2. 环境准备与零依赖架构](#2-环境准备与零依赖架构)
- [3. 标准会话文件规范与三端互通](#3-标准会话文件规范与三端互通)
- [4. 各脚本详细使用指南](#4-各脚本详细使用指南)
  - [4.1 青龙面板多账号无人值守：`lynkco_ql.py`](#41-青龙面板多账号无人值守lynkco_qlpy)
  - [4.2 全功能采集与自动化主 CLI：`lynkco_collect.py`](#42-全功能采集与自动化主-clilynkco_collectpy)
  - [4.3 独立登录、刷新与会话导出：`lynkco_login.py`](#43-独立登录刷新与会话导出lynkco_loginpy)
  - [4.4 轻量级社区签到与补签：`lynkco_sign.py`](#44-轻量级社区签到与补签lynkco_signpy)
  - [4.5 抓包 HAR 凭据提取：`har_extract.py`](#45-抓包-har-凭据提取har_extractpy)
- [5. 采集数据输出文件与 CSV 字段说明](#5-采集数据输出文件与-csv-字段说明)
- [6. 一键离线自检（全部 5 个脚本）](#6-一键离线自检全部-5-个脚本)
- [7. 安全与隐私最佳实践](#7-安全与隐私最佳实践)

---

## 1. 5 个脚本定位与能力对比

| 脚本 | 推荐场景 | UAA 原生安全签到 | 日常任务 & 免费领券 | GRIC 车况采集 | 多账号 + 通知 | 外部依赖 |
| --- | --- | :---: | :---: | :---: | :---: | :---: |
| [`lynkco_ql.py`](./lynkco_ql.py) | **青龙面板 / Docker 定时无人值守** | ✅ | ✅（含每日评论去重） | ✅（可选车况摘要+告警） | ✅（`notify.py` + 8 渠道） | **零强制依赖** |
| [`lynkco_collect.py`](./lynkco_collect.py) | **全量数据采集、历史 CSV 记录、ADB 同步与一键每日任务** | ✅（含补签） | ✅（含 `--daily` 一键跑） | ✅（含能力集 + CSV/JSON） | 单会话文件 / 环境变量 | 可选（内置兜底） |
| [`lynkco_login.py`](./lynkco_login.py) | **独立登录、极验核验、Token 刷新与导出青龙变量** | — | — | — | 单会话 | 可选（内置兜底） |
| [`lynkco_sign.py`](./lynkco_sign.py) | **轻量级命令行查状态、原生安全签到、月历与补签** | ✅（含日历与补签） | 里程碑任务查看 | — | 单会话 | 可选（内置兜底） |
| [`har_extract.py`](./har_extract.py) | **从 mitmproxy / Charles HAR 提取 UAA + GRIC 会话** | — | — | 提取 GRIC JWT | 单次提取 | 仅标准库 |

---

## 2. 环境准备与零依赖架构

- **Python 版本**：推荐 **Python 3.10+**（`lynkco_ql.py` 等核心逻辑同时向下兼容 **Python 3.8+**）。
- **推荐安装（可选加速）**：
  ```bash
  pip install -r requirements.txt
  ```
  `requirements.txt` 包含 `requests>=2.31.0`（HTTP 连接池复用）与 `cryptography>=41.0.0`（OpenSSL 原生 C 加速 AES-128-CBC）。
- **零依赖兜底机制**：所有脚本均内置了标准库 `urllib.request` 与纯 Python `AES-128-CBC` 兜底实现（均在 `--selftest` 中与 `cryptography` 逐字节校验一致）。在无法安装编译依赖的容器、NAS 或青龙面板中可直接运行。

---

## 3. 标准会话文件规范与三端互通

本仓库的 **Android 客户端 (`lynkco-app`)**、**GitHub Actions 模板 (`runner.py`)**、**青龙脚本 (`lynkco_ql.py`)** 与 **本地 Python CLI** 共用同一份标准 JSON 结构（默认文件名为 `.lynkco_session.json`）：

```json
{
  "uaa_token": "bearerxxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx",
  "uaa_refresh_token": "bearerxxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx",
  "uaa_expire_at": 1797224000000,
  "uaa_refresh_expire_at": 1799816000000,
  "uaa_device_id": "32位十六进制设备ID",
  "account_id": "领克账号ID",
  "gric_access_token": "eyJ...",
  "gric_refresh_token": "eyJ...",
  "gric_expire_at": 0,
  "gric_device_id": "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx",
  "gric_user_id": ""
}
```

### 跨端无缝流转方式
- **Android App → Python CLI**：在手机 `lynkco-app`「设置 → 导出与维护」复制标准 Session JSON，保存为根目录 `.lynkco_session.json` 即可直接运行 `lynkco_collect.py` / `lynkco_sign.py`。
- **Android App → 青龙面板**：直接将复制的 Session JSON 粘贴到青龙环境变量 `LYNKCO_ACCOUNTS`。
- **Python CLI → 青龙面板**：运行 `python lynkco_collect.py --export-ql` 或 `python lynkco_login.py --export-ql`（可附加 `--ql-format hash --remark 主号`），复制输出粘贴到青龙环境变量。
- **抓包 HAR → 会话 / 青龙**：运行 `python har_extract.py capture.har --save-session` 或 `--export-ql`。

---

## 4. 各脚本详细使用指南

### 4.1 青龙面板多账号无人值守：`lynkco_ql.py`

支持青龙面板订阅拉库与独立本地测试，完整环境变量见 [QINGLONG_GUIDE.md](./QINGLONG_GUIDE.md)：

```bash
# 离线自检
python lynkco_ql.py --selftest

# 使用本地 .lynkco_session.json 跳过延迟演习一次（不写操作）
python lynkco_ql.py --accounts-file .lynkco_session.json --no-jitter --dry-run --debug

# 通过环境变量执行多账号任务
LYNKCO_ACCOUNTS="bearer1#ref1#dev1#主号&bearer2#ref2#dev2#副号" python lynkco_ql.py --no-jitter
```

---

### 4.2 全功能采集与自动化主 CLI：`lynkco_collect.py`

覆盖 UAA 账号资产、原生安全签到、补签、日常任务自动化、领券中心免费券拉取、GRIC 实时车况采集、无线 ADB 同步及 JSON/CSV 持久化。

#### 常用实战命令

```bash
# 1. 从已 Root 的无线 ADB 设备同步在线会话并采集（含车辆完整能力集）
python lynkco_collect.py --adb-sync --adb-target 192.168.1.100:5555 --include-capabilities

# 2. 手动导入 Token 并保存会话
python lynkco_collect.py --token "bearer..." --refresh-token "bearer..."

# 3. 采集一次个人资产、签到状态与实时车况（输出 collected_data/ 下 JSON + CSV）
python lynkco_collect.py

# 4. 仅采集 UAA 账号/积分/签到（跳过 GRIC 车况接口）
python lynkco_collect.py --no-gric

# 5. 一键幂等执行全套每日任务（安全签到 + 分享热爱 + 领地伙伴打卡 + 免费领券）
python lynkco_collect.py --daily
# 附带随机文章自动评论（可选 --comment-file 指定多行文案池）
python lynkco_collect.py --daily --with-comment --comment-file comments.txt
# 仅演习预览不提交写操作
python lynkco_collect.py --daily --dry-run

# 6. 单项任务与组合执行（--do-sign 现已支持与其它任务参数自由组合）
python lynkco_collect.py --do-sign --do-share --pull-coupons
python lynkco_collect.py --supplement 2026-12-10
python lynkco_collect.py --do-comment auto
python lynkco_collect.py --do-partner-clockin
python lynkco_collect.py --list-tasks
python lynkco_collect.py --list-coupons

# 7. 定时循环采集车况（每 5 分钟写入历史快照并追加 CSV 指标行）
python lynkco_collect.py --loop --interval 300

# 8. 导出当前会话为青龙面板环境变量格式
python lynkco_collect.py --export-ql --remark 主号
python lynkco_collect.py --export-ql --ql-format hash --remark 主号
```

#### 全部命令行参数表

| 参数 | 说明 |
| --- | --- |
| `--session <path>` | 会话持久化文件路径（默认 `.lynkco_session.json`） |
| `--out-dir <dir>` | 采集结果输出目录（默认 `collected_data/`） |
| `--adb-sync` | 从已 root 且登录领克 App 的 ADB 设备同步 UAA / GRIC 在线凭据 |
| `--adb-target <addr>` | ADB 设备序列号或无线调试地址（如 `192.168.1.100:5555`） |
| `--token <bearer...>` | 手动导入 UAA `uaa_token`（也支持环境变量 `LYNKCO_SESSION` / `LYNKCO_TOKEN`） |
| `--refresh-token <bearer...>` | 手动导入 UAA `uaa_refresh_token` |
| `--login <mobile>` | 交互式手机号 + Geetest v4 短信登录（自动绑定设备） |
| `--daily` | **一键幂等执行全套每日任务**（安全签到 + 分享热爱 + 领地伙伴打卡 + 免费领券） |
| `--with-comment` | 配合 `--daily` 开启随机文章自动评论 |
| `--comment-file <path>` | 自定义评论池文本文件（每行或 `\|\|` 分隔一条，随机抽取） |
| `--dry-run` | 配合 `--daily` / `--pull-coupons` 仅预览不写操作 |
| `--do-sign` | 若今日未签到则执行原生安全签到（可单独运行或与其他动作组合） |
| `--supplement <YYYY-MM-DD>` | 消耗补签卡对指定日期补签（原生 `203760416` 签名） |
| `--list-tasks` | 查询并打印能量体与 Co 积分任务清单及完成状态 |
| `--do-share` | 执行文章分享 + 模拟被浏览上报闭环（完成「分享热爱」） |
| `--do-comment <text\|auto>` | 对指定/随机探索文章发表一条评论（传 `auto` 从文案池随机挑选） |
| `--target-id <articleId>` | 指定 `--do-share` / `--do-comment` 目标文章 ID |
| `--do-partner-clockin` | 自动筛选可用领地伙伴门店并提交一次到店打卡评价 |
| `--partner-id <hbId>` | 指定领地伙伴门店 `hbId` |
| `--list-coupons` | 扫描并打印领券中心全部在架优惠券及免费可领状态 |
| `--pull-coupons` | 一键扫描并领取全部符合条件的免费优惠券（永久跳过 Co 积分券） |
| `--export-ql` | 将当前会话导出为青龙面板 `LYNKCO_ACCOUNTS` 变量值 |
| `--ql-format <json\|hash>` | 青龙导出格式（默认 `json`，可选 `hash` 紧凑格式） |
| `--remark <name>` | 配合 `--export-ql` 写入账号备注名 |
| `--no-gric` / `--no-crypto` | 跳过 GRIC 车况接口，仅采集 UAA 个人、积分与签到数据 |
| `--include-capabilities` | 在车辆采集中附带 `/vehicle/capability/available` 全量能力集 |
| `--loop` / `--interval <sec>` | 开启定时循环采集及间隔秒数（默认 `300` 秒） |
| `--json` | 仅向 stdout 输出原始 JSON，便于管道对接 Grafana / Home Assistant 等系统 |
| `--debug` | 打印每个网关 HTTP 状态码与业务返回码 |
| `--selftest` | 离线自检全部加密、签名与业务逻辑 |

---

### 4.3 独立登录、刷新与会话导出：`lynkco_login.py`

默认对接实测认证网关 `https://app-services.lynkco.com.cn`，登录/刷新后同时维护标准 `.lynkco_session.json` 与旧版 `.lynkco_token`。

```bash
# 1. 获取极验 Geetest v4 配置与页面 URL
python lynkco_login.py --geetest-config

# 2. 使用极验 4 字段 JSON 自动完成服务端二次核验并发送短信验证码
python lynkco_login.py --send-sms --mobile 138xxxxxxxx --gt-json gt.json

# 3. 短信验证码登录（自动绑定设备并写入 .lynkco_session.json）
python lynkco_login.py --sms --mobile 138xxxxxxxx --code 123456

# 4. 账号密码登录（自动按 APK 同源 AesCrypto 加密密码）
python lynkco_login.py --pwd --mobile 138xxxxxxxx --password 你的密码 --gt-json gt.json

# 5. 检查当前 Token 是否有效 / 立即使用 refreshToken 续期
python lynkco_login.py --check
python lynkco_login.py --refresh

# 6. 导出青龙面板环境变量格式
python lynkco_login.py --export-ql
python lynkco_login.py --export-ql --ql-format hash --remark 主号
```

---

### 4.4 轻量级社区签到与补签：`lynkco_sign.py`

专注于每日签到、月度签到日历查看与补签卡补签，支持原生 `203760416` + KeyVault `SIGN_IN` 防重放签名及过期 Token 自动续期：

```bash
# 查状态 + 自动续期 + 执行原生安全签到
python lynkco_sign.py

# 只查今日状态与连续签到天数（不签到）
python lynkco_sign.py --status

# 查看本月签到日历及所有漏签日期
python lynkco_sign.py --status --calendar

# 消耗补签卡对指定漏签日期补签
python lynkco_sign.py --supplement 2026-12-10

# 离线算法自检
python lynkco_sign.py --selftest
```

凭据加载优先级：`--token` 参数 > `LYNKCO_SESSION` / `LYNKCO_TOKEN` 环境变量 > `.lynkco_session.json` > `.lynkco_token`。

---

### 4.5 抓包 HAR 凭据提取：`har_extract.py`

解析 mitmproxy / Charles / Fiddler 导出的已解密 HTTPS `.har` 文件，自动过滤 Aliyun SLS 日志 Token（`LOG STS.*`），同时提取 **UAA 会话（Token / RefreshToken / DeviceId / AccountId）** 与 **GRIC RS256 JWT**：

```bash
# 预览域名分布与提取到的 UAA / GRIC 凭据摘要
python har_extract.py capture.har

# 直接生成标准 .lynkco_session.json（可直接供所有脚本使用）
python har_extract.py capture.har --save-session

# 直接输出青龙面板 LYNKCO_ACCOUNTS 环境变量值
python har_extract.py capture.har --export-ql --remark 主号

# 明文打印完整提取 JSON
python har_extract.py capture.har --show
```

---

## 5. 采集数据输出文件与 CSV 字段说明

执行 `python lynkco_collect.py` 后，默认在 `collected_data/` 生成 3 类文件（均已在 `.gitignore` 中排除，防止隐私误提交）：

- `collected_data/lynkco_latest.json`：最近一次完整采集的原始结构化 JSON。
- `collected_data/history/collect_YYYYMMDD_HHMMSS.json`：按时间戳归档的历史快照。
- `collected_data/lynkco_metrics.csv`：带 UTF-8 BOM 的 Excel 友好指标时序表，每次采集追加一行，共 19 列：
  `collected_at`, `account_id`, `display_name`, `point_balance`, `growth`（能量体/成长值）, `coupon_count`, `point_income`（累计 Co 积分）, `sign_status`, `continue_days`, `vin`, `plate_no`, `model_name`, `odometer_km`, `fuel_level_pct`, `dte_km`, `battery_voltage`, `latitude`, `longitude`, `unread_messages`。

---

## 6. 一键离线自检（全部 5 个脚本）

所有脚本均内置离线校验向量，无需联网或登录真实账号即可完整验证加密、签名、解析与业务护栏：

```bash
python lynkco_ql.py --selftest
python lynkco_collect.py --selftest
python lynkco_sign.py --selftest
python lynkco_login.py --selftest
python har_extract.py --selftest
```

---

## 7. 安全与隐私最佳实践

1. **凭据文件权限**：脚本保存 `.lynkco_session.json`、`.lynkco_token`、`.lynkco_ql_state.json` 时均自动尝试设置 `0600` 仅属主可读权限。
2. **禁止提交隐私文件**：根目录 `.gitignore` 已屏蔽 `.lynkco_session.json`、`.lynkco_token`、`.lynkco_ql_state.json`、`collected_data/` 与 `*.har`，请勿使用 `git add -f` 强制纳入版本库。
3. **合理控制频率**：定时采集建议使用 `>= 300` 秒间隔；每日签到/任务保持早晚错峰（如 `09:17` / `21:17`）并保留随机抖动延迟，避免高频刷接口触发风控。
