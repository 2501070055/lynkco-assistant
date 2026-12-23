#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
领克 APP 社区签到 / 补签 —— 轻量级 Python CLI

协议来源（均经实机抓包 + 逆向 + 联调校验通过）：
  - H5 查询渠道：AliCloud API Gateway HmacSHA256（X-Ca-Key=204644386）
  - 原生写入渠道：AliCloud API Gateway HmacSHA256（X-Ca-Key=203760416, SWGeelyCode, Content-MD5, RFC 1123 Date）
  - 安全签到防重放：GET /app/signature/secret (X-Scene-Code=SIGN_IN) + X-Signature (SHA-256)，遇 40002 自动轮转重试

凭据读取优先级：
  1) 命令行 --token（可配 --refresh-token）
  2) 环境变量 LYNKCO_SESSION（JSON）或 LYNKCO_TOKEN（可配 LYNKCO_REFRESH_TOKEN）
  3) 本地 .lynkco_session.json（与 lynkco_collect.py / lynkco_ql.py / Android 客户端互通，支持自动续期回写）
  4) 兼容旧版 .lynkco_token

常用用法：
    python lynkco_sign.py                        # 查状态 + 自动续期 + 原生安全签到
    python lynkco_sign.py --status               # 仅查今日状态与连续签到天数
    python lynkco_sign.py --calendar             # 查看本月签到日历与漏签日期
    python lynkco_sign.py --supplement 2026-12-10 # 消耗补签卡对指定日期补签
    python lynkco_sign.py --debug                # 打印签名串和完整响应
    python lynkco_sign.py --selftest             # 离线自检 H5/原生/KeyVault 签名实现
