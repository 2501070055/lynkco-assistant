# 领克 APP GitHub Actions 每日自动签到 / 任务 / 领券模板

配套 Android 客户端 `lynkco-app` 使用：手机端登录获取会话后，通过 **GitHub Actions Secrets 公钥加密 API** 一键推送到本仓库，即可在 GitHub 云端每天自动完成：

1. **每日安全签到**（原生 `203760416` + `KeyVault SIGN_IN`，支持 `40002` 密钥轮转重试）
2. **分享热爱任务**（幂等检测 + 随机文章选取 + `getShareCode` + `reporting?type=99` + `shareReporting`）
3. **随机文章自动评论**（幂等检测 + 拉取探索文章列表并过滤无效动态 + 随机选文发表评论）
4. **领地伙伴打卡**（幂等检测 + 自动筛选可用门店；无头环境遇极验风控自动温和跳过）
5. **免费优惠券一键拉取**（扫描推荐与全部分类在架券，永久跳过 Co 积分兑换券）
6. **自动续期回写保活**（每次刷新 Token 后自动回写最新 `LYNKCO_SESSION` 到 GitHub Secret）
7. **多渠道结果推送与失效告警**（Job Summary + 8 种可选推送 + Token 失效自动创建/恢复后自动关闭 Issue）

---

## 快速上手（3 步完成）

### 第 1 步：创建你的 GitHub 仓库并推送本目录
建议创建一个新的 GitHub 仓库（公开或私有均可，所有凭据仅存入加密的 **Actions Secrets**，绝不进入代码仓库）：

```bash
cd github-actions-runner
git init
git add .
git commit -m "init lynkco github actions runner"
git branch -M main
git remote add origin https://github.com/<你的用户名>/<你的仓库名>.git
git push -u origin main
```

### 第 2 步：创建一个最小权限的个人访问令牌 (PAT)
- **方式一：Fine-grained PAT（推荐，仅授权这 1 个仓库）**
  打开 GitHub → `Settings` → `Developer settings` → `Personal access tokens` → `Fine-grained tokens` → `Generate new token`：
  - **Repository access**：选 `Only select repositories`，只勾选刚创建的这个仓库
  - **Repository permissions**（只需以下 4 项 `Read and write`）：
    - `Secrets`：**Read and write**（第2步加密上传 `LYNKCO_SESSION`/推送配置，以及云端自动续期回写）
    - `Actions`：**Read and write**（第3步远程触发运行、查结果与本机后台轮询）
    - `Contents`：**Read and write**（第1步从手机上传 `runner.py` / `requirements.txt` / `README.md`）
    - `Workflows`：**Read and write**（第1步从手机上传 `.github/workflows/daily_checkin.yml`）
  - *(注：脚本部署完成后，日常运行仅需 `Secrets` + `Actions` 两项)*
- **方式二：Classic PAT（备选，可选永不过期）**
  在 `Tokens (classic)` 只需勾选 **`repo`** 和 **`workflow`** 两项，其余全部不勾。

### 第 3 步：在手机 App (`lynkco-app`) 三步完成配置
1. 在手机上打开 **领克签到助手 (`lynkco-app`)** 并登录领克账号。
2. 点击右上角 **设置** → 找到 **「GitHub 云端每天自动签到」** 卡片，填写仓库与 PAT：
   - **第1步**：点 **「上传自动签到脚本到 GitHub」**（免电脑初始化空仓库或更新脚本）
   - **第2步**：按需选好推送渠道后点 **「上传我的登录信息与推送设置」**
   - **第3步**：点 **「立即在云端运行一次测试」**，约 30 秒后点 **「查结果并弹通知」** 验证。

---

## 调度计划与可选通知配置

- **定时调度**：默认每天北京时间 `09:17` 主执行（`17 1 * * *`）、`21:23` 幂等补漏（`23 13 * * *`），错开 GitHub Actions UTC 00/12 点高峰与整 5 分钟刻度，并附带 0–180 秒随机延迟防整点风控。
- **手动触发**：GitHub 仓库 → `Actions` → `LynkCo Daily Auto Check-in` → `Run workflow`，可勾选开关单项任务。
- **可选通知 Secrets**（全部可选，在仓库 `Settings → Secrets and variables → Actions` 按需添加即生效）：

| Secret 名称 | 说明 |
| --- | --- |
| `BARK_URL` | Bark 推送地址，例如 `https://api.day.app/你的Key` |
| `SERVERCHAN_SENDKEY` | Server酱 Turbo SendKey |
| `PUSHPLUS_TOKEN` | PushPlus Token |
| `WECOM_WEBHOOK` | 企业微信群机器人 Webhook URL |
| `FEISHU_WEBHOOK` | 飞书自定义机器人 Webhook URL |
| `DINGTALK_WEBHOOK` | 钉钉自定义机器人 Webhook URL |
| `TG_BOT_TOKEN` & `TG_CHAT_ID` | Telegram Bot Token 与目标 Chat ID |
| `NTFY_URL` & `NTFY_TOKEN` | ntfy 主题地址（如 `https://ntfy.sh/你的随机主题名`，可选 Token） |

## 本地离线自检

```bash
python runner.py --selftest

# 只读查询：状态（今日签到/连签/补签卡/任务）+ 权益（能量体/Co 积分/券数量/我的能量）
python runner.py --session .lynkco_session.json --query --no-jitter
```

> 任务实现已对齐 lynkauto-1.0.6：动态密钥签到、partner 通道（bearer 优先、鉴权失败自动回退 bare）、
> 分享码长度校验与分享链接输出、探广场最新文章评论、领地打卡按真实能量体到账判成功、领券前后券数量核对、
> 状态/权益查询聚合。可选环境变量：`LYNKCO_PARTNER_STAR`（1~5，默认 5）、`LYNKCO_SHARE_CONTENT_ID`（指定分享文章）。
