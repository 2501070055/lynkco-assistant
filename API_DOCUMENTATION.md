# 领克 APP (`com.lynkco.customer` v4.3.1) 接口与自动采集说明文档

> 本文档整理自实机无线 ADB 抓包、APK DEX/Native/H5 JS 逆向分析以及 Python 与 Android 实机联调结果，覆盖 **UAA 个人/积分/签到/任务/社区/领券中心网关** 与 **GRIC 车联网 TSP v2.1 网关** 的签名算法、认证链路、已采集接口参数与返回结构，以及自动化脚本与 Android 客户端说明。

---

## 目录

1. [架构总览](#1-架构总览)
2. [网关签名与加密算法](#2-网关签名与加密算法)
   - [2.1 UAA 网关签名（AliCloud API Gateway HMAC-SHA256）](#21-uaa-网关签名alicloud-api-gateway-hmac-sha256)
   - [2.2 GRIC 车联网网关签名（v2.1 HMAC-SHA256 + AES-128-CBC）](#22-gric-车联网网关签名v21-hmac-sha256--aes-128-cbc)
3. [登录、风控校验与会话生命周期接口](#3-登录风控校验与会话生命周期接口)
4. [个人中心、会员、积分与能量体接口（UAA）](#4-个人中心会员积分与能量体接口uaa)
5. [每日签到、账号任务、社区、打卡与领券接口（UAA）](#5-每日签到账号任务社区打卡与领券接口uaa)
   - [5.1 每日签到与补签](#51-每日签到与补签)
   - [5.2 账号任务中心查询接口](#52-账号任务中心查询接口uaa-204644386--token)
   - [5.3 自动分享完成「分享热爱」完整链路](#53-自动分享完成分享热爱完整链路源自-vendored9b2629js)
   - [5.4 探索内容、文章详情与自动评论接口](#54-探索内容文章详情与自动评论接口uaa-204644386)
   - [5.5 领地伙伴到店扫码打卡接口](#55-领地伙伴到店扫码打卡接口uaa-204644386源自-page-publish-eval实机验证通过)
   - [5.6 领券中心与优惠券一键拉取接口](#56-领券中心与优惠券一键拉取接口uaa-204644386)
6. [车辆信息、实时车况与车联消息接口（GRIC）](#6-车辆信息实时车况与车联消息接口gric)
7. [APK 反编译 / 抓包发现的未启用与扩展接口全量索引](#7-apk-反编译--抓包发现的未启用与扩展接口全量索引)
   - [7.1 抓包实测未纳入采集脚本的接口 (`captured_traffic.jsonl`)](#71-抓包实测未纳入采集脚本的接口-captured_trafficjsonl)
   - [7.2 GRIC 车联网、远控、数字钥匙与智能助理接口 (`jadx_snc_all` Retrofit)](#72-gric-车联网远控数字钥匙与智能助理接口-jadx_snc_all-retrofit)
   - [7.3 UAA / H5 / 社区 / 会员 / 活动 / 购车商城扩展接口 (`vendor` & `cordova` JS)](#73-uaa--h5--社区--会员--活动--购车商城扩展接口-vendor--cordova-js)
   - [7.4 周边独立业务域名接口（抓包观测）](#74-周边独立业务域名接口抓包观测)
8. [自动化采集脚本使用指南 (`lynkco_collect.py`)](#8-自动化采集脚本使用指南-lynkco_collectpy)
9. [Android 客户端实现 (`lynkco-app`) 与常见错误排错](#9-android-客户端实现-lynkco-app-与常见错误排错)

---

## 1. 架构总览

领克 APP 后台由两大独立鉴权与签名体系构成（其中 UAA 网关按调用端分为 H5 与原生两个密钥渠道，安全敏感接口叠加 `KeyVault` 动态签名）：

| 体系 | 主要域名 | 用途 | 认证凭据 | 签名方式 |
| --- | --- | --- | --- | --- |
| **UAA 网关（H5 渠道）** | `https://app-services.lynkco.com.cn`<br>`https://app-api-gw-toc.lynkco.com` | 登录、极验校验、个人资料、会员等级、积分/能量体查询、签到状态查询、OAuth2 授权码 | 请求头 `token: bearer<uuid>`<br>（有效期 30 分钟，支持 `refreshToken` 续期 30 天） | 阿里云网关 `HmacSHA256`<br>（`X-Ca-Key=204644386`） |
| **UAA 网关（原生渠道 + KeyVault）** | `https://app-api-gw-toc.lynkco.com` | 动态密钥拉取、`/sign/upgrade/secured` 安全签到、`/sign/upgrade`、`/sign/supplementSign` | 请求头 `token: bearer<uuid>` | 阿里云网关 `HmacSHA256`（`X-Ca-Key=203760416`，`SWGeelyCode`）+ `X-Signature`（`SHA-256`） |
| **GRIC TSP 网关** | `https://gric-api.geely.com`<br>`https://gric-hf-api.geely.com` | 绑定车辆列表、T-Box 详情、实时车况 Telemetry（油量/里程/续航/胎压/定位/门锁）、车辆能力集、车联告警/提醒消息 | 请求头 `AUTHORIZATION: <RS256 JWT>`<br>（通过 UAA `accessCode` 换取，支持 `/refresh/token` 续期） | GRIC `2.1` `HMACSHA256` + `X-VEHICLE-IDENTIFIER` (`AES-128-CBC` VIN) |

> **关键差异说明**：
> - 绝大多数登录与只读接口在 H5 渠道密钥 `204644386` 下均可正常返回 HTTP 200；
> - 部分风控接口（如 `/app/signature/secret`、`/up/api/v1/user/sign/upgrade/secured`、`/up/api/v1/user/sign/upgrade`、`/up/api/v1/user/sign/supplementSign`）仅放行原生渠道 Key `203760416`（使用 `204644386` 会报 `HTTP 403 {"raw":"Unauthorized Consumer"}`）。
> - **业务成功判定差异**：UAA `/auth/*` 与 `/app/signature/secret` 成功返回 `"code": "success"`；UAA `/up/api/*` 与积分/能量接口成功返回 `"code": "200"` 且 `"success": true`；GRIC 网关成功返回 `"code": "0"`。

---

## 2. 网关签名与加密算法

### 2.1 UAA 网关签名（AliCloud API Gateway HMAC-SHA256）

参考实现：`build_uaa_signature`（[lynkco_collect.py](./lynkco_collect.py)）、`build_signature`（[lynkco_sign.py](./lynkco_sign.py)）。

- **常量**：
  - `X-Ca-Key`: `"204644386"`
  - `APP_SECRET`: `"QCl7udM3PB9cOIOwquwPglikFQnzJRsX"`
  - `X-Ca-Signature-Method`: `"HmacSHA256"`
  - `X-Ca-Signature-Headers`: `"X-Ca-Key,X-Ca-Timestamp,X-Ca-Nonce,X-Ca-Signature-Method"`

- **参与签名头拼接顺序（`SIGN_ORDER`）**：
  1. `X-Ca-Key`
  2. `X-Ca-Nonce`（UUID v4）
  3. `X-Ca-Signature-Method`（`HmacSHA256`）
  4. `X-Ca-Timestamp`（13 位毫秒时间戳）

- **Query 规范化**：
  - 若 URL 含查询参数，按参数名 ASCII 升序排列，拼接为 `path?k1=v1&k2=v2`（空值保留键名或 `k=`）。

- **待签串格式（`\n` 分隔）**：
  ```text
  <METHOD>
  */*
  
  application/json
  
  X-Ca-Key:204644386
  X-Ca-Nonce:<uuid>
  X-Ca-Signature-Method:HmacSHA256
  X-Ca-Timestamp:<ts_ms>
  <path_with_sorted_query>
  ```
  > 注：第 3 行（`Content-MD5` 占位）与第 5 行（`Date` 占位）必须为空行。

- **签名值**：
  ```text
  X-Ca-Signature = Base64(HMAC_SHA256(APP_SECRET, string_to_sign.encode("utf-8")))
  ```
- **附加请求头**：`Accept: */*`、`Content-Type: application/json`、`token: <uaa_token>`（未登录接口不传 `token`）。
- **OkHttp / HTTP 客户端重要陷阱（`Content-Type` 精确匹配）**：
  - 使用 H5 Key `204644386` 发送 POST 请求时，AliCloud 网关会按实际收到的 `Content-Type` 请求头重新拼接待签串第 4 行。
  - 若使用 OkHttp `String.toRequestBody("application/json".toMediaType())`，OkHttp 默认会自动改写为 `application/json; charset=utf-8`，导致网关按 `application/json; charset=utf-8` 验签而客户端按 `application/json` 签名，触发 `HTTP 403 Invalid Signature`（响应体为空，错误描述在响应头 `X-Ca-Error-Message`）。
  - 解决方案：发送 `ByteArray.toRequestBody("application/json".toMediaType())`（保留精确 `Content-Type: application/json`），或将实际发送值同步纳入第 4 行参与签名。

#### 2.1.1 原生 Android 渠道（`X-Ca-Key=203760416`）与动态场景签名（`KeyVault`）
部分强风控写入接口（如 `/app/signature/secret`、`/up/api/v1/user/sign/upgrade/secured`、`/up/api/v1/user/sign/upgrade`、`/up/api/v1/user/sign/supplementSign`）仅放行原生客户端 Key，使用 H5 Key `204644386` 会返回 `HTTP 403 {"raw":"Unauthorized Consumer"}`。

- **原生 AliCloud 常量**（源自 `libkeyvault.so` / `Constants.java`）：
  - `X-Ca-Key`: `"203760416"`，`APP_SECRET`: `"e1msl9aqd101gfcjpo873hrs5jg752og"`
  - `X-Ca-Appcode`: `"SWGeelyCode"`、`Ca_version`: `"1"`、`User-Agent`: `"ALIYUN-ANDROID-UA"`
  - `Accept`: `"application/json; charset=utf-8"`
  - `Content-Type`: 有请求体为 `"application/json; charset=utf-8"`（且计算 `Content-MD5 = Base64(MD5(bodyBytes))`）；GET 为 `"application/x-www-form-urlencoded; charset=utf-8"`（`Content-MD5` 为空）
  - `Date`: RFC 1123 GMT 时间戳（例如 `Mon, 14 Dec 2026 04:24:51 GMT`）
  - `X-Ca-Signature-Headers`: 小写升序的 `token`（有值时）,`x-ca-appcode`,`x-ca-key`,`x-ca-nonce`,`x-ca-timestamp`
  - **待签串格式**：
    ```text
    <METHOD>
    application/json; charset=utf-8
    <Content-MD5 或空>
    <Content-Type>
    <Date (RFC 1123 GMT)>
    <按小写键名升序拼接的签名头: k:v\n>
    <path_with_sorted_query>
    ```
  - **校验向量（GET / POST）**：
    - `GET /up/api/v1/user/sign/day/info`（`ts=1797222291841`, `nonce=9d9cbc2c-c045-49a2-a4b1-2defd3c2aba5`, `date=Mon, 14 Dec 2026 04:24:51 GMT`, `token=bearer00000000-0000-4000-8000-000000000001`）→ `X-Ca-Signature = i2fa8HI5f5Do8OLKwO1DL+2dIUvFSkYId/6mg5EZFE8=`
    - `POST /app/api/userwhite/isHitQuery`（Body `{"ruleCode":"APPXSMS"}`, 无 `token`, `ts=1797221326510`, `nonce=4573488a-78f2-4356-9ef3-522e4a29e10a`, `date=Mon, 14 Dec 2026 04:08:46 GMT`）→ `Content-MD5 = ukYRayH5HLYck1iTDXf8DA==`, `X-Ca-Signature = 3mjj3QKVN0peepF9qfXi/wMryuJ82NqdMb7u6yApeus=`

- **动态场景防重放签名 `X-Signature`**（源自 `SceneSignatureInterceptor` + `ScenePathRegistry` + `libkeyvault.so`）：
  1. 路径映射：目前 `ScenePathRegistry` 注册了 `/up/api/v1/user/sign/upgrade/secured` → `SIGN_IN`。
  2. 先使用原生 `203760416` 请求 `GET https://app-api-gw-toc.lynkco.com/app/signature/secret`（头 `X-Scene-Code: SIGN_IN`），获取 `data.secret`（32 字符动态密钥）。
  3. 场景参数由 `KeyVault.nativeSceneParams("SIGN_IN")` 固定提供：`{"path":"/sign/upgrade/secured"}`。
  4. 与阿里云头复用同一个 `ts = X-Ca-Timestamp` 与 `nonce = X-Ca-Nonce`，移除 `X-Scene-Code` 与 `X-Sign-Params` 标记头，按以下公式计算 `X-Signature`：
     ```text
     X-Signature = lowercase_hex(SHA256("${ts}|${nonce}|{\"path\":\"/sign/upgrade/secured\"}|SIGN_IN|${secret}"))
     ```
  5. **校验向量（Unicorn ARM64 仿真 `libkeyvault.so::nativeSignDynamic` 实测一致）**：
     - `ts=1797222291841`, `nonce=9d9cbc2c-c045-49a2-a4b1-2defd3c2aba5`, `secret=3ab54e5e3187b1024f89792f6291a20f` → `X-Signature = d83701be408d3dcc17ba0c5c5de96edd034f56e613dc94412477c627f870d6ed`
  6. 若接口返回 `code == "40002"`（动态密钥已轮转），重新拉取 `/app/signature/secret` 刷新 `secret` 后重试一次。

---

### 2.2 GRIC 车联网网关签名（v2.1 HMAC-SHA256 + AES-128-CBC）

参考实现：`build_gric_signature`、`aes_encrypt_vin`（[lynkco_collect.py](./lynkco_collect.py)），对应 APK 类 `com.geely.snc.network.http.biz.utils.GLSignatureCalculator` 与 `AESOperator`。

- **WhiteBox 密钥（已从 `WhiteBoxInfo` 运行时内存还原并验证匹配抓包签名）**：
  - `X-APP-ID`: `"GEELYCNCH001M0001"`
  - `X-API-SIGNATURE-VERSION`: `"2.1"`
  - `GRIC_APP_SECRET`: `"e70024ed24bda3cbd4a6295ed3fac5aa"`
  - `AES_KEY`（16 字节）: `"2cd8bafdd1c4789a"`
  - `AES_IV`（16 字节）: `"765a61ce8a29a2e1"`

- **VIN 加密（`X-VEHICLE-IDENTIFIER`）**：
  - 算法：`AES/CBC/PKCS5Padding`（128-bit PKCS7 填充），密钥 `AES_KEY`，IV `AES_IV`，输出 Base64。
  - 校验向量：`VIN = "L6T00000000000001"` → `"1pcfFzcUzGo/mjRlOuwYNhiWV+rO5JqoRqmf1o+YNYc="`。

- **标准公共请求头**：
  - 基础头：`X-TENANT-ID: LYNKCO`、`X-PLATFORM: Android`、`X-SALES-PLATFORM: LYNKCO`、`X-DEVICE-BRAND: xiaomi`、`X-DEVICE-MODEL: 24122RKC7C`、`X-DEVICE-OS-VERSION: Android 15 (API 35)`、`X-APP-VERSION: 4.3.1`、`X-APP-ID: GEELYCNCH001M0001`、`ACCEPT: application/json; charset=UTF-8`、`Content-Type: application/json; charset=UTF-8`、`ACCEPT-LANGUAGE: zh_CN`、`X-API-SIGNATURE-VERSION: 2.1`、`X-API-SIGNATURE-NONCE: <uuid>`、`X-TIMESTAMP: <ts_ms>`、`X-DEVICE-ID: <uuid>`、`AUTHORIZATION: <gric_jwt>`（已认证接口必传）。
  - 车辆上下文头（需要指定车辆时必传）：
    - `X-VEHICLE-IDENTIFIER`: `Base64(AES_CBC(VIN))`
    - `X-VEHICLE-BRAND`: `"LYNKCO"`
    - `X-VEHICLE-SERIES`: `Base64(seriesCode)`（如 `"BX11-B1"` → `"QlgxMS1CMQ=="`）
    - `X-TSP-PLATFORM`: `str(tspPlatform)`（如 `"2"`）

- **参与签名的 21 个请求头白名单（全部转小写后按字典序排列）**：
  `accept-language`、`authorization`（空值跳过）、`x-api-signature-nonce`、`x-api-signature-version`、`x-app-id`、`x-app-version`、`x-device-brand`、`x-device-id`、`x-device-model`、`x-device-os-version`、`x-ota-version`、`x-platform`、`x-project-id`、`x-sales-platform`、`x-tenant-id`、`x-timestamp`、`x-tsp-platform`、`x-vehicle-brand`、`x-vehicle-identifier`、`x-vehicle-model`、`x-vehicle-series`。

- **待签串构造规则**：
  1. **Header 段**：每个白名单命中头按小写键名排序，拼接 `<lower_key>:<value>\n`。
  2. **Query 段**（存在 `?` 参数时）：按参数名排序，参数值执行替换 `* -> %2A`、`%2F -> /`、`%3F -> ?`，拼成 `k1=v1&k2=v2\n`。
  3. **Body 段**（存在请求体且 `Content-Type` 含 `application/json` 时）：JSON 规范化（`disableHtmlEscaping` / 无多余空格）后计算 MD5 并 Base64，末尾加 `\n`。
  4. **Method + Path 段**：`<METHOD>\n<path>`（截取域名 `.com` 之后、`?` 之前路径，例如 `/ms-vehicle-status/api/v2.0/vehicle/status/latest`）。

- **签名计算**：
  ```text
  X-SIGNATURE = Base64(HMAC_SHA256(GRIC_APP_SECRET, string_to_sign.encode("utf-8")))
  ```

---

## 3. 登录、风控校验与会话生命周期接口

> 涉及 UAA 认证（`https://app-services.lynkco.com.cn`）与 GRIC OAuth2 换票（`https://gric-api.geely.com`）。

### 3.1 获取极验 Geetest v4 配置
- **方法 / 路径**：`GET https://app-services.lynkco.com.cn/auth/v1/security/config?type=GEE_TEST_V4`
- **认证 / 必填头**：无认证，需传 `tenantId: 569001643002`（缺省报 `"品牌参数错误"`）
- **返回示例**：
  ```json
  {
    "code": "success",
    "data": {
      "apiServer": "https://captcha4.geely.com",
      "staticServer": "https://captcha4.geely.com/www/js/",
      "resourcePath": "https://captcha4.geely.com/www/gt4-index.html",
      "captchaId": "c0c2cbf62cbea3fab121d32a6389585a",
      "type": "GEE_TEST_V4",
      "typeSwitch": true
    }
  }
  ```

- **客户端 WebView 滑块对接规范**（源自 `https://captcha4.geely.com/www/gt4-index.html`）：
  - 直接加载 `<resourcePath>?captchaId=<captchaId>`，**不要**在 `loadDataWithBaseURL` 中改写为非 `captcha4.geely.com` 的伪造 HTML，否则极验服务端校验设备环境会触发“操作异常”。
  - 向 WebView 注入 `JSInterface`（`@JavascriptInterface fun gt4Notify(payload: String)`），接收格式为 `{"status":"success","data":{"lot_number":"...","pass_token":"...","gen_time":"...","captcha_output":"..."}}` 或失败/关闭事件（`ready` 时可执行 `window.jsBridge.callback('showBox')` 自动弹出滑块框）。

### 3.2 极验 Geetest v4 结果二次核验
- **方法 / 路径**：`POST https://app-services.lynkco.com.cn/auth/v1/security/geeTestV4/validate`
- **必填请求头**：`tenantId: 569001643002`、`Content-Type: application/json`（勿带 `; charset=utf-8`）
- **请求体（JSON）**：
  ```json
  {
    "lotNumber": "6f7bd9f06b4f137b39606d2c7e4bb0a8",
    "passToken": "201ee997b175e31a4bac9ba5f2be00dd...",
    "genTime": "1797222232",
    "captchaOutput": "..."
  }
  ```
- **返回关键字段**：`data.certifyId`（等于 `lotNumber`）、`data.pass` (`true`)、`data.verifyTime`。

### 3.3 密码登录（新设备会触发风控转短信）
- **方法 / 路径**：`POST https://app-services.lynkco.com.cn/auth/login/sliding/login`
- **Query 参数**：`username=<mobile>`、`password=<hex>`、`challenge=<lotNumber>`、`appVersion=4.3.1`、`hardwareDeviceId=<deviceId前16位>`、`deviceType=ANDROID`、`deviceId=<32位hex>`、`deviceModel`
- **密码加密规则**（源自 `com.lynkco.user.utils.AesCrypto`）：
  - 使用 `AES/CBC/PKCS5Padding`（PKCS7），Key = `"db2139561c9fe068"`，IV = `"db2139561c9fe068"`，输出**小写十六进制字符串**（如 `"9d65a8875a154f1ca9f3f361ea5ee0bf"`）。
- **请求头**：附加 `certifyId: ""`，请求体 `{}`。
- **说明**：受信任设备返回与 `3.5` 相同的 `centerTokenDto`；未信任设备返回 `{"code":"untrusted.device","data":null,"message":"未信任设备登录，需要跳转至手机号验证码登录"}`，客户端应自动引导转入 `3.4`/`3.5` 短信验证码登录。

### 3.4 发送登录短信验证码
- **方法 / 路径**：`POST https://app-services.lynkco.com.cn/auth/login/sliding/sendSms`
- **必填请求头**：`tenantId: 569001643002`、`Content-Type: application/json`
- **请求体（JSON）**：`{"challenge": "<geetest_lotNumber>", "mobile": "<手机号>"}`
- **返回示例**：`{"code":"success","data":"短信已发送","message":"API调用成功"}`

### 3.5 手机验证码登录
- **方法 / 路径**：`POST https://app-services.lynkco.com.cn/auth/login/mobileCodeLogin`
- **Query 参数**：`deviceType=ANDROID`、`appVersion=4.3.1`、`hardwareDeviceId=<deviceId前16位>`、`mobile`、`deviceModel`、`deviceId=<32位hex>`、`verificationCode`
- **请求体**：`{}`
- **返回关键字段**：
  - `data.centerTokenDto.token` / `cepToken` / `svcToken`（`bearer...`）
  - `data.centerTokenDto.refreshToken`（`bearer...`）
  - `data.centerTokenDto.expireAt`（毫秒时间戳，约 +30 分钟）
  - `data.centerTokenDto.refreshExpireAt`（毫秒时间戳，约 +30 天）
  - `data.centerUserInfoDto`（`id`, `displayName`, `mobile`, `avatarUrl`, `deviceId`, `tenantId` 等）

### 3.6 绑定设备记录
- **方法 / 路径**：`POST https://app-services.lynkco.com.cn/auth/device/bind`
- **认证**：`token`
- **请求体（JSON）**：`{"accountId": "<accountId>", "device": "<deviceId>", "deviceType": "Android"}`
- **返回**：`{"code":"success","data":true,"message":"API调用成功"}`

### 3.7 UAA Token 刷新（实测通过）
- **方法 / 路径**：`GET https://app-services.lynkco.com.cn/auth/login/refresh`
- **Query 参数**：`refreshToken=<uaa_refresh_token>&deviceId=<deviceId>`
- **附加请求头**：`OAUTH: false`、`x-requireToken: false`（无需 `token` 头）
- **返回**：`data.centerTokenDto`（刷新并返回新的 `expireAt` 与 `refreshExpireAt`）。

### 3.8 获取 OAuth2 `accessCode`（UAA → GRIC 桥梁，实测通过）
- **方法 / 路径**：`GET https://app-services.lynkco.com.cn/auth/oauth2/access-code?scope=openid&state=vehiclenet`
- **认证**：`token`
- **返回**：`data.accessCode`（例如 `"1000000000000000000"`）。

### 3.9 换取 GRIC JWT Token（实测通过）
- **方法 / 路径**：`POST https://gric-api.geely.com/ms-midground-user/api/v1.0/user/auth/get/token`
- **签名**：GRIC v2.1（无需 `AUTHORIZATION`）
- **请求体（JSON）**：`{"authCode": "<accessCode>", "identityType": "1"}`
- **返回关键字段**：
  - `data.accessToken`（RS256 JWT，含 `sub`, `openId`, `userId`, `deviceId`, `exp`, `brand="LYNKCO"`）
  - `data.refreshToken`（RS256 Refresh JWT）
  - `data.accessExpiresTimestamp` / `data.refreshExpiresTimestamp`

### 3.10 刷新 GRIC JWT Token（实测通过）
- **方法 / 路径**：`POST https://gric-api.geely.com/ms-midground-user/api/v1.0/user/auth/refresh/token`
- **签名**：GRIC v2.1
- **请求体（JSON）**：`{"refreshToken": "<gric_refresh_token>"}`
- **返回**：同 `3.9`（`code="0"`，包含新 `accessToken` 与 `refreshToken`）。

### 3.11 登出接口（代码定义）
- UAA 登出（源自 `SWUserSessionComponent.java`）：`GET https://app-services.lynkco.com.cn/auth/login/logout`
- GRIC 登出（源自 `GLLoginServiceApi.java`）：`POST https://gric-api.geely.com/ms-midground-user/api/v1.0/user/auth/logout`

---

## 4. 个人中心、会员、积分与能量体接口（UAA）

> 以下接口均需 UAA 网关签名 + 请求头 `token: <uaa_token>`，全部已通过 Python 实测（HTTP 200）。

| 接口名称 | Method & Host + Path | 请求参数 | 实测核心返回字段 (`data`) |
| --- | --- | --- | --- |
| **用户信息** | `GET https://app-services.lynkco.com.cn/auth/user/info` | 无 | `id`, `displayName`, `avatarUrl`, `mobile`, `status`, `createdAt`, `updatedAt`, `brandCode`, `channelCode`, `channelName`, `deviceId`, `hardwareDeviceId`, `deviceType`, `deviceModel`, `tenantId` |
| **车主身份校验** | `GET https://app-services.lynkco.com.cn/app/setUp/check/car/owner` | 无 | `boolean`（如 `true`） |
| **个人资产总览** | `GET https://app-api-gw-toc.lynkco.com/app/setUp/all/count` | 无 | `pointBalance` (Co积分余额), `growth` (能量体/成长值，官方两者共用该字段), `couponCount` (优惠券), `medalCount` (勋章), `collectionCount`, `focusCount`, `fansCount`, `publishCount` |
| **会员详细资料** | `GET https://app-api-gw-toc.lynkco.com/app/member/service/memberInFo` | 无 | `id`, `avatar`, `point`, `expirePoint`, `incomePoint`, `accountLevelVo` (`levelId`, `name`, `num`, `growth`, `icon`, `bigIcon`, `expiredAt`, `status`), `hasMedals[]` (`medalId`, `medalName`, `levelName`, `icon`, `status`), `communityIdentify`, `vehicleIdentify`, `vehicleIdentifyUrl` |
| **Co 积分账户（接口名 myEnergy）** | `GET https://app-api-gw-toc.lynkco.com/app/energy/myEnergy` | 无 | `accountId`, `userId`, `point` (Co积分余额，等同 `pointBalance`), `expirePoint` (即将过期 Co积分), `incomePoint` (累计获得 Co积分) |
| **Co 积分过期信息** | `GET https://app-api-gw-toc.lynkco.com/app/energy/expire` | 无 | `expriedDate` (如 `"2027-01-01 00:00:00"`), `point` (即将过期 Co积分) |
| **我的能量体 / 成长值** | `GET https://app-api-gw-toc.lynkco.com/app/energy/my/growth` | 无 | `accountId`, `accountLevelVo` (`growth` 即能量体/成长值，等于 `all/count.growth`, `levelId`, `name`, `num`, `icon`, `bigIcon`, `createAt`, `expiredAt`) |
| **能量任务合集** | `GET https://app-api-gw-toc.lynkco.com/up/api/v1/user/collection/detail/energy` | 无 | `id`, `collectionName`, `collectionCode`, `catalogueNum`, `taskNum`, `enable`, `createTime`, `updateTime`, `catalogueList[]` (`catalogueName`, `taskList`) |
| **积分任务合集** | `GET https://app-api-gw-toc.lynkco.com/up/api/v1/user/collection/detail/point` | 无 | 同上（积分维度的任务分类与任务列表） |

> **字段语义提醒**：官方 App「我的」页的「能量体」取 `all/count.growth`（与成长值同一字段，官方 `MineFragment` 绑定 `energy_body_value = growth`）；`/app/energy/myEnergy` 虽路径含 `energy`，返回的 `point/expirePoint/incomePoint` 实为 **Co 积分**（官方 H5「Co积分总数」取 `data.point`）；`/app/energy/expire` 的 `point` 是即将过期 Co 积分而非能量体。

---

## 5. 每日签到、账号任务、社区、打卡与领券接口（UAA）

### 5.1 每日签到与补签
> 域名均为 `https://app-api-gw-toc.lynkco.com`，需 UAA 网关签名 + `token`。只读查询接口已全部实测 HTTP 200；写操作接口仅在主动执行签到/补签时调用。

| 接口名称 | Method & Path | 请求体 / 头 | 实测/已确认返回与说明 |
| --- | --- | --- | --- |
| **今日签到状态** | `GET /up/api/v1/user/sign/day/info` | 无 | `data.userId`, `data.date` (`YYYY-MM-DD`), `data.signStatus` (`0`=未签, `1`=已签) |
| **月度签到日历** | `POST /up/api/v1/user/sign/sign/info` | `{"startDate": "2026-12-01", "endDate": "2026-12-31"}` | 返回日期映射字典：`{"2026-12-01": {"userId": ..., "date": "...", "signStatus": 0|1}, ...}` |
| **连续签到与补签卡** | `GET /up/api/v1/userReward/getContinueDaysAndSignCard` | 无 | `data.continueDays` (连续天数), `data.signCardNumber` (补签卡数) |
| **签到里程碑任务列表** | `GET /up/api/v1/userReward/getTaskList` | 无 | 数组：`[{"taskName", "taskProcess", "rewardContent": [...]}, ...]` |
| **365 签到展示配置** | `GET /up/api/v1/user/sign/365DisplayInfo` | 无 | `identityType`, `showBanner`, `bannerText`, `showPopup`, `popupText`, `protectionEndTime` |
| **签到提示配置** | `GET /up/api/v1/userSignTip/getTipConfig` | 无 | `tipsMessage`, `signTipFlag` |
| **获取场景动态签名密钥** | `GET /app/signature/secret` | 需原生 `203760416` 签名；头 `X-Scene-Code: SIGN_IN` | 返回 `data.sceneCode` 与 32 位 `data.secret`（用于计算 `X-Signature`） |
| **执行签到 (>=4.3.0 安全版)** | `POST /up/api/v1/user/sign/upgrade/secured` | 需原生 `203760416` 签名；Body `{}`；头 `X-Signature: <sha256_hex>`, `use_security: true` | 写操作，触发当日签到（见 2.1.1） |
| **执行签到 (旧版)** | `POST /up/api/v1/user/sign/upgrade` | 需原生 `203760416` 签名；Body `{}`；头 `use_security: true` | 写操作，旧版签到入口（[lynkco_sign.py](./lynkco_sign.py)） |
| **执行补签** | `POST /up/api/v1/user/sign/supplementSign` | 需原生 `203760416` 签名；Body `{"date": <date_ms>}`；头 `use_security: true` | 写操作，消耗补签卡（[lynkco_sign.py](./lynkco_sign.py)） |

### 5.2 账号任务中心查询接口（UAA `204644386` + `token`）

| 接口名称 | Method & Host + Path | 说明与返回结构 |
| --- | --- | --- |
| **能量体任务集合** | `GET https://app-api-gw-toc.lynkco.com/up/api/v1/user/collection/detail/energy` | 返回 `data.catalogueList[]`（`新手任务`/`日常任务`/`进阶任务`），每条含 `taskId`, `taskName`, `taskStatus` (`0`=未完成, `1`=已完成), `rewardExplain`, `taskExplain`, `taskUrl`, `enable` |
| **Co 积分任务集合** | `GET https://app-api-gw-toc.lynkco.com/up/api/v1/user/collection/detail/point` | 同上（包含 `taskId`, `pointExplain`, `taskStatus`, `taskExplain`） |
| **单任务实时状态检查** | `GET https://app-api-gw-toc.lynkco.com/up/api/v1/user/task/status?taskId=<id>` | 来自 `user-task_index.js`；返回 `enable`、`taskUrl` 与任务可用状态（成功 `"code": "200"`） |

常用日常任务 ID 对照：
- `taskId=8`（能量体 `+1`）：每日签到
- `taskId=10`（能量体 `+2`） / `taskId=1006`（Co积分 `+5`）：**分享热爱**（车主每日首次分享内容且当日被浏览）
- `taskId=11`（能量体 `+2`） / `taskId=1011`（Co积分）：**打卡领地伙伴**（前往领地伙伴店铺扫码打卡评价）
- `taskId=2011`（能量体 `+2`） / `taskId=14`（Co积分 `+20`）：**评论加精**（发布优质评论被加精）

### 5.3 自动分享完成「分享热爱」完整链路（源自 `vendor.ed9b2629.js`，已实机验证通过）
该任务判定规则为**“分享上报 + 分享页被访问记录”**，使用 H5 签名 `204644386` 依次调用以下接口即可完成闭环（实机运行后能量体与积分任务中 `分享热爱` 均立即更新为 `taskStatus=1` 已完成）：

1. **获取推荐文章 ID**（可选，未指定目标时调用，公开免 `token`）：
   - `GET https://app-api-gw-toc.lynkco.com/app/explore/home-page/v3/list?pageNum=1&pageSize=5`
   - 从 `data.queryResult.items[0].id` 取文章 ID（例如 `"2129750340365672448"`）。
2. **申请风控分享码 `shareCode`**：
   - `GET https://app-api-gw-toc.lynkco.com/app/v1/task/getShareCode`（需 `token`）
   - 附加请求头：
     - `use_security: true`
     - `risk_type: 1`
     - `appVersion: 4.3.1`
     - `risk_request_info`: `{"openTimeStamp":<ms>,"shareContentType":1,"shareContentURL":"https://h5.lynkco.com/app-h5/dist/web/pages/exploration/article/index.html?id=<id>&isShare=<urlEncodedDeeplink>"}`
   - 返回 `{"code":"success","data":"<shareCode>"}`（若账号触发二次人机校验会返回 `share.need.validate.check` / `need.validate.check`）。
3. **上报分享完成（`type=99`）与文章分享计数**：
   - `POST https://app-api-gw-toc.lynkco.com/app/v1/task/reporting?type=99`（需 `token`）
     Body：`{"businessNo": "<articleId>", "eventData": {"firstClassification": "文章", "secondClassification": ""}}`
   - `POST https://app-api-gw-toc.lynkco.com/app/explore/home-page/article/countingservice/add?itemId=<articleId>&types=ShareCount`（Body `{}`）
4. **回传分享链接被浏览事件（完成“当日被浏览”条件）**：
   - `POST https://app-api-gw-toc.lynkco.com/app/v1/task/shareReporting?shareCode=<shareCode>`（访客侧触发，不传 `token`，使用 H5 `204644386` 签名）
   - Body：`{"businessNo": "<articleId>", "eventData": {"firstClassification": "文章", "secondClassification": ""}}`

### 5.4 探索内容、文章详情与自动评论接口（UAA `204644386`）

| 接口名称 | Method & Path (`https://app-api-gw-toc.lynkco.com`) | 参数 / 请求体说明 |
| --- | --- | --- |
| **探索首页流 v3（实测 200）** | `GET /app/explore/home-page/v3/list?pageNum=1&pageSize=10` | 公开可读，返回 `data.queryResult.items[]`（含 `id`, `title`, `authorId`, `coverImage`） |
| **文章分页拉取 v2（实测 200）** | `GET /app/explore/home-page/v2/page/pull?pageNo=1&pageSize=10` | 公开可读，返回 `data.list[]` |
| **文章详情（实测 200）** | `GET /app/explore/home-page/article/content/<id>?typeCode=content` | 返回 `data.data`（含 `authorId`, `coverUrl`, `videoCover`, `title`, `detail`） |
| **文章评论列表（实测 200）** | `GET /app/explore/home-page/comments/all/query?typeCode=content&relaCode=<id>&pageNo=1&pageSize=10&pageType=2` | 返回 `data.data[]` 与 `data.total` |
| **发表文章评论（已实机验证 200）** | `POST /app/explore/home-page/comment/create?displayParentId=0&isPublishLocation=false&logicalParentId=0&relaCode=<id>&relaTypeCode=content&pageType=2&additionalRelaCode=undefined` | 需 `token`；JSON Body 见下方示例（动态评论路由为 `/app/explore/point/comment/create`，`pageType=3`） |
| **删除评论（写操作）** | `DELETE /app/explore/home-page/v3/comment/delete?commentId=<cid>&typeCode=content` | 需 `token` |
| **文章点赞（写操作）** | `POST /app/explore/home-page/article/operation/agree?itemId=<id>&type=ThumbCount&isForward=true` | 需 `token`；Body `{}` |

**`comment/create` 请求体示例**（源自 `vendor.ed9b2629.js` `lynkco-reply` 组件）：
```json
{
  "content": "评论正文内容",
  "insideMessage": {
    "accountId": "<article.authorId>",
    "param": {
      "contentType": "文章",
      "contentTitle": "<评论正文前50字>",
      "baseContent": "<article.videoCover 或 coverUrl>",
      "baseType": 1
    }
  },
  "insideMessageJumpUrl": "pages/exploration/article/index.js?pageCode=LYNKCO_APP_1019&id=<articleId>"
}
```

### 5.5 领地伙伴到店扫码打卡接口（UAA `204644386`，源自 `page-publish-eval`，已实机验证通过）
对应日常任务 `taskId=11`（`+2能量体`）/ `taskId=1011`（`打卡领地伙伴`）（实机提交 `/app/evaluate/partner/clockIn` 后 `taskId=11` 状态立即更新为 `taskStatus=1` 已完成）：

| 步骤 / 接口 | Method & Path (`https://app-api-gw-toc.lynkco.com`) | 说明与关键字段 |
| --- | --- | --- |
| **1. 活动开启校验（实测 200）** | `GET /app/evaluate/partner/clockIn/rule/active` | 返回 `data: true` 表示打卡活动进行中（`/clockIn/rule` 返回规则图 URL） |
| **2. 门店列表（实测 200）** | `GET /app/explore/partner/list?pageNum=1&pageSize=10` | 返回 `data.items[]`（含 `hbId`, `hbName`, `longitude`, `latitude`, `city`, `province`） |
| **3. 门店详情（实测 200）** | `GET /app/explore/partner/detail?hbId=<hbId>` | 获取精确 `hbName`, `longitude`, `latitude`, `provinceCode`, `cityCode` |
| **4. 门店当日打卡资格校验（实测 200）** | `GET /app/evaluate/partner/clockIn/rule/check?hbId=<hbId>` | 需 `token`；返回 `data.available=true` 表示今日可打卡（超限报 `clockin.rule.dailyHbLimit.error` / `clockin.rule.dailyHbTimeLimit.error`） |
| **5. 打卡评分维度（实测 200）** | `GET /app/evaluate/partner/contact?contactCodeStatus=1` | 返回维度数组（例如 `商家评分`，提交时每项 `score = 星级 * 20`，满分 `100`） |
| **6. 提交领地伙伴打卡（已实机验证 200）** | `POST /app/evaluate/partner/clockIn` | 需 `token` + 风控头 `use_security: true`, `risk_type: 3`, `risk_request_info: <JSON>` |

- **二维码标准 URL（`scanType=5`）**：
  `https://h5.lynkco.com/app-h5/dist/web/pages/club/partners/publishEval/page-publish-eval.html?isSign=1&id=<hbId>&scanType=5`
- **`risk_request_info` 头结构**：
  `{"scanQRCheckInStoreID":"<hbId>","scanQRCheckInStoreName":"<URLEncoded(hbName)>","scanQRCheckInStoreQRURL":"<URLEncoded(qrUrl)>","scanQRCheckInStoreGPSLongitude":"<lon>","scanQRCheckInStoreGPSLatitude":"<lat>","scanQRCheckInTimeStamp":<ms>}`
- **提交 Body 结构**：
  `{"assessAttachmentDtos":[],"objId":"<hbId>","bizDesc":"<hbName>","content":"<评价文本>","dimensions":[{..., "score":100}],"latitude":"<lat>","longitude":"<lon>","city":"<city>","cityCode":"<cityCode>","province":"<province>","provinceCode":"<provinceCode>","cAmount":0}`
- **风控二次校验**：若返回 `code == "need.validate.check"`（含 `data.eventLinkId`），需完成极验滑块并将头部切换为 `risk_validate_info` + `challenge` + `certifyId` + `eventLinkId` 后重发 `POST /app/evaluate/partner/clockIn?challenge=<lotNumber>`。

### 5.6 领券中心与优惠券一键拉取接口（UAA `204644386`，源自 `vendor.ed9b2629.js`，已实机验证通过）
领券中心核心查询与领券接口统一使用 **`POST`** 方法（空 Body `{}`）；若误用 `GET`，网关业务层会直接返回 `code="fail"`（`"网络开小差，请稍后再试"`）。

| 接口名称 | Method & Path (`https://app-api-gw-toc.lynkco.com`) | 说明与关键字段 |
| --- | --- | --- |
| **弹窗广告检查（实测 200）** | `GET /app/coupon/showWindow?channelCode=<channel>` | 返回 `popupWindowType` |
| **领券分类列表（实测 200）** | `POST /app/coupon/type/list` | Body `{}`；返回 `data[]`（`id`, `categoryName`, `couponCount`） |
| **优惠券列表（实测 200）** | `POST /app/coupon/list` | Body `{}`；Query 见下方推荐/分类参数与分页游标 `nextCursor` |
| **优惠券详情** | `POST /app/coupon/detail?couponId=<id>&backgroundUrlVersion=2` | Body `{}`；返回券规则、门槛与实时余量 |
| **领取优惠券（已实机验证 200）** | `POST /app/coupon/receive?couponId=<id>&couponCode=<couponCode>` | 需 `token`；Body `{}`；成功返回 `code: "success"` |
| **商城商品单券直领** | `GET /app/order/coupon/fetch?couponCode=<code>&productId=<goodId>` | 需 `token`；商品详情页领券 |
| **用户已领卡券查询** | `GET /app/user/card/user/card/together` | 需 `token`；查询账户卡券夹详情 |

- **`/app/coupon/list` 分页与筛选参数**：
  - 热门推荐：`?sortType=3&flagOfRecommend=true&pageNo=<n>&pageSize=20&backgroundUrlVersion=2`
  - 分类列表：`?sortType=1&couponType=<typeId>&pageNo=<n>&pageSize=20&backgroundUrlVersion=2`
  - 游标翻页：当 `pageNo * 20 < data.total` 且返回了 `data.nextCursor` 时，下一页追加 `&nextCursor=<URLEncoded(nextCursor)>`。
- **`/app/coupon/list` 核心响应字段（`data.total`、`data.nextCursor`、`data.data[]`）**：
  - 基础字段：`id`（券 ID）、`couponCode`（领券编码，调用 `/app/coupon/receive` 必传）、`couponProductName` / `couponName`（名称）、`couponTypeName`（分类名，如 `发现车品`）、`showInterestsDesc`（面额/权益描述，如 `100元`）、`realReceFlag`（可领标志）。
  - 兑换类型：`couponGetType`（`1`=免费领取，`2`=积分兑换 `isCo`）、`integralNumber`（所需 Co 积分数量）。
  - 状态与按钮模型（传入登录 `token` 时下发）：
    - `couponStatusModel`：`flagOfAlreadyGet`（是否已领）、`flagOfGet`（是否允许领）、`countOfGet`（剩余可领数）。
    - `couponDisplayModel`：`buttonType`（`1`=可点击领取按钮）、`buttonEnabled`（`boolean`）、`buttonText`（如 `"立即领取"`）、`remainCount`。
- **免费券安全过滤与批量领取规则（防止误扣 Co 积分）**：
  - **严格跳过积分券**：凡 `couponGetType == 2` 或 `integralNumber > 0`，一律判定为 Co 积分兑换券并跳过。
  - **可领判定**：仅当 `couponGetType == 1 && integralNumber == 0 && !flagOfAlreadyGet` 且满足 `couponDisplayModel`（`buttonType == 1 && buttonEnabled == true`）或兜底条件（`flagOfGet && countOfGet > 0 && realReceFlag`）时，才调用 `POST /app/coupon/receive`。
  - **实机验证拒绝条件**：部分免费展示券存在车型、能量体等级或新老车主门槛，调用 `/app/coupon/receive` 会返回业务提示 `"抱歉，您不符合领取条件呢~"`（例如特定车型专属券/能量体专属福利券）；客户端与脚本在批量一键拉取时应将其归类为条件不符跳过，而不影响其余免费券继续领取（实机在 22 张在架券中成功领取 9 张免费券、自动跳过 7 张条件不符券与 1 张积分券）。

---

## 6. 车辆信息、实时车况与车联消息接口（GRIC）

> 全部需 GRIC v2.1 签名 + `AUTHORIZATION: <gric_jwt>`。除 `favorite-vehicles` 外，其余车辆维度的接口需携带加密 VIN 头（`X-VEHICLE-IDENTIFIER`, `X-VEHICLE-BRAND`, `X-VEHICLE-SERIES`, `X-TSP-PLATFORM`），并路由至车辆的 `tspHost`（默认 `https://gric-hf-api.geely.com`）。以下接口均已实测返回 `code="0"`。

### 6.1 绑定车辆列表
- **方法 / 路径**：`GET https://gric-api.geely.com/ms-vehicle-core/api/v1.0/vehicle/favorite-vehicles`
- **是否需要 VIN 头**：否
- **实测返回字段 (`data[]`)**：
  - 基础识别：`vin`、`plateNo`（车牌）、`engineNo`、`engineType`（如 `"ICE"`）、`pno18`、`ownerFlag`、`defaultCarFlag`、`defaultCarSetTime`、`relationState`
  - 车型与外观：`brandCode` (`"LYNKCO"`)、`modelCode`、`modelName`、`seriesCode` (`"BX11-B1"`)、`seriesName`、`secondCategoryName`、`itemName`、`colorCode`、`colorName`、`appearanceName`、`skuImg`
  - 路由配置：`tspHost` (`"https://gric-hf-api.geely.com"`)、`tspPlatform` (`2`)、`tspFramework` (`2`)、`aiHost`、`webHost`、`tenantId`、`userId`、`extAttrs`

### 6.2 车辆通信模组详情
- **方法 / 路径**：`GET <tspHost>/ms-vehicle-account/api/v1.0/vehicle-detail?os=1`
- **是否需要 VIN 头**：是
- **实测返回字段 (`data`)**：`vin`, `tboxId`, `iccid`, `imsi`, `msisdn`

### 6.3 实时车况最新状态（核心采集接口）
- **方法 / 路径**：`GET <tspHost>/ms-vehicle-status/api/v2.0/vehicle/status/latest?latest=&target=new`
- **是否需要 VIN 头**：是
- **实测返回字段 (`data`)**：
  - `updateTime`：车况上报毫秒时间戳
  - `runningStatus`：`fuelLevel`（剩余油量%）、`aveFuelConsumption`（平均油耗）、`avgSpeed`、`engineCoolantTemperature`（冷却液温度）、`engineOilPressureWarning`、`tripMeter1`、`tripMeter2`
  - `basic`：`distanceToEmpty`（续航里程 km）、`engineStatus`、`speed`、`journalLogState`、`position`（`latitude`, `longitude`, `posCanBeTrusted`, `carLocatorStatUploadEn`, `marsCoordinates`）
  - `additionalMaintenanceStatus`：`odometer`（总里程 km）、`voltage`（蓄电池电压 V）、`daysToService`、`distanceToService`、`washerFluidLevelStatus`、四轮胎压（`tyreStatusDriver`, `tyreStatusPassenger`, `tyreStatusDriverRear`, `tyreStatusPassengerRear`）及四轮胎压告警（`tyrePreWarning*`）
  - `drivingSafetyStatus`：四门开关（`doorOpenStatus*`）、四门锁（`doorLockStatus*`）、机盖（`engineHoodOpenStatus`）、后备箱（`trunkOpenStatus`, `trunkLockStatus`）、电子手刹（`electricParkBrakeStatus`）
  - `climateStatus`：`interiorTemp`、车窗位置（`winPosDriver`, `winPosPassenger`, `winPosDriverRear`, `winPosPassengerRear`）、天窗（`sunroofOpenStatus`, `sunroofPos`）、座椅加热（`drvHeatLv`, `passHeatLv`, `rlHeatLv`, `rrHeatLv`）、`preClimateActive`、`airCleanSts`
  - `temStatus`：`powerMode`

### 6.4 车辆支持能力集
- **方法 / 路径**：`GET <tspHost>/ms-vehicle-capability-set/api/app/v1/vehicle/capability/available`
- **是否需要 VIN 头**：是
- **实测返回**：返回该车型支持的全部能力开关与参数范围（如 `fuelTankCapacity=51`, `controlDoorLockSupported`, `carLocationSupported`, `electronicFenceSupported`, `flashHonkSupported`, `bleKey15Supported` 等）。

### 6.5 车联未读消息统计
- **方法 / 路径**：`GET <tspHost>/ms-app-message-center/api/v2.0/car/message/messageCount`
- **是否需要 VIN 头**：是
- **实测返回 (`data`)**：`alarmsUnreadTotal`（未读告警数）、`remindUnreadTotal`（未读提醒数）、`unreadTotal`（总未读数）。

### 6.6 车联消息分页列表
- **方法 / 路径**：`POST <tspHost>/ms-app-message-center/api/v2.0/car/message/list`
- **是否需要 VIN 头**：是
- **请求体（JSON）**：`{"pageNum": 1, "pageSize": 20, "msgType": 1}`（`msgType`: `1`=告警消息，`2`=提醒消息；对应 Java Bean `com.geely.snc.message.bean.req.MessageListReq`）
- **实测返回 (`data`)**：`{"list": [...], "pageNum": 1, "pageSize": 20, "pages": 0, "total": 0}`。

### 6.7 APP 心跳与状态同步（抓包记录）
- **方法 / 路径**：`POST https://gric-hf-api.geely.com/ms-app-online-center/api/v2.0/app/hb`
- **请求体（JSON）**：`{"deviceType": 1, "enableWakeUp": false, "hbType": 1, "ts": 0}`
- **抓包返回**：`data.rvsVehicleStatusTs`、`data.qrvsVehicleStatusTs`、`data.iotStatusList`、`data.remoteControlMsgList`。

### 6.8 OTA 设置查询（抓包记录）
- **方法 / 路径**：`GET https://gric-hf-api.geely.com/ms-ota-server/api/v1.0/ota/setting/query?vin=<vin>`
- **是否需要 VIN 头**：是

---

## 7. APK 反编译 / 抓包发现的未启用与扩展接口全量索引

以下接口提取自实机抓包日志（`captured_traffic.jsonl`）、DEX 反编译源码（`jadx_snc_all`、`jadxout`）以及 H5/Weex 前端包（`vendor.ed9b2629.js`、`cordova_index.js`、`user-task_index.js`、`sign_page.js`），当前未在 `lynkco_collect.py` 与 `lynkco-app` 中主动调用，供后续按需拓展：

### 7.1 抓包实测未纳入采集脚本的接口 (`captured_traffic.jsonl`)

#### A. UAA 网关与 APP 基础配置 (`https://app-api-gw-toc.lynkco.com` / `https://app-services.lynkco.com.cn`)
| 模块 | Method & URL | 抓包实测状态 |
| --- | --- | --- |
| **菜单与红点** | `GET https://app-api-gw-toc.lynkco.com/app/v2/menu/list` | `HTTP 200`, `code="success"` |
| **未读消息统计** | `POST https://app-api-gw-toc.lynkco.com/app/v2/menu/countUserUnReadMessage` | `HTTP 200`, `code="success"` |
| **商城未读消息** | `POST https://app-api-gw-toc.lynkco.com/app/mall/message/unread/count` | `HTTP 200`, `code="success"` |
| **售后红点提醒** | `POST https://app-services.lynkco.com.cn/app/svcMng/v1/consumerQueryService/redPointRemind` | `HTTP 200`, `code="success"` |
| **生日提醒** | `GET https://app-api-gw-toc.lynkco.com/app/member/service/birthday/reminder` | `HTTP 200`, `code="success"` |
| **APP 页面与灰白名单配置** | `GET https://app-api-gw-toc.lynkco.com/app/setUp/app/pages`<br>`POST https://app-api-gw-toc.lynkco.com/app/setUp/func/whiteList`<br>`POST https://app-api-gw-toc.lynkco.com/app/setUp/ui/gray` | `HTTP 200`, `code="success"` |
| **域名白名单 / 路由迁移** | `POST https://app-api-gw-toc.lynkco.com/app/api/domain/whitelist/enableList`<br>`GET https://app-api-gw-toc.lynkco.com/app/mock/domainMigrationManager`<br>`GET https://app-api-gw-toc.lynkco.com/app/mock/harmony/weex/route/map` | `HTTP 200` |
| **白名单规则命中检查** | `POST https://app-api-gw-toc.lynkco.com/app/api/userwhite/isHitQuery`（如 `{"ruleCode":"APPXSMS"}`） | `HTTP 200`, `code="success"`（原生 `203760416`） |
| **云端凭证与关系签名** | `GET https://app-api-gw-toc.lynkco.com/app/v1/cloud/credential`<br>`GET https://app-api-gw-toc.lynkco.com/app/user/relation/sig` | `HTTP 200`, `code="success"` |
| **页面配置与板块版本** | `GET https://app-services.lynkco.com.cn/app/page/detail`<br>`GET https://app-api-gw-toc.lynkco.com/app/sector/v1/detail`<br>`GET https://app-api-gw-toc.lynkco.com/app/sector/v1/version/switch` | `HTTP 200`, `code="success"` |
| **车辆展示与 3D 渲染资源** | `GET https://app-services.lynkco.com.cn/app/car/ui/config`<br>`GET https://app-services.lynkco.com.cn/app/car/3d/render/target`<br>`GET https://app-services.lynkco.com.cn/app/car/getCarMedia/byColor`<br>`GET https://app-services.lynkco.com.cn/app/car/accessories/display` | `HTTP 200`, `code="success"` |
| **探索广场、圈子与附近活动** | `POST https://app-api-gw-toc.lynkco.com/app/explore/home-page/square/index2`<br>`GET https://app-api-gw-toc.lynkco.com/app/explore/home-page/v3/info`<br>`GET https://app-api-gw-toc.lynkco.com/app/explore/home-page/v3/mode/get`<br>`POST https://app-api-gw-toc.lynkco.com/app/explore/home-page/v3/operation/info`<br>`POST https://app-api-gw-toc.lynkco.com/app/explore/home-page/v3/upgrade/get`<br>`GET https://app-api-gw-toc.lynkco.com/app/explore/territory/coke/list`<br>`GET https://app-api-gw-toc.lynkco.com/app/activity/nearby/list/v1`<br>`GET https://app-api-gw-toc.lynkco.com/app/nearBy/v1/config/banner/get` | `HTTP 200` |
| **经销商、协议与问卷调研** | `POST https://app-api-gw-toc.lynkco.com/app/order/dealer/list/v1`（需 `cityCode`）<br>`POST https://app-services.lynkco.com.cn/auth/agreement/getListByCodes`<br>`GET https://app-services.lynkco.com.cn/auth/oauth2/v4/code`<br>`POST https://app-services.lynkco.com.cn/app/cem/v1/shortLink`<br>`POST https://app-services.lynkco.com.cn/app/cem/v1/survey/info`<br>`GET https://app-services.lynkco.com.cn/app/investigation/questionnaire/reminder` | `HTTP 200` |

#### B. GRIC 车联抓包接口（`gric-api.geely.com` / `gric-hf-api.geely.com`）
| Method & URL | 抓包状态 | 说明 |
| --- | --- | --- |
| `POST https://gric-api.geely.com/ms-app-message-center/api/v1.0/device/upload` | `HTTP 200`, `code="0"` | 上传设备推送与客户端信息 |
| `POST https://gric-api.geely.com/ms-vehicle-core/api/v1.0/vehicle/set-default-vehicle` | `HTTP 200`, `code="0"` | 切换当前默认车辆 |
| `POST https://gric-hf-api.geely.com/ms-ai-cloud/api/v1.0/menu/list` | `HTTP 200`, `code="0"` | 车控/AI 云菜单配置 |
| `POST https://gric-hf-api.geely.com/ms-mno-service/api/v1.0/ban/ma/flow/widgets` | `HTTP 200`, `code="0"` | 车联网流量套餐组件状态 |

### 7.2 GRIC 车联网、远控、数字钥匙与智能助理接口 (`jadx_snc_all` Retrofit)

> 以下接口均声明于 `out/work/jadx_snc_all` 与 `out/work/jadxout` 的 Retrofit 接口中，实际调用走 GRIC v2.1 签名 + 车辆网关 `tspHost`：

#### 7.2.1 远控、空调/座舱香氛/冰箱、电子围栏与哨兵
- **远控与车辆设置 (`VehicleAPI`, `EnvApi`, `IVehControlAPI`)**：
  - `POST /ms-remote-control/api/v1.0/remoteControl/control`（车辆远程控制指令下发：开关锁、寻车、启动/空调等）
  - `GET /ms-remote-control/api/v1.0/remoteControl/queryProcessResult`（轮询远控指令执行结果）
  - `POST /ms-remote-control/api/v1.0/remoteControl/aiClimate`、`GET /ms-remote-control/api/v1.0/remoteControl/queryAiClimate`
  - `GET /ms-app-bff/api/v1.0/climate/getScheduleList`（定时空调日程）
  - `GET /ms-app-bff/api/v1.0/remoteControl/getSmartTemp`、`POST /ms-remote-control/api/v1.0/remoteControl/setSmartTemp`
  - `GET /ms-remote-control/api/v1.0/remoteControl/temperature/get/pattern`、`POST .../save/pattern`、`POST .../del/pattern`（温控预设模式）
  - `GET /ms-remote-control/api/v1.0/remoteControl/getOxygenSupply`、`POST .../setOxygenSupply`（座舱供氧模式）
  - `GET /ms-app-bff/api/v1.0/remoteControl/queryVehicleFragrance`（车载香氛）
  - `GET /ms-app-bff/api/v1.0/remoteControl/queryFreezerData`、`GET /ms-app-bff/api/v1.0/remoteControl/queryFridgeData`（车载冰箱/冷冻状态）
  - `POST /ms-tsp-user-setting/api/v1.0/userVeh/setting/query`、`POST /ms-tsp-user-setting/api/v1.0/userVeh/setting/save`（车辆个性化设置）
  - `POST /ms-vehicle-core/api/v1.0/vehicle/set-nick-name`、`POST /ms-vehicle-core/api/v1.0/vehicle/set-plate-number`、`GET /ms-vehicle-core/api/v1.0/vehicle/enterprise-vehicles`、`POST /ms-vehicle-extend/api/v1.0/car-audit-info/delete-audit-records`
  - `POST /ms-vehicle-trail/api/v1.0/journalLog/onOff`（行程日志开关）
  - `GET /snc-remote-config/api/v1.0/remote/config/getUnlockStatus`、`POST .../setUnlockStatus`
- **定位、发送位置到车、电子围栏与哨兵 (`ILocationApi`)**：
  - `GET /ms-app-bff/api/1.0/permissions`（位置/车联权限）
  - `POST /map-service/api/v2.0/location-share/send2car`、`POST /ms-lbs-service/api/v2.0/sendToCar`（发送 POI 到车机导航）
  - `POST /ms-vehicle-defence/api/v1.0/fence/page`、`POST .../fence/create`、`POST .../fence/update`、`GET .../fence/enable`、`GET .../fence/delete`（电子围栏管理）
  - `POST /ms-vehicle-guard/api/v1.0/sentinel/queryPhotoList`、`GET /sentinel-monitoring-service/api/v2.0/pic/list`、`POST /sentinel-monitoring-service/api/v2.0/pic/enhancePic`（哨兵模式抓拍与增强图）
- **消息中心 (`MessageAPI`)**：
  - `POST /ms-app-message-center/api/v1.0/car/message/list/indexMessage`、`POST .../car/message/batch/setRead`、`POST /ms-app-message-center/api/v2.0/car/message/del`

#### 7.2.2 充电管理与出行规划 (`IEnergyApi`)
- **SOC 与充电控制**：
  - `GET /ms-charge-manage/api/v1.0/charge/getLatestSoc`、`GET /ms-charge-manage/api/v1.0/charge/getLatestDischargeSoc`
  - `POST /ms-charge-manage/api/v1.0/charge/control`（启停充电）、`POST /ms-ai-cloud/api/v1.0/trough/charge`（谷电充电）
  - `POST /ms-charge-manage/api/v1.0/charge/record/query`（充电记录查询）
- **预约充电与出行计划**：
  - `GET /ms-charge-manage/api/v2.0/charge/getBookingCharge`、`POST .../setBookingCharge`
  - `GET /ms-charge-manage/api/v1.0/charge/getChargingPlanNew?bizType=1|2|6`、`GET .../getOnceChargingPlan`、`POST .../setChargingPlan`
  - `GET /ms-charge-manage/api/v1.0/charge/getLatestTravelPlanNew`、`POST /ms-charge-manage/api/v1.0/charge/setTravelPlan`、`POST /ms-charge-manage/api/v2.0/charge/getTravelPlan`、`POST /ms-charge-manage/api/v2.0/charge/setTravelPlan`

#### 7.2.3 数字钥匙中心（BLE / NFC / CCC / ICCE / ICCOA / 实体遥控 / 交通卡）
- **蓝牙数字钥匙 (`GlPriKeyHttpApiService`, `IGLBaseHttpApiService`, `IVehControlAPI`)**：
  - v1.5 BLE Key：`/ms-tsp-bks-geely/api/v1.5/digital-key-center/{active-blu-key, auth-blu-key, create-blu-key, create-share-key, key-info, key-list, loop-active-status, reset-blu-key, update-blu-key}`（均为 `POST`）
  - v1.0 / v2.0 DKBS 密钥与标定：`/ms-tsp-dkbs-geely/api/v1.0/app/digital-key-center/{create-owner-blu-key, auth-blu-key, create-share-key, share-key, key-info, key-list, key-status, loop-key-status, sync-key-list, remove-one-key, repush-key-to-vehicle, get-bind-user-list, key-linked-share-account, phonecoef, get-calibration-gears, set-calibration-gear, reset-calibration-gears, set-switch-of-approach-unlock, set-switch-of-walk-away-lock}`、`/ms-tsp-dkbs-geely/api/v1.0/app/calibration-info/lynkco-custom-calibration-info`、`/ms-tsp-dkbs-geely/api/v1.0/app/certificatecenter/create-app-certificate`、`/ms-tsp-dkbs-geely/api/v2.0/app/digital-key-center/{key-list, sync-key-list}`
- **CCC 车联数字钥匙 (`GlCCCKeyHttpApiService`, `IVehControlAPI`)**：
  - `POST /ms-tsp-dkbs-geely/api/v1.0/app/digital-key-center/{bind-ccc-id, unbind-ccc-id, pairing-code, loop-ccc-report-status, get-remaining-slot-quantity, destroy-ccc-key, unpair-ccc-key, ccc-set-switch-of-approach-unlock, ccc-set-switch-of-walk-away-lock}`
  - `POST /ms-tsp-dkbs-geely/api/v2.0/app/digital-key-center/get-ccc-key-list`
- **NFC / 手表 / 实体 FOB 钥匙 (`GlNFCKeyHttpApiService`, `GlWatchKeyHttpApiService`, `GLFobKeyManagerHttpApiService`)**：
  - NFC：`POST /ms-tsp-dkbs-geely/api/v1.0/app/digital-key-center/{create-owner-nfc-key, unlock-owner-nfc-key, write-owner-nfc-key}`
  - FOB：`POST /ms-tsp-dkbs-geely/api/v1.0/app/digital-key-center/{create-owner-fob-key, activate-owner-fob-key}`
- **ICCE / ICCOA 车机互联钥匙 (`GLICCEKeyManagerHttpApiService`, `GlIccoaHttpApiService`)**：
  - ICCE：`POST /ms-tsp-dkbs-geely/api/v1.0/app/icce-key/{check-device, create-owner-icce-key, create-share-icce-key, loop-icce-key-status, push-key, remove, upload-calibration-data}`
  - ICCOA：`POST /ms-tsp-dkbs-geely/api/v1.0/iccoa-key/{can-create-share-key, key-session-id, loop-iccoa-status, remove-iccoa-key, share-owner-session-id}`、`POST /ms-tsp-dkbs-geely/api/v1.0/app/digital-key-center/repush-key-to-vehicle-forced`
- **数字钥匙交通卡 (`GLTrafficKeyManagerHttpApiService`)**：
  - `POST /ms-tsp-dkbs-geely/api/v1.0/app/traffic-card/{traffic-card-list, get-card-status, get-partner-token, get-purchase-authority, key-bind, set-default-cardface, delete}`

#### 7.2.4 车辆共享与亲友授权 (`IGLCarShareHttpApiService`)
- `GET /ms-tsp-user-vehicle/api/v1.0/vehicle-shares/{check-share, details, services, share-keys, owner/share-list, owner/share-histories, share/accept-list, share/accept-histories, share/social-sharing-info}`
- `POST /ms-tsp-user-vehicle/api/v1.0/vehicle-shares/{owner/share, owner/delete, update-auth, share-status, share/accept, share/reject, share/delete, share/upload-base64, cancel, force-cancel, finish, force-finish}`
- 旧版/简路径（`HttpService.java`）：`GET car-sharing-info`、`GET vehicle-sharing-list`

#### 7.2.5 智能助理与用车引导 (`IAgentApi`, `VehicleAPI`)
- `GET /think/app/prepcar/message/{read, switch}`、`POST /think/app/prepcar/message/{ack, cancel, suppress}`
- `GET /think/app/v3/{car/function/push, chat/history/page, first/guidance, seriesConfig}`
- `POST /think/app/v3/{amr, enable/card, usage/guide/detail}`
- `POST /ms-ai-cloud/api/v1.0/material/query`

#### 7.2.6 账号关联、亲情号、CSP 与证书/文件上传
- **用户/亲情号/扫码登录**：`GET/POST /ms-user-auth/api/v1.0/account/affection`、`POST .../affection/unbind`、`GET /ms-user-auth/api/v1.0/auth/cloud/temp/code`、`POST /ms-user-auth/api/v1.0/auth/scanLogin`、`POST /ms-midground-user/api/v1.0/user/auth/{hfScanLogin, cancel/login}`、`GET /ms-user-manager/api/v1.0/user/get/user/info`
- **CSP 账号联动 (`CspApi`)**：`POST /ms-user-auth/api/v1.0/csp/{relation, user}`、`PUT /ms-user-auth/api/v1.0/csp/resetPassword`、`GET /ms-user-auth/api/v1.0/csp/verification/{mobilePhone, mobilePhone/cspmobile}`
- **安全会话、PKI 与维保上传 (`bllint`, `StructuredApi`, `UpdateApi`, `BaseUCApi`)**：
  - `POST /auth-center/account/session`、`POST/PUT/DELETE /auth/account/session/secure`、`POST /auth/cert/{file, info}`、`POST /auth/lid/token`、`POST /dk-pki/api/v1/cert/client`、`GET /device-platform/user/vehicle/secure`、`GET /geelyTCAccess/tcservices/capability/{vin}`、`POST /config/third/getDkEntry`
  - `POST /file-service/api/v5/file/path/apply`、`POST file-service/api/v2/file/multipart/complete`、`POST /maintenance-testing-service/app/v1/file/{preUpload, upload}`、`POST /api/member/app/updateDeviceIds`、`GET api/member/app/getAppMemberDetail`、`POST message/countUnread`、`POST oauth2/refresh_token`、`POST /app/user/{login, relation/cancel}`

### 7.3 UAA / H5 / 社区 / 会员 / 活动 / 购车商城扩展接口 (`vendor` & `cordova` JS)

> 以下路径定义提取自 `vendor.ed9b2629.js`、`cordova_index.js`、`user-task_index.js`、`sign_page.js` 等 H5 包（默认挂载于 `https://app-api-gw-toc.lynkco.com` 或 `https://app-services.lynkco.com.cn`，使用 H5 `204644386` 签名）：

- **会员勋章、能量等级礼包与签到配置**：
  - 勋章体系：`/app/member/service/{medalList, member/levels, myMedal, medal/receive, medal/upgrade}`、`/app/member/v1/medal/{wear, wear/cancel}`、`/app/member/v1/myMedal`、`/app/member/v1/myMedal/{detail, list, aftersale/records}`、`/app/member/v1/otherMedal`
  - 能量等级特权包：`/app/user/privilegePackage/{energyGradeInfo, getPrivilegeByEnergyLevel, getPrivilegeDetail, getPrivilegeResult, receivePrivilege, recordList}`
  - 能量流水与规则：`/app/energy/flow/account`、`/up/api/v1/user/sign/acknowledgeRule`、`/up/api/v1/userReward/getPage`、`/app/goodCommentGuide/isShow`
- **探索社区、圈子/领地、研究院、百科与评论**：
  - 社区文章/广场/圈子（`/api/v1/biz/*`）：`/api/v1/biz/{comment, comment/commentsForArticle, comment/like/, member/members, member/refine/members, member/refine/members/zones, member/plants/recommend/five, member/plants/recommend/paging, member/top, member/cancelTop, member/remove, notice/notice, square/articles, square/myZone, square/type, statistic, tab/list, zone/checkName, zone/save, zone/topic/recommend, zone/verifyQualification}`、`/api/v1/green-net/content`
  - 探索流与话题（`/app/explore/*`）：`/app/explore/home-page/{article, dynamic, ld/article, square/follow, query/dynamics, query/dtgc/dynamics, topic/content, config/banner/get, config/pccid/get, config/shortcut/get, config/topic/get, api/ad/pop/up, comments/operation/agree, v3/login, v3/not/login, v1/distribution/monitors/deliveries}`
  - 动态/积分广场：`/app/explore/point/{activity, mix, comments/all/query, comment/create, dynamic/operation/agree}`
  - 领地与百科：`/app/explore/territory/{info, hot/list, user/car/owner, user/status, query/dynamics, query/hot/dynamics, query/top/dynamics}`、`/app/explore/wiki/query/hot/dynamics`、`/app/territory/help/{article/type, contact, page/pull}`、`/app/topic/together/{hot, list}`
  - 领克研究院 / 精选 / 图集：`/app/explore/institute/{image/list, institute/list/get, institute/list/recommend, institute/material/get, institute/topics/get}`、`/app/album/{detail, material/detail, material/list, topic/detail}`、`/app/ld/home/page/{refine/five, refinePaging}`
  - 领地伙伴榜单与商家端：`/app/explore/partner/{type, top/list, collection/, feedBack/create, feedBack/dict, getPlaftFormHonors, raking/getCityList, raking/getList, raking/getPartnerType}`、`/app/evaluate/partner/{hot/evaluate/list, init/verify}`、`/app/evaluate/feedback/getCollectInformation`、`/app/explore/partnerManager/{myHbList, getHbDetail, baseInfoUpdate, discountList, discountUpdate, productList, productDetail, productOperate, productUpdate, switchHbBusinessStatus, switchMyHb, beginGuide, endGuide, judgeGuide}`、`/app/hb/message/{countUserUnReadMessage, queryMessageByPage, queryMessageModuleData}`
- **关注关系与举报道具**：`/app/user/relation/{add, check/both/focus, focus/list/search}`、`/app/relation/getInviteDetail`、`/app/report/v1/sendReport`
- **活动报名、出行卡、创作者中心与试驾预约**：
  - 活动与出行卡：`/app/activity/{findActivityList, findActivityListNew, findActivityDetail, getActivityById, myActivityList, listPage, index/activity/all, index/activitySetAll, index/activityType, index/activityImagePage, operation/signUp, operation/wantGo, formTemplate, getAssessDimensions, sendAssess, evaluationDetails, evaluationVerify, v1/clockIn, clockInValid, rc/bind, rc/queryBind, tripCard/query, tripCard/receive, tripCard/consume, tripCard/cancel, tripCard/owner/plaintext}`
  - 创作者中心与达人投稿：`/app/api/activity/creationCenter/{activityList, myActivityList, myActivityStatistics, bannerList, carSeriesList, detail, enrollList, rewardList, submit, update, submitAddress, submitAppeal, appealInfoV2, checkEnrollUrlRepeat, userCheck, platform/list, talent/carModel/list, talent/category/list, talent/platform/list, talent/type/list, talent/submit, talent/submit/check}`、`/app/api/list/activity/{info, lottery}`、`/app/api/praise/activity/{camp/list, platform/options, white}`
  - 付费活动订单与权益：`/app/api/activity/pay/equity/{detail, join, lead/city/list, lead/dealer/list}`、`/app/api/activity/pay/equityOrder/{addOrUpdateGoodsInfo, applyRefund, withdrawRefund, getCount, getDetail, getPage, queryPayResult, repay}`
  - 试驾预约与试驾报告：`/app/v1/reserveDrive/{category/list, pageConfig/get, pageConfig/preload, privacy/get}`、`/app/drive/agreement/{v1/queryAgreement, signAgreement, uploadCertificate}`、`/app/drive/evaluate/{dimensions, getAssessByBizDescNumber, sendAssess}`、`/app/driveRecordPalace/getAllPalace`、`/app/miniProgramDriveRecord/{addReserveRecord, getDriveLotteryActivity, getDriveRecordConfig, getDriveRecordDetail, getDriveRecords, getDriveRecordsPage, getDriveReport, getLotteryActivityList, getSalesConsultantMsg, getShareDriveReport, getShareOrderId, send}`、`/app/dr/{dealers, dealers/v2}`、`/app/travel/api/{airTicketOrder/list, hotelOrder/list}`
- **购车商城 (`vmall` v3/v4)、整车订单、大定/尾款支付与售后维保**：
  - 首页、选配、车型库：`/app/vmall/{pageV4, pageV4/new, point/page, point/config/carSeriesCompare, orderFreeRightTransferName}`、`/app/vmall/v3/item/{agreement/info, assess/list, equity/transparent/info, homePage/info, sku/advancedSku/info, sku/package/info, sku/package/list, sku/package/list/preview, vehicle/info, vehicle/list, vehicle/preview/list, vehicleCategory/list, vehicleCategory/configParam/info, vehicleCategory/deliverTime/info, vehicleCategory/paramsContrast/info, vehicleCategory/sku/info, wishOrder/create, wishOrder/info}`
  - v4 商品与导航：`/app/vmall/v4/item/{category/info, category/preview, deliverDesc/info, sku/info, sku/preview}`、`/app/vmall/v4/order/{activityPoint/query, info, switch/isOpen}`、`/app/vmall/v4/page/tab/{all, queryBySeriesCode}`、`/app/car/load/mall/home/page`、`/app/ep/mall/vehicle/display/whitelist`、`/app/ep/mask/mall/vehicle`、`/app/entrance/vehicle/getDescriptionList`、`/app/product/{payway/list, product/series}`
  - 订单、合同与交付跟踪：`/app/vmall/v3/order/{list, info, create, delete, cancel/update, confirm/update, hesitate/update, item/update, contract/info, tempContract/info, deliverDealer/update, deliverDesc/info, deliverTimeRule/info, dealer/deliver/list, dealer/sales/list, coupon/receive/info, authentication/check, bigDepositTime/info, carOwner/info, carOwner/sms, carOwner/sms/check, carOwner/update, checkSms, ddj/activity, ddj/detail, email/codes/send, email/codes/verify, letter/info, orderResource/info, preview/accounts/validate, prospectiveOwners/update, qrCode/info, serviceMall/info, vehicle/category/info, vehicle/equity/info, wishOrder/create, aftermarket/list, aftermarket/info, aftermarket/delete, refund/create, refund/cancel/update, refundBank/update}`
  - 支付中心：`/app/vmall/v3/pay/balance/{channel/list, confirm, create, detail/list, status, switch/way}`、`/app/vmall/v3/pay/bigDeposit/{info, zeroPay/create, zeroPay/cancel}`、`/app/vmall/v3/pay/center/{check, channel/check}`、`/app/vmall/v3/pay/company/balance/create`
  - 交车透明化与外部订单：`/api/orderTransparency/{card/save, detail, task/detail}`、`/api/out/app/{order, order/}`、`/api/out/confirmDelivery/`、`/api/out/order/pay`
  - 通用订单、维保与售后：`/app/order/{list, confirm/info, dealer/list, delivery/address/city, delivery/address/province, distributor/list, distributor/cloud/list, ddj/stopWaiting, financeSkip, order/equityInfo, sendSms, vehicle/consultant/info, vehicle/my/contracts, vehicle/my/contractUrl}`、`/app/car/afterSale/vehicleFile`、`/app/svc/dealer/getServiceDealerList/post/v1`、`/app/svc/secondHandVehicle/getDealerChannel`、`/app/v1/app-appoint/service/time`
- **H5 认证、隐私协议、OCR、OSS 上传与杂项配置**：
  - 认证/微信/第三方登录：`/auth/mall/h5/login`、`/auth/login/get/refresh/token`、`/auth/login/thirdParty/login`（及 `/auth/login/thirdparty/login`）、`/auth/user/{check/name, getUserAgreementDetail, uploadAgreement}`、`/app/wxSetUp/{getTicket, v2/getTicket}`
  - 隐私与个人信息：`/app/privacy/{add, v2/add, v2/loginCheck, v2/visitorCheck}`、`/app/personality/config/{query, set}`、`/app/setUp/{address/list, pop/window, update/user, user/self/info, publicServer/identifyOcr, publicServer/driveLicenceOcr}`
  - 杂项配置与埋点：`/app/v1/oss/security/token`、`/app/home/search/param`、`/app/rule/list`、`/app/shoping_guide`、`/app/survey/config`、`/app/vmallSurveyConfig`、`/app/newest/info`、`/app/point/position/api/app/page-config`、`/app/information/collect/copywriting`、`/app/introduction/series/nine`、`/app/Business/ground/time`、`/order/common/buried/log`

### 7.4 周边独立业务域名接口（抓包观测）

| 域名 | Method & Path | 抓包状态 | 用途说明 |
| --- | --- | --- | --- |
| `vmall-api-gw-toc.lynkco.com` | `GET /api/orderTransparency/list`<br>`GET /app/vmall/v4/event/tracking/carOwner/properties`<br>`GET /app/vmall/v4/item/wishOrder/list` | `HTTP 200`, `code="success"` | 购车交车透明度、车主埋点属性、心愿单 |
| `iov-service.lynkco.com` | `GET /api/v1/config/data`<br>`GET /api/v1/car/relationship/inconformity/show/window`<br>`POST /api/v1/needOta/modelCode` | `HTTP 200`, `code="success"` | 车联网配置下发、人车关系不一致弹窗、OTA 车型校验 |
| `api-recharge.geely.com` | `GET /gep/v1/common/queryAppInfo` | `HTTP 200`, `code="0"` | 吉利补能/充电服务应用信息 |
| `mktcs.lynkco.com` | `GET /api/survey/surveys/init-access-code/lynkco_cem/<id>`<br>`POST /api/survey/surveys/union-start` | `HTTP 200`, `code=200` | 营销与客户满意度 CEM 调研入口 |
| `dfr.geely.com` | `POST /g2/api/v1/client_report` | `HTTP 200`, `code="0"` | 客户端安全/运行状态上报 |

---

## 8. 自动化采集脚本使用指南 (`lynkco_collect.py`)

脚本路径：[lynkco_collect.py](./lynkco_collect.py)

### 8.1 依赖环境
- Python 3.10+（推荐 3.12）
- 第三方库：`cryptography`（用于 GRIC VIN AES-128-CBC 加密）、`requests`（推荐，提供连接池；未安装时自动回退至标准库 `urllib`）

### 8.2 常用命令行参数

| 参数 | 说明 |
| --- | --- |
| `--adb-sync` | 从已 root 且处于登录状态的设备读取 `c_*_app_vars.xml` 与 `mmkv/MOD_LOGIN`、`ONE_SDK_NETWORK`、`swx_user_data`，同步 UAA/GRIC 会话到本地 |
| `--adb-target <host:port>` | 指定无线 ADB 设备地址（例如 `192.168.1.100:5555`） |
| `--token <bearer...>` | 手动导入 UAA `token` |
| `--refresh-token <bearer...>` | 手动导入 UAA `refreshToken`（支持自动续期） |
| `--login <mobile>` | 交互式手机号登录（读取极验 v4 配置并接收前端滑块校验参数与短信验证码） |
| `--session <path>` | 指定会话保存路径（默认 `.lynkco_session.json`） |
| `--out-dir <dir>` | 指定采集文件保存目录（默认 `collected_data/`） |
| `--include-capabilities` | 在车辆采集结果中附带 `/vehicle/capability/available` 全量能力集 |
| `--do-sign` | 若当天 `signStatus == 0` 则执行一次 `/up/api/v1/user/sign/upgrade/secured` 签到（默认只读不签到） |
| `--list-tasks` | 查询并打印账号能量体 (`energy`) 与积分 (`point`) 任务列表及完成状态 |
| `--do-share` | 执行完整自动分享流程（`getShareCode` → `reporting?type=99` → `ShareCount` → `shareReporting` 浏览触发） |
| `--do-comment "<text>"` | 对推荐/指定文章自动发表一条评论（`/app/explore/home-page/comment/create`） |
| `--target-id <articleId>` | 指定 `--do-share` / `--do-comment` 使用的文章 ID（省略则自动取探索首篇推荐） |
| `--do-partner-clockin` | 自动查询可用领地伙伴并提交一次扫码打卡评价（`/app/evaluate/partner/clockIn`） |
| `--partner-id <hbId>` | 指定 `--do-partner-clockin` 使用的领地伙伴门店 `hbId`（省略则自动筛选可用门店） |
| `--list-coupons` | 扫描并列出领券中心全部在架优惠券（区分免费可领/已领/需积分） |
| `--pull-coupons` | 一键扫描领券中心并自动领取全部符合条件的免费优惠券（自动跳过消耗积分的券） |
| `--loop` / `--interval <sec>` | 开启定时循环采集（默认每 300 秒执行一次） |
| `--json` | 仅向标准输出打印完整 JSON（适合管道集成） |
| `--debug` | 打印每个 HTTP 请求的状态码与网关业务码 |
| `--selftest` | 离线自检 AES VIN 加密、GRIC v2.1 签名、UAA H5/原生 (`203760416`)、`SIGN_IN` 动态签名与任务/优惠券判定逻辑 |

### 8.3 输出文件说明
- `collected_data/lynkco_latest.json`：最新一次完整结构化采集结果（用户、积分/能量、签到任务、绑定车辆及车况）。
- `collected_data/history/collect_<YYYYMMDD_HHMMSS>.json`：按时间戳保存的历史快照。
- `collected_data/lynkco_metrics.csv`：每次采集追加一行扁平化核心指标（`point_balance`, `growth`（能量体/成长值）, `point_income`（累计 Co 积分）, `sign_status`, `odometer_km`, `fuel_level_pct`, `dte_km`, `battery_voltage`, `latitude`, `longitude`, `unread_messages` 等，UTF-8 BOM 编码可直接用 Excel 打开）。

### 8.4 运行示例
```bash
# 1. 离线算法自检
python lynkco_collect.py --selftest

# 2. 首次从无线 ADB 设备同步登录态并采集一次（含能力集）
python lynkco_collect.py --adb-sync --adb-target 192.168.1.100:5555 --include-capabilities

# 3. 脱离 ADB 独立运行（自动检查并续期 token / 换取 GRIC JWT）
python lynkco_collect.py

# 4. 采集并自动执行每日签到（若今日未签到）
python lynkco_collect.py --do-sign

# 5. 查询账号任务清单并自动完成分享热爱 & 评论任务
python lynkco_collect.py --list-tasks
python lynkco_collect.py --do-share
python lynkco_collect.py --do-comment "领克设计质感在线，日常出行好伙伴！"
python lynkco_collect.py --do-partner-clockin
python lynkco_collect.py --list-coupons
python lynkco_collect.py --pull-coupons

# 6. 后台定时采集（每 5 分钟）
python lynkco_collect.py --loop --interval 300
```

---

## 9. Android 客户端实现 (`lynkco-app`) 与常见错误排错

### 9.1 客户端工程结构
独立 Android 工程位于 [`lynkco-app`](./lynkco-app)（包名 `com.lynkco.assistant`，Jetpack Compose + Material 3 + WorkManager）：

- [LynkCoCrypto.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/crypto/LynkCoCrypto.kt) & [GitHubSealedBox.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/crypto/GitHubSealedBox.kt)：UAA H5 (`204644386`)、UAA 原生 (`203760416`)、KeyVault 场景动态签名 (`X-Signature`)、登录密码 `AesCrypto`、GRIC v2.1 签名、VIN 加密与纯 JVM Libsodium `crypto_box_seal`（供直推 GitHub Actions Secrets）。
- [LynkCoApiClient.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/network/LynkCoApiClient.kt) & [GitHubSecretsClient.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/network/GitHubSecretsClient.kt)：登录、极验（含 `validateGeetestOnly`）、Token 自动刷新、OAuth2 换票、`/sign/upgrade/secured` 自动签到与旧版降级、`performAutoShare`、`performAutoComment`、`performPartnerClockIn`、`fetchAllCenterCoupons`、`pullAllFreeCoupons`、车况聚合采集，以及 GitHub Secrets 加密发布（含第三方推送渠道 Secret）、内置模板一键部署到仓库 (`deployTemplateFiles`)、`workflow_dispatch` 触发与最新运行状态查询。
- [Models.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/data/Models.kt) & [SessionStore.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/data/SessionStore.kt)：会话、任务、领券中心 (`CouponCenterItem` / `CouponPullSummary`)、GitHub 云同步与推送渠道 (`NotifyChannelType`) 配置，基于 Android Keystore (`AES/GCM/NoPadding`) 本地加密持久化。
- [MainViewModel.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/ui/MainViewModel.kt) & [MainActivity.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/MainActivity.kt)：状态编排、极验多场景分发（短信/密码登录/领地伙伴二验）、`scanCenterCoupons` / `pullAllFreeCoupons`、`saveGitHubConfig` / `deployGitHubTemplate` / `syncSessionToGitHub` / `triggerGitHubWorkflow` / `checkLatestGitHubRun` 与通知权限引导。
- [LoginScreen.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/ui/LoginScreen.kt) & [GeetestWebViewDialog.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/ui/GeetestWebViewDialog.kt)：密码/短信/Token 导入三模式登录与极验 v4 WebView (`JSInterface.gt4Notify`)。
- [DashboardScreen.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/ui/DashboardScreen.kt)：今日签到、资产总览、车况实时面板、月度补签日历、日常任务卡片（`自动分享热爱` / `自动发表评论` / `自动打卡领地伙伴`）、领券中心卡片（`CouponCenterCard`：扫描在架券 / 一键拉取免费券）与执行日志。
- [SettingsScreen.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/ui/SettingsScreen.kt)：顶部提供「GitHub 自动签到云同步」卡片（一键部署内置云端脚本到新仓库、配置第三方推送渠道并加密直推 Secrets、登录后自动同步、后台轮询云端结果弹本机通知、远程触发 Action）；下方支持逐项复制凭据及 `.lynkco_session.json`。
- [AutoSignWorker.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/worker/AutoSignWorker.kt) & [GitHubRunMonitorWorker.kt](./lynkco-app/app/src/main/java/com/lynkco/assistant/worker/GitHubRunMonitorWorker.kt)：`WorkManager` 每日定时本地自动签到与每 30 分钟轮询 GitHub Actions 执行结果弹出本机系统通知。
- [LynkCoCryptoTest.kt](./lynkco-app/app/src/test/java/com/lynkco/assistant/LynkCoCryptoTest.kt) & [GitHubSealedBoxTest.kt](./lynkco-app/app/src/test/java/com/lynkco/assistant/GitHubSealedBoxTest.kt)：离线单元测试，覆盖 VIN 加密、GRIC v2.1、UAA H5/原生 (`203760416`)、`KeyVault SIGN_IN`、会话 JSON 导出、`PyNaCl` 跨语言 `SealedBox` 及推送渠道 Secret 映射校验。
- **独立 GitHub Actions 云端自动运行模板**：内置于 [`lynkco-app/app/src/main/assets/github_template/`](./lynkco-app/app/src/main/assets/github_template/)，支持早晚双定时幂等签到/分享/打卡/免费领券、自动回写续期 Session、8 渠道推送（含 `ntfy`）及 Token 失效自动 Issue 告警/自愈关闭。

### 9.2 常见错误与排错对照表

| 现象 / 错误返回 | 常见原因 | 解决方法 |
| --- | --- | --- |
| `HTTP 403` + `{"raw":"Unauthorized Consumer"}` | 使用了 H5 Key `204644386` 请求仅限原生端的接口（如 `/app/signature/secret`、`/up/api/v1/user/sign/*`） | 切换为原生 Key `203760416` (`SWGeelyCode`) 并按 `2.1.1` 构造请求头与 `X-Signature` |
| `HTTP 403` + `X-Ca-Error-Message: Invalid Signature`（响应体为空） | OkHttp `String.toRequestBody()` 自动附带 `; charset=utf-8`，与待签串第 4 行 `application/json` 不一致；或 Query 未按 ASCII 排序 | 改用 `ByteArray.toRequestBody("application/json".toMediaType())`，并对 Query 参数按键名升序编码 |
| `code != "success"`，提示 `"品牌参数错误"` | `/auth/v1/security/config`、`/auth/v1/security/geeTestV4/validate` 或 `/auth/login/sliding/sendSms` 缺少 `tenantId` | 添加请求头 `tenantId: 569001643002` |
| 极验滑块弹窗提示 `"操作异常"` | WebView 使用了伪造本地 Origin/HTML 或注入不规范上下文 | 直接加载服务端下发的 `resourcePath?captchaId=...` 原始地址 |
| `code: "untrusted.device"` | 密码登录在新生成的 `deviceId` 上触发设备风控 | 按设计自动引导切换手机号短信验证码登录一次即可绑定会话 |
| `code: "user-crowded-out"` / `"user-login-invalid-expired"` | 同一账号在其他设备或官方 APP 重新登录后，旧端 `token` 与 `refreshToken` 被服务端顶掉 | 重新登录或从最新设备使用设置页/ADB 同步最新凭据 |
| `code: "40002"`（调用 `/sign/upgrade/secured` 时） | `SIGN_IN` 动态密钥已轮转 | 重新请求 `GET /app/signature/secret`（`X-Scene-Code: SIGN_IN`）并重算 `X-Signature` 后重试 |
| `code: "need.validate.check"` 或 `clockin.rule.dailyHbLimit.error` | 分享/领地伙伴打卡触发风控滑块或门店当日打卡名额已满 | 返回 `need.validate.check` 时完成极验后带 `risk_validate_info` 重试；名额受限则换另一家 `hbId` |
| `/app/coupon/*` 返回 `code: "fail"`（`"网络开小差，请稍后再试"`） | `/app/coupon/type/list`、`/list`、`/detail`、`/receive` 误使用了 `GET` 请求 | 统一改为 `POST` 并传入空 JSON 请求体 `{}` |
| `/app/coupon/receive` 返回 `"抱歉，您不符合领取条件呢~"` | 领券中心免费券带有特定车型、能量体等级或新老车主门槛 | 脚本与 Android 客户端已自动将其归类为条件不符跳过，不影响其余免费券领取 |
| `Failed to connect to /127.0.0.1:8888` | 手机系统残留抓包代理（`global_http_proxy`） | 关闭系统 Wi-Fi 代理，或执行 `adb shell settings put global http_proxy :0` 清理 |