"""

from __future__ import annotations

import argparse
import base64
import calendar
import datetime as dt
import email.utils
import gzip
import hashlib
import hmac
import json
import os
import random
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path
from typing import Any

try:
    import requests as _requests
except Exception:
    _requests = None

# ---------------------------------------------------------------- 常量

HOST = "https://app-api-gw-toc.lynkco.com"
HOST_UAT = "https://app-api-gw-toc-uat.lynkco-test.com"
HOST_APP_SERVICES = "https://app-services.lynkco.com.cn"

# H5 渠道签名密钥
APP_KEY = "204644386"
APP_SECRET = b"QCl7udM3PB9cOIOwquwPglikFQnzJRsX"
SIG_METHOD = "HmacSHA256"

# 签名串里请求头的顺序 = JS 里 h 对象的插入序
SIGN_ORDER = [
    "X-Ca-Key",
    "X-Ca-Nonce",
    "X-Ca-Signature-Method",
    "X-Ca-Timestamp",
]
# X-Ca-Signature-Headers 的值（顺序与上面不同，保持与原版一致）
SIG_HEADERS_VALUE = "X-Ca-Key,X-Ca-Timestamp,X-Ca-Nonce,X-Ca-Signature-Method"

# 原生 APP 渠道签名密钥（/app/signature/secret 及 /up/api/v1/user/sign/* 写操作必需）
NATIVE_APP_KEY = "203760416"
NATIVE_APP_SECRET = b"e1msl9aqd101gfcjpo873hrs5jg752og"
NATIVE_APPCODE = "SWGeelyCode"
NATIVE_USER_AGENT = "ALIYUN-ANDROID-UA"
SIGN_IN_SCENE_CODE = "SIGN_IN"
SIGN_IN_SCENE_PARAMS = '{"path":"/sign/upgrade/secured"}'

# 接口路径
P_SIGN_STATUS = "/up/api/v1/user/sign/day/info"               # GET  今日签到状态
P_SIGN_DATE = "/up/api/v1/user/sign/sign/info"                # POST 月度签到日历
P_SIGN_SECRET = "/app/signature/secret"                       # GET  动态场景密钥（原生 203760416）
P_SIGN_V2 = "/up/api/v1/user/sign/upgrade/secured"            # POST 安全签到（原生 203760416 + X-Signature）
P_SIGN_V1 = "/up/api/v1/user/sign/upgrade"                    # POST 签到旧版兜底（原生 203760416）
P_SUPPLEMENT = "/up/api/v1/user/sign/supplementSign"          # POST 补签（原生 203760416）
P_365 = "/up/api/v1/user/sign/365DisplayInfo"                 # GET  365 展示信息
P_CONTINUE = "/up/api/v1/userReward/getContinueDaysAndSignCard"
P_TASK_LIST = "/up/api/v1/userReward/getTaskList"
P_TIP_CFG = "/up/api/v1/userSignTip/getTipConfig"

DEFAULT_SESSION_FILE = Path(__file__).resolve().parent / ".lynkco_session.json"
DEFAULT_TOKEN_FILE = Path(__file__).resolve().parent / ".lynkco_token"


# ---------------------------------------------------------------- 签名

def gen_nonce() -> str:
    """生成 UUID v4 随机串。"""
    out = []
    for ch in "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx":
        if ch in "xy":
            n = random.getrandbits(4) & 0xF
            out.append(format(n if ch == "x" else ((3 & n) | 8), "x"))
        else:
            out.append(ch)
    return "".join(out)


def _signed_query(url_path: str) -> str:
    """Query 参数按 key ASCII 升序拼接，值为空时仅保留 key。"""
    base = url_path.split("?")[0]
    if "?" not in url_path:
        return url_path

    parsed = urllib.parse.urlsplit(url_path)
    if not parsed.query:
        return base

    kv = urllib.parse.parse_qs(parsed.query, keep_blank_values=True)
    pairs: list[str] = []
    for k in sorted(kv):
        for v in kv[k]:
            pairs.append(f"{k}={v}" if v != "" else k)
    return f"{parsed.path}?{'&'.join(pairs)}" if pairs else parsed.path


def build_signature(
    method: str,
    url_path: str,
    content_type: str = "application/json",
    accept: str = "*/*",
    nonce: str | None = None,
    timestamp: str | None = None,
) -> tuple[dict[str, str], str]:
    """构建 UAA H5 渠道 (X-Ca-Key=204644386) AliCloud 网关签名。"""
    headers = {
        "X-Ca-Key": APP_KEY,
        "X-Ca-Nonce": nonce or gen_nonce(),
        "X-Ca-Signature-Method": SIG_METHOD,
        "X-Ca-Timestamp": timestamp or str(int(time.time() * 1000)),
    }

    parts = [method.upper(), accept, "", content_type, ""]
    for h in SIGN_ORDER:
        parts.append(f"{h}:{headers[h]}")
    parts.append(_signed_query(url_path))

    string_to_sign = "\n".join(parts)
    signature = base64.b64encode(
        hmac.new(APP_SECRET, string_to_sign.encode("utf-8"), hashlib.sha256).digest()
    ).decode("ascii")

    out = dict(headers)
    out["X-Ca-Signature-Headers"] = SIG_HEADERS_VALUE
    out["X-Ca-Signature"] = signature
    out["Content-Type"] = content_type
    out["Accept"] = accept
    return out, string_to_sign


def build_native_signature(
    method: str,
    url_path: str,
    token: str = "",
    body_bytes: bytes | None = None,
    nonce: str | None = None,
    timestamp: str | None = None,
    rfc1123_date: str | None = None,
) -> tuple[dict[str, str], str]:
    """构建原生 Android 渠道 (X-Ca-Key=203760416 / SWGeelyCode) AliCloud 网关签名。"""
    upper_method = method.upper()
    ts_ms = timestamp or str(int(time.time() * 1000))
    nc = nonce or str(uuid.uuid4())
    date_hdr = rfc1123_date or email.utils.formatdate(usegmt=True)
    accept = "application/json; charset=utf-8"

    if upper_method == "GET" or body_bytes is None:
        content_type = "application/x-www-form-urlencoded; charset=utf-8"
        content_md5 = ""
    else:
        content_type = "application/json; charset=utf-8"
        content_md5 = base64.b64encode(hashlib.md5(body_bytes).digest()).decode("ascii")

    signed_map: dict[str, str] = {
        "x-ca-appcode": NATIVE_APPCODE,
        "x-ca-key": NATIVE_APP_KEY,
        "x-ca-nonce": nc,
        "x-ca-timestamp": ts_ms,
    }
    if token:
        signed_map["token"] = token

    sig_keys = sorted(signed_map.keys())
    parts = [upper_method, accept, content_md5, content_type, date_hdr]
    for k in sig_keys:
        parts.append(f"{k}:{signed_map[k]}")
    parts.append(_signed_query(url_path))

    sts = "\n".join(parts)
    sig = base64.b64encode(
        hmac.new(NATIVE_APP_SECRET, sts.encode("utf-8"), hashlib.sha256).digest()
    ).decode("ascii")

    out: dict[str, str] = {
        "Accept": accept,
        "Content-Type": content_type,
        "Date": date_hdr,
        "Ca_version": "1",
        "User-Agent": NATIVE_USER_AGENT,
        "X-Ca-Appcode": NATIVE_APPCODE,
        "X-Ca-Key": NATIVE_APP_KEY,
        "X-Ca-Nonce": nc,
        "X-Ca-Timestamp": ts_ms,
        "X-Ca-Signature-Headers": ",".join(sig_keys),
        "X-Ca-Signature": sig,
    }
    if content_md5:
        out["Content-MD5"] = content_md5
    if token:
        out["token"] = token
    return out, sts


def build_scene_signature(
    scene_code: str,
    timestamp: str,
    nonce: str,
    scene_params: str,
    dynamic_secret: str,
) -> str:
    """构建 KeyVault 动态防重放场景签名 X-Signature (SHA-256 小写十六进制)。"""
    raw = f"{timestamp}|{nonce}|{scene_params}|{scene_code}|{dynamic_secret}"
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


# ---------------------------------------------------------------- HTTP 工具

def _http_json(
    method: str,
    url: str,
    headers: dict[str, str],
    body_bytes: bytes | None = None,
    timeout: int = 20,
    session_obj: Any = None,
) -> tuple[int, dict[str, Any]]:
    if session_obj is not None:
        resp = session_obj.request(method.upper(), url, headers=headers, data=body_bytes, timeout=timeout)
        try:
            data = resp.json()
            if not isinstance(data, dict):
                data = {"code": str(resp.status_code), "data": data}
        except Exception:
            data = {"code": str(resp.status_code), "message": resp.text[:500]}
        return resp.status_code, data

    req = urllib.request.Request(url, data=body_bytes, headers=headers, method=method.upper())
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            status = resp.status
            raw = resp.read()
            if resp.headers.get("Content-Encoding", "").lower() == "gzip":
                raw = gzip.decompress(raw)
            text = raw.decode("utf-8", errors="replace")
    except urllib.error.HTTPError as exc:
        status = exc.code
        text = exc.read().decode("utf-8", errors="replace")
    try:
        data = json.loads(text) if text.strip() else {}
        if not isinstance(data, dict):
            data = {"code": str(status), "data": data}
    except Exception:
        data = {"code": str(status), "message": text[:500]}
    return status, data


# ---------------------------------------------------------------- 客户端

class LynkCoClient:
    def __init__(
        self,
        token: str,
        host: str = HOST,
        debug: bool = False,
        refresh_token: str = "",
        device_id: str = "",
        auth_host: str = HOST_APP_SERVICES,
    ):
        self.token = token.strip()
        self.refresh_token_val = refresh_token.strip()
        self.device_id = device_id.strip() or uuid.uuid4().hex
        self.expire_at = 0
        self.refresh_expire_at = 0
        self.token_mutated = False
        self.host = host.rstrip("/")
        self.auth_host = auth_host.rstrip("/")
        self.debug = debug
        self.session = _requests.Session() if _requests is not None else None

    def request(
        self,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
        query: dict[str, Any] | None = None,
        extra_headers: dict[str, str] | None = None,
        host_override: str | None = None,
        include_token: bool = True,
    ) -> dict[str, Any]:
        url_path = path
        if query:
            url_path = f"{path}?{urllib.parse.urlencode(query)}"

        sig_headers, sts = build_signature(method, url_path)
        headers: dict[str, str] = {
            "User-Agent": (
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
            ),
            "Origin": "https://h5.lynkco.com",
            "Referer": "https://h5.lynkco.com/lynkco3-cordova/index.html",
        }
        headers.update(sig_headers)
        if include_token and self.token:
            headers["token"] = self.token
        if extra_headers:
            headers.update(extra_headers)

        raw_body = None
        if method.upper() != "GET":
            raw_body = json.dumps(body or {}, separators=(",", ":"), ensure_ascii=False).encode("utf-8")

        url = (host_override.rstrip("/") if host_override else self.host) + url_path
        if self.debug:
            print(f"\n--- [H5] {method} {url}")
            print(f"--- string_to_sign ---\n{sts}\n----------------------")

        status, data = _http_json(method, url, headers, raw_body, session_obj=self.session)
        if self.debug:
            print(f"--- HTTP {status} | body: {json.dumps(data, ensure_ascii=False)[:1200]}")
        return data

    def native_request(
        self,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
        extra_headers: dict[str, str] | None = None,
        include_token: bool = True,
        scene_code: str | None = None,
        scene_params: str = "",
        dynamic_secret: str | None = None,
    ) -> dict[str, Any]:
        ts_ms = str(int(time.time() * 1000))
        nonce = str(uuid.uuid4())
        tok = self.token if include_token else ""
        raw_body = None
        if method.upper() != "GET":
            raw_body = json.dumps(body if body is not None else {}, separators=(",", ":"), ensure_ascii=False).encode("utf-8")

        headers, sts = build_native_signature(
            method=method,
            url_path=path,
            token=tok,
            body_bytes=raw_body,
            nonce=nonce,
            timestamp=ts_ms,
        )
        if extra_headers:
            headers.update(extra_headers)
        if scene_code and dynamic_secret:
            headers["X-Signature"] = build_scene_signature(scene_code, ts_ms, nonce, scene_params, dynamic_secret)

        url = self.host + path
        if self.debug:
            print(f"\n--- [NATIVE] {method} {url}")
            print(f"--- string_to_sign ---\n{sts}\n----------------------")

        status, data = _http_json(method, url, headers, raw_body, session_obj=self.session)
        if self.debug:
            print(f"--- HTTP {status} | body: {json.dumps(data, ensure_ascii=False)[:1200]}")
        return data

    # ---------------- 续期与鉴权

    def refresh_access_token(self) -> bool:
        if not self.refresh_token_val:
            return False
        res = self.request(
            "GET",
            "/auth/login/refresh",
            query={"refreshToken": self.refresh_token_val, "deviceId": self.device_id},
            extra_headers={"OAUTH": "false", "x-requireToken": "false"},
            host_override=self.auth_host,
            include_token=False,
        )
        dto = (res.get("data") or {}).get("centerTokenDto") if isinstance(res.get("data"), dict) else None
        if res.get("code") == "success" and isinstance(dto, dict) and dto.get("token"):
            self.token = str(dto["token"])
            self.refresh_token_val = str(dto.get("refreshToken") or self.refresh_token_val)
            self.expire_at = int(dto.get("expireAt") or 0)
            self.refresh_expire_at = int(dto.get("refreshExpireAt") or 0)
            self.token_mutated = True
            return True
        return False

    def ensure_token(self) -> bool:
        if not self.token and self.refresh_token_val:
            return self.refresh_access_token()
        if not self.token:
            return False
        probe = self.request("GET", "/auth/user/info", host_override=self.auth_host)
        if probe.get("code") == "success":
            return True
        if self.refresh_access_token():
            probe2 = self.request("GET", "/auth/user/info", host_override=self.auth_host)
            return probe2.get("code") == "success"
        return False

    # ---------------- 业务接口

    def get_sign_status(self) -> dict[str, Any]:
        """今日是否已签。data.signStatus == 1 表示已签。"""
        return self.request("GET", P_SIGN_STATUS)

    def get_sign_date_info(self, start_date: str | int, end_date: str | int) -> dict[str, Any]:
        """月度日历签到状态，推荐传 YYYY-MM-DD 字符串。"""
        return self.request("POST", P_SIGN_DATE, {"startDate": start_date, "endDate": end_date})

    def get_month_calendar(self, year: int | None = None, month: int | None = None) -> dict[str, Any]:
        now = dt.datetime.now()
        y = year or now.year
        m = month or now.month
        last_day = calendar.monthrange(y, m)[1]
        return self.get_sign_date_info(f"{y:04d}-{m:02d}-01", f"{y:04d}-{m:02d}-{last_day:02d}")

    def fetch_dynamic_secret(self, scene_code: str = SIGN_IN_SCENE_CODE) -> str:
        res = self.native_request("GET", P_SIGN_SECRET, extra_headers={"X-Scene-Code": scene_code})
        data = res.get("data") if isinstance(res.get("data"), dict) else {}
        return str(data.get("secret") or "")

    def do_sign_v2(self) -> dict[str, Any]:
        """原生 203760416 + KeyVault SIGN_IN 安全签到（支持 40002 重试 + 旧版降级）。"""
        secret = self.fetch_dynamic_secret(SIGN_IN_SCENE_CODE)
        if secret:
            res = self.native_request(
                "POST",
                P_SIGN_V2,
                body={},
                extra_headers={"use_security": "true"},
                scene_code=SIGN_IN_SCENE_CODE,
                scene_params=SIGN_IN_SCENE_PARAMS,
                dynamic_secret=secret,
            )
            if str(res.get("code")) == "40002":
                secret2 = self.fetch_dynamic_secret(SIGN_IN_SCENE_CODE)
                if secret2:
                    res = self.native_request(
                        "POST",
                        P_SIGN_V2,
                        body={},
                        extra_headers={"use_security": "true"},
                        scene_code=SIGN_IN_SCENE_CODE,
                        scene_params=SIGN_IN_SCENE_PARAMS,
                        dynamic_secret=secret2,
                    )
            if str(res.get("code")) in ("200", "success") or res.get("success") is True:
                return res
        return self.do_sign_v1()

    def do_sign_v1(self) -> dict[str, Any]:
        """旧版签到接口兜底（同样走原生 203760416 签名）。"""
        return self.native_request("POST", P_SIGN_V1, body={}, extra_headers={"use_security": "true"})

    def supplement_sign(self, date_val: int | str) -> dict[str, Any]:
        """消耗补签卡对指定日期补签（接受毫秒时间戳或 YYYY-MM-DD 字符串）。"""
        if isinstance(date_val, str):
            d = dt.date.fromisoformat(date_val.strip())
            local_tz = dt.datetime.now().astimezone().tzinfo
            date_ms = int(dt.datetime(d.year, d.month, d.day, 0, 0, 0, tzinfo=local_tz).timestamp() * 1000)
        else:
            date_ms = int(date_val)
        return self.native_request(
            "POST",
            P_SUPPLEMENT,
            body={"date": date_ms},
            extra_headers={"use_security": "true"},
        )

    def get_continue_days(self) -> dict[str, Any]:
        return self.request("GET", P_CONTINUE)

    def get_task_list(self) -> dict[str, Any]:
        return self.request("GET", P_TASK_LIST)

    def get_365_display(self) -> dict[str, Any]:
        return self.request("GET", P_365)


# ---------------------------------------------------------------- 会话存取

def load_credentials(
    token_arg: str | None,
    refresh_arg: str | None,
    session_path: Path,
) -> tuple[str, str, str, dict[str, Any], Path | None]:
    """按优先级加载 token / refresh_token / device_id，并记录可写回的会话文件。"""
    if token_arg:
        return token_arg.strip(), (refresh_arg or "").strip(), "", {}, None

    raw_sess_env = os.environ.get("LYNKCO_SESSION", "").strip()
    if raw_sess_env:
        try:
            obj = json.loads(raw_sess_env)
            if isinstance(obj, dict):
                return (
                    str(obj.get("uaa_token") or obj.get("token") or "").strip(),
                    str(obj.get("uaa_refresh_token") or obj.get("refreshToken") or "").strip(),
                    str(obj.get("uaa_device_id") or obj.get("deviceId") or "").strip(),
                    obj,
                    None,
                )
        except Exception:
            pass

    env_tok = os.environ.get("LYNKCO_TOKEN", "").strip()
    if env_tok:
        return (
            env_tok,
            (refresh_arg or os.environ.get("LYNKCO_REFRESH_TOKEN", "")).strip(),
            os.environ.get("LYNKCO_DEVICE_ID", "").strip(),
            {},
            None,
        )

    if session_path.exists():
        try:
            obj = json.loads(session_path.read_text(encoding="utf-8"))
            if isinstance(obj, dict):
                tok = str(obj.get("uaa_token") or obj.get("token") or "").strip()
                ref = str(obj.get("uaa_refresh_token") or obj.get("refreshToken") or "").strip()
                dev = str(obj.get("uaa_device_id") or obj.get("deviceId") or "").strip()
                if tok or ref:
                    return tok, ref, dev, obj, session_path
        except Exception:
            pass

    if DEFAULT_TOKEN_FILE.exists():
        try:
            obj = json.loads(DEFAULT_TOKEN_FILE.read_text(encoding="utf-8"))
            if isinstance(obj, dict):
                tok = str(obj.get("token") or obj.get("uaa_token") or "").strip()
                ref = str(obj.get("refreshToken") or obj.get("uaa_refresh_token") or "").strip()
                dev = str(obj.get("deviceId") or obj.get("uaa_device_id") or "").strip()
                if tok or ref:
                    return tok, ref, dev, obj, DEFAULT_TOKEN_FILE
        except Exception:
            pass

    return "", "", "", {}, None


def persist_refreshed(client: LynkCoClient, orig_obj: dict[str, Any], target_file: Path | None) -> None:
    if not client.token_mutated or target_file is None:
        return
    data = dict(orig_obj)
    if target_file.name == DEFAULT_TOKEN_FILE.name:
        data["token"] = client.token
        data["refreshToken"] = client.refresh_token_val
        data["deviceId"] = client.device_id
    else:
        data["uaa_token"] = client.token
        data["uaa_refresh_token"] = client.refresh_token_val
        data["uaa_device_id"] = client.device_id
        if client.expire_at:
            data["uaa_expire_at"] = client.expire_at
        if client.refresh_expire_at:
            data["uaa_refresh_expire_at"] = client.refresh_expire_at
    target_file.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")


# ---------------------------------------------------------------- 自检

def selftest() -> int:
    """不联网，验证 H5 签名、原生 203760416 签名与 KeyVault SIGN_IN 动态签名算法。"""
    # 1. H5 渠道 Query 排序与占位空行校验
    h5_hdr, h5_sts = build_signature(
        "GET",
        "/up/api/v1/user/sign/day/info?b=2&a=1",
        nonce="nonce-1",
        timestamp="1700000000000",
    )
    expected_h5_sts = "\n".join([
        "GET",
        "*/*",
        "",
        "application/json",
        "",
        "X-Ca-Key:204644386",
        "X-Ca-Nonce:nonce-1",
        "X-Ca-Signature-Method:HmacSHA256",
        "X-Ca-Timestamp:1700000000000",
        "/up/api/v1/user/sign/day/info?a=1&b=2",
    ])
    assert h5_sts == expected_h5_sts, f"H5 待签串不一致:\n{h5_sts!r}"
    assert "X-Ca-Signature" in h5_hdr

    # 2. 原生渠道 GET 校验向量
    nat_get, _ = build_native_signature(
        method="GET",
        url_path="/up/api/v1/user/sign/day/info",
        token="bearer00000000-0000-4000-8000-000000000001",
        body_bytes=None,
        nonce="9d9cbc2c-c045-49a2-a4b1-2defd3c2aba5",
        timestamp="1797222291841",
        rfc1123_date="Mon, 14 Dec 2026 04:24:51 GMT",
    )
    assert nat_get["X-Ca-Signature"] == "i2fa8HI5f5Do8OLKwO1DL+2dIUvFSkYId/6mg5EZFE8="

    # 3. 原生渠道 POST + Content-MD5 校验向量
    nat_post, _ = build_native_signature(
        method="POST",
        url_path="/app/api/userwhite/isHitQuery",
        token="",
        body_bytes=b'{"ruleCode":"APPXSMS"}',
        nonce="4573488a-78f2-4356-9ef3-522e4a29e10a",
        timestamp="1797221326510",
        rfc1123_date="Mon, 14 Dec 2026 04:08:46 GMT",
    )
    assert nat_post["Content-MD5"] == "ukYRayH5HLYck1iTDXf8DA=="
    assert nat_post["X-Ca-Signature"] == "3mjj3QKVN0peepF9qfXi/wMryuJ82NqdMb7u6yApeus="

    # 4. KeyVault SIGN_IN 动态防重放签名校验向量
    scene_sig = build_scene_signature(
        scene_code=SIGN_IN_SCENE_CODE,
        timestamp="1797222291841",
        nonce="9d9cbc2c-c045-49a2-a4b1-2defd3c2aba5",
        scene_params=SIGN_IN_SCENE_PARAMS,
        dynamic_secret="3ab54e5e3187b1024f89792f6291a20f",
    )
    assert scene_sig == "d83701be408d3dcc17ba0c5c5de96edd034f56e613dc94412477c627f870d6ed"

    print("SELFTEST PASS: H5(204644386) + Native(203760416 GET/POST) + KeyVault SIGN_IN 签名校验全部通过。")
    return 0


# ---------------------------------------------------------------- 主流程

def is_signed(resp: dict[str, Any]) -> bool:
    data = resp.get("data") or {}
    return isinstance(data, dict) and data.get("signStatus") == 1


def _is_biz_ok(resp: dict[str, Any]) -> bool:
    return str(resp.get("code")) in ("200", "success") or resp.get("success") is True


def main() -> None:
    ap = argparse.ArgumentParser(description="领克 APP 社区自动签到 / 补签 CLI")
    ap.add_argument("--session", type=Path, default=DEFAULT_SESSION_FILE, help="会话文件路径（默认 .lynkco_session.json）")
    ap.add_argument("--token", help="accessToken（优先于环境变量与本地会话文件）")
    ap.add_argument("--refresh-token", help="refreshToken（用于过期自动续期）")
    ap.add_argument("--host", default=HOST, help=f"网关域名，默认 {HOST}")
    ap.add_argument("--status", action="store_true", help="只查状态，不签到")
    ap.add_argument("--calendar", action="store_true", help="打印本月签到日历与漏签日期")
    ap.add_argument("--supplement", default="", help="消耗补签卡对指定日期补签（格式 YYYY-MM-DD）")
    ap.add_argument("--debug", action="store_true", help="打印签名串和完整响应")
    ap.add_argument("--selftest", action="store_true", help="不联网，自检签名实现")
    args = ap.parse_args()

    if args.selftest:
        sys.exit(selftest())

    token, refresh_tok, dev_id, orig_obj, src_file = load_credentials(
        args.token, args.refresh_token, args.session
    )
    if not token and not refresh_tok:
        print("缺少 accessToken。可选方式：", file=sys.stderr)
        print("  1) python lynkco_login.py --sms --mobile 138xxxx   先登录生成 .lynkco_session.json", file=sys.stderr)
        print("  2) export LYNKCO_TOKEN='你的token'", file=sys.stderr)
        print("  3) python lynkco_sign.py --token '你的token'", file=sys.stderr)
        sys.exit(2)

    c = LynkCoClient(
        token=token,
        host=args.host,
        debug=args.debug,
        refresh_token=refresh_tok,
        device_id=dev_id,
    )

    print("=" * 56)
    print("领克社区签到")
    print("=" * 56)

    # 尝试校验并在过期时自动刷新 UAA Token
    if not c.ensure_token():
        print("[登录态失效] accessToken 无效或已过期，且自动续期失败。")
        print("→ 请运行 python lynkco_login.py 重新登录，或从领克签到助手 App 重新导出会话。")
        sys.exit(1)
    if c.token_mutated:
        persist_refreshed(c, orig_obj, src_file)
        print("[续期成功] UAA Token 已自动刷新并回写会话文件。")

    # 1. 查今日状态
    r = c.get_sign_status()
    if not _is_biz_ok(r):
        print(f"[状态查询失败] code={r.get('code')} message={r.get('message')}")
        print(json.dumps(r, ensure_ascii=False, indent=2)[:800])
        sys.exit(1)

    already = is_signed(r)
    today_date = (r.get("data") or {}).get("date", "")
    print(f"今日({today_date})状态：{'已签到' if already else '未签到'}")

    # 2. 连续天数 / 补签卡
    try:
        rc = c.get_continue_days()
        if _is_biz_ok(rc):
            d = rc.get("data") or {}
            print(f"连续签到：{d.get('continueDays')} 天，补签卡：{d.get('signCardNumber')} 张")
    except Exception as e:
        print(f"(连续天数查询失败：{e})")

    # 2.5 可选：本月日历
    if args.calendar:
        cal = c.get_month_calendar()
        if _is_biz_ok(cal) and isinstance(cal.get("data"), dict):
            signed_days: list[str] = []
            missed_days: list[str] = []
            today_str = dt.date.today().isoformat()
            for day_key in sorted(cal["data"].keys()):
                item = cal["data"][day_key] or {}
                if item.get("signStatus") == 1:
                    signed_days.append(day_key)
                elif day_key < today_str:
                    missed_days.append(day_key)
            print(f"\n本月已签 ({len(signed_days)} 天): {', '.join(signed_days) or '无'}")
            print(f"本月漏签 ({len(missed_days)} 天): {', '.join(missed_days) or '无'}")

    # 2.6 可选：指定日期补签
    if args.supplement:
        print(f"\n开始补签 {args.supplement} ...")
        rsup = c.supplement_sign(args.supplement)
        if _is_biz_ok(rsup):
            print(f"[补签成功] {args.supplement}")
        else:
            print(f"[补签失败] code={rsup.get('code')} message={rsup.get('message')}")
            sys.exit(1)

    if args.status or already:
        print("\n无需签到，退出。")
        return

    # 3. 执行原生安全签到
    print("\n开始安全签到（Native 203760416 + KeyVault SIGN_IN）...")
    rs = c.do_sign_v2()
    if not _is_biz_ok(rs):
        print(f"[签到失败] code={rs.get('code')} message={rs.get('message')}")
        print(json.dumps(rs, ensure_ascii=False, indent=2)[:1000])
        sys.exit(1)

    data = rs.get("data") or {}
    print("[签到成功]")
    if isinstance(data, dict):
        for k in ("todayFirstSign", "continueDays", "signCardNumber", "point", "rewardList"):
            if k in data:
                print(f"  {k}: {data[k]}")

    # 4. 顺带拉一下任务列表
    try:
        rt = c.get_task_list()
        if _is_biz_ok(rt):
            tasks = rt.get("data") or []
            print(f"\n签到任务（{len(tasks)} 个）：")
            for t in tasks[:8]:
                print(f"  - {t.get('taskName', t.get('name', '?'))} 进度 {t.get('taskProcess')}")
    except Exception:
        pass


if __name__ == "__main__":
    main()
