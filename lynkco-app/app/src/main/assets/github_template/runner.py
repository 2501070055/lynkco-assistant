#!/usr/bin/env python3
"""
领克 APP (Lynk & Co) GitHub Actions 每日自动签到 / 分享 / 打卡 / 领券脚本

特性：
- 由 Android 客户端 (lynkco-app) 一键加密推送 Session 到 GitHub Actions Secret (LYNKCO_SESSION)
- 自动检查并续期 UAA Token，支持通过 GH_PAT + PyNaCl SealedBox 自动回写最新 Session 到 GitHub Secret
- 早晚双定时幂等执行：每日安全签到 (Native 203760416 + KeyVault SIGN_IN)、分享热爱、领地伙伴打卡（遇极验自动跳过）、免费优惠券一键拉取（永久跳过 Co 积分券）
- 输出 GitHub Step Summary，支持 Bark / Server酱 / PushPlus / 企业微信 / 飞书 / 钉钉 / Telegram 多渠道通知
- 登录态失效时自动在仓库创建/追加告警 Issue，手机重新同步恢复后自动关闭该 Issue
"""

from __future__ import annotations

import argparse
import base64
import datetime as dt
import email.utils
import hashlib
import hmac
import json
import os
import random
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any

try:
    import requests as _requests
except ImportError:
    _requests = None

# ======================== UAA Gateway Constants ========================
UAA_APP_KEY = "204644386"
UAA_APP_SECRET = b"QCl7udM3PB9cOIOwquwPglikFQnzJRsX"
UAA_SIG_METHOD = "HmacSHA256"
UAA_SIGN_ORDER = (
    "X-Ca-Key",
    "X-Ca-Nonce",
    "X-Ca-Signature-Method",
    "X-Ca-Timestamp",
)
UAA_SIG_HEADERS_VALUE = "X-Ca-Key,X-Ca-Timestamp,X-Ca-Nonce,X-Ca-Signature-Method"

NATIVE_UAA_APP_KEY = "203760416"
NATIVE_UAA_APP_SECRET = b"e1msl9aqd101gfcjpo873hrs5jg752og"
NATIVE_UAA_APPCODE = "SWGeelyCode"
NATIVE_UAA_USER_AGENT = "ALIYUN-ANDROID-UA"
SIGN_IN_SCENE_CODE = "SIGN_IN"
SIGN_IN_SCENE_PARAMS = '{"path":"/sign/upgrade/secured"}'

HOST_APP_SERVICES = "https://app-services.lynkco.com.cn"
HOST_API_GW_TOC = "https://app-api-gw-toc.lynkco.com"

# ---- 状态查询 / 权益查询 / 任务辅助端点（对齐 lynkauto-1.0.6 services/defaults.py + extras.py） ----
P_SIGN_INFO = "/up/api/v1/user/sign/day/info"
P_SIGN_CARD = "/up/api/v1/userReward/getContinueDaysAndSignCard"
P_SIGN_OLD = "/up/api/v1/user/sign"
P_ENERGY_FLOW = "/app/energy/growth/flow"
P_EXPLORE_SQUARE = "/app/explore/home-page/square/index2"
P_USER_COUNT = "/app/setUp/all/count"
P_USER_COUNT_ALT = "/wx-miniprogram/v2/user/manage/all/count"
P_MY_ENERGY = "/app/energy/myEnergy"
P_USER_SELF = "/wx-miniprogram/setUp/user/self/info"
PARTNER_SCAN_PAGE = (
    "https://h5.lynkco.com/app-h5/dist/web/pages/club/partners/"
    "publishEval/page-publish-eval.html"
)
SHARE_PAGE = "https://h5.lynkco.com/app-h5/dist/web/pages/exploration/article/index.html"
DEFAULT_SHARE_CONTENT_ID = "2072260486405246976"
DEFAULT_PARTNER_CONTENT = "门店环境不错，服务热情，值得推荐！"
TASK_ID_SHARE = "10"

EXPIRED_ISSUE_TITLE = "[领克自动签到] 登录态已失效，请在手机 App 重新同步"
BEIJING_TZ = dt.timezone(dt.timedelta(hours=8))


def _is_biz_ok(resp: dict[str, Any]) -> bool:
    return str(resp.get("code")) in ("200", "success") or resp.get("success") is True


def normalize_token(value: Any) -> str:
    """剥掉 bearer 前缀（对齐 lynkauto storage.normalize_token），不误伤 `bearer-xxx` 测试串。"""
    s = str(value or "").strip()
    if s[:6].lower() == "bearer" and (len(s) == 6 or s[6] != "-"):
        s = s[6:].strip()
    return s


def bearer_token(value: Any) -> str:
    bare = normalize_token(value)
    return f"bearer{bare}" if bare else ""


def looks_auth_failed(resp: dict[str, Any]) -> bool:
    code = str(resp.get("code") or "")
    msg = str(resp.get("message") or "")
    blob = f"{code} {msg}".lower()
    return (
        "user-login-invalid-expired" in blob
        or "invalid_expired" in blob
        or "oauthaccesstoken.not.exist" in blob
        or code in ("401", "http_401")
    )


def is_share_code_valid(code: Any) -> bool:
    return bool(re.match(r"^[A-Fa-f0-9]{16,}$", str(code or "").strip()))


def build_share_link(content_id: str, share_code: str = "") -> str:
    deep = f"lynkco://wx/?routeUrl=/pages/exploration/article/index.js?id={content_id}"
    link = f"{SHARE_PAGE}?id={content_id}&isShare={urllib.parse.quote(deep, safe='')}"
    if share_code:
        link += f"&shareCode={share_code}"
    return link


def parse_sign_rewards(data: dict[str, Any]) -> str:
    rewards: list[str] = []
    if data.get("rewardEnergyNumber"):
        rewards.append(f"+{data['rewardEnergyNumber']} 能量体")
    if data.get("rewardPointNumber"):
        rewards.append(f"+{data['rewardPointNumber']} Co积分")
    if data.get("rewardSignCardNumber"):
        rewards.append(f"+{data['rewardSignCardNumber']} 补签卡")
    return "，".join(rewards)


def extract_store(resp: dict[str, Any]) -> dict[str, Any]:
    data = resp.get("data")
    raw: Any = data if isinstance(data, dict) else resp
    if isinstance(raw, dict) and isinstance(raw.get("data"), dict):
        raw = raw["data"]
    if not isinstance(raw, dict):
        return {}
    keys = ("hbId", "hbName", "longitude", "latitude", "city", "cityCode", "province", "provinceCode")
    return {k: raw.get(k) for k in keys if raw.get(k) is not None}


def build_dimensions(contact_resp: dict[str, Any], star: int = 5) -> list[dict[str, Any]]:
    try:
        star = max(1, min(5, int(star)))
    except (TypeError, ValueError):
        star = 5
    score = star * 20
    data = contact_resp.get("data") if isinstance(contact_resp, dict) else None
    items: list[Any] = []
    if isinstance(data, list):
        items = data
    elif isinstance(data, dict):
        for key in ("dimensions", "list", "items", "contactList", "records"):
            val = data.get(key)
            if isinstance(val, list):
                items = val
                break
        if not items:
            items = [data]
    out: list[dict[str, Any]] = []
    for item in items:
        if isinstance(item, dict):
            dim = dict(item)
            dim["score"] = score
            out.append(dim)
        elif isinstance(item, str) and item:
            out.append({"name": item, "score": score})
    return out or [{"name": "商家评分", "score": score}]


def extract_article_meta(resp: dict[str, Any]) -> dict[str, str]:
    found = {"authorId": "", "cover": "", "title": ""}

    def walk(node: Any) -> None:
        if isinstance(node, list):
            for x in node:
                walk(x)
            return
        if not isinstance(node, dict):
            return
        for key in ("authorId", "videoCover", "coverUrl", "coverImage", "title"):
            val = node.get(key)
            if val is None or val == "" or str(val).lower() == "null":
                continue
            if key == "authorId" and not found["authorId"]:
                found["authorId"] = str(val)
            elif key in ("videoCover", "coverUrl", "coverImage") and not found["cover"]:
                found["cover"] = str(val)
            elif key == "title" and not found["title"]:
                found["title"] = str(val)
        for val in node.values():
            if isinstance(val, (dict, list)):
                walk(val)

    walk(resp if isinstance(resp, dict) else {})
    return found


def find_article_in_payload(value: Any) -> dict[str, str]:
    if isinstance(value, dict):
        aid = value.get("articleId")
        if aid:
            return {"article_id": str(aid), "title": str(value.get("title") or value.get("content") or "")}
        for child in value.values():
            found = find_article_in_payload(child)
            if found:
                return found
    elif isinstance(value, list):
        for item in value:
            found = find_article_in_payload(item)
            if found:
                return found
    return {}


def _now_ms() -> int:
    return int(time.time() * 1000)


def _now_bj_str() -> str:
    return dt.datetime.now(BEIJING_TZ).strftime("%Y-%m-%d %H:%M:%S (UTC+8)")


def _today_bj_str() -> str:
    return dt.datetime.now(BEIJING_TZ).strftime("%Y-%m-%d")


def _env_bool(name: str, default: bool = True) -> bool:
    raw = os.environ.get(name, "").strip().lower()
    if not raw:
        return default
    return raw in ("1", "true", "yes", "on")


def _mask_text(val: str) -> str:
    val = str(val or "").strip()
    if len(val) <= 4:
        return "***"
    return f"{val[:2]}***{val[-2:]}"


def _http_json(
    method: str,
    url: str,
    headers: dict[str, str],
    body_bytes: bytes | None = None,
    timeout: int = 20,
) -> tuple[int, dict[str, Any]]:
    if _requests is not None:
        resp = _requests.request(
            method=method.upper(),
            url=url,
            headers=headers,
            data=body_bytes,
            timeout=timeout,
        )
        try:
            data = resp.json()
            if not isinstance(data, dict):
                data = {"raw": data}
        except Exception:
            data = {"raw": resp.text}
        return resp.status_code, data

    req = urllib.request.Request(url, data=body_bytes, headers=headers, method=method.upper())
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            status = resp.status
            raw = resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as exc:
        status = exc.code
        raw = exc.read().decode("utf-8", errors="replace")
    try:
        data = json.loads(raw) if raw.strip() else {}
        if not isinstance(data, dict):
            data = {"raw": data}
    except Exception:
        data = {"raw": raw}
    return status, data


# ======================== Session Model ========================
@dataclass
class LynkCoSession:
    uaa_token: str = ""
    uaa_refresh_token: str = ""
    uaa_expire_at: int = 0
    uaa_refresh_expire_at: int = 0
    uaa_device_id: str = ""
    account_id: str = ""
    gric_access_token: str = ""
    gric_refresh_token: str = ""
    gric_expire_at: int = 0
    gric_device_id: str = ""
    gric_user_id: str = ""

    @classmethod
    def from_dict(cls, raw: dict[str, Any]) -> "LynkCoSession":
        return cls(**{k: raw[k] for k in cls.__dataclass_fields__ if k in raw})

    def ensure_device_ids(self) -> None:
        if not self.uaa_device_id:
            self.uaa_device_id = uuid.uuid4().hex
        if not self.gric_device_id:
            self.gric_device_id = str(uuid.uuid4())

    def to_json(self) -> str:
        return json.dumps(asdict(self), ensure_ascii=False, separators=(",", ":"))


# ======================== UAA Signers ========================
def build_uaa_signature(
    method: str,
    url_path: str,
    ts_ms: str | None = None,
    nonce: str | None = None,
) -> tuple[dict[str, str], str]:
    ts = ts_ms or str(_now_ms())
    nc = nonce or str(uuid.uuid4())
    hdr_map = {
        "X-Ca-Key": UAA_APP_KEY,
        "X-Ca-Nonce": nc,
        "X-Ca-Signature-Method": UAA_SIG_METHOD,
        "X-Ca-Timestamp": ts,
    }
    parsed = urllib.parse.urlsplit(url_path)
    if parsed.query:
        kv = urllib.parse.parse_qs(parsed.query, keep_blank_values=True)
        pairs: list[str] = []
        for k in sorted(kv):
            for v in kv[k]:
                pairs.append(f"{k}={v}" if v != "" else k)
        signed_path = f"{parsed.path}?{'&'.join(pairs)}"
    else:
        signed_path = parsed.path

    lines = [method.upper(), "*/*", "", "application/json", ""]
    for k in UAA_SIGN_ORDER:
        lines.append(f"{k}:{hdr_map[k]}")
    lines.append(signed_path)
    sts = "\n".join(lines)
    sig = base64.b64encode(hmac.new(UAA_APP_SECRET, sts.encode("utf-8"), hashlib.sha256).digest()).decode("ascii")
    out = {
        "Accept": "*/*",
        "Content-Type": "application/json",
        "X-Ca-Key": UAA_APP_KEY,
        "X-Ca-Timestamp": ts,
        "X-Ca-Nonce": nc,
        "X-Ca-Signature-Method": UAA_SIG_METHOD,
        "X-Ca-Signature-Headers": UAA_SIG_HEADERS_VALUE,
        "X-Ca-Signature": sig,
    }
    return out, sts


def build_native_uaa_signature(
    method: str,
    url_path: str,
    token: str = "",
    body_bytes: bytes | None = None,
    ts_ms: str | None = None,
    nonce: str | None = None,
    date_header: str | None = None,
) -> tuple[dict[str, str], str]:
    upper_method = method.upper()
    ts = ts_ms or str(_now_ms())
    nc = nonce or str(uuid.uuid4())
    rfc1123_date = date_header or email.utils.formatdate(usegmt=True)
    accept = "application/json; charset=utf-8"

    if upper_method == "GET" or body_bytes is None:
        content_type = "application/x-www-form-urlencoded; charset=utf-8"
        content_md5 = ""
    else:
        content_type = "application/json; charset=utf-8"
        content_md5 = base64.b64encode(hashlib.md5(body_bytes).digest()).decode("ascii")

    signed_map: dict[str, str] = {
        "x-ca-appcode": NATIVE_UAA_APPCODE,
        "x-ca-key": NATIVE_UAA_APP_KEY,
        "x-ca-nonce": nc,
        "x-ca-timestamp": ts,
    }
    if token:
        signed_map["token"] = token

    sig_hdr_keys = sorted(signed_map.keys())
    parsed = urllib.parse.urlsplit(url_path)
    if parsed.query:
        kv = urllib.parse.parse_qs(parsed.query, keep_blank_values=True)
        pairs = []
        for k in sorted(kv):
            for v in kv[k]:
                pairs.append(f"{k}={v}" if v != "" else k)
        signed_path = f"{parsed.path}?{'&'.join(pairs)}"
    else:
        signed_path = parsed.path

    parts = [upper_method, accept, content_md5, content_type, rfc1123_date]
    for k in sig_hdr_keys:
        parts.append(f"{k}:{signed_map[k]}")
    parts.append(signed_path)
    sts = "\n".join(parts)
    sig = base64.b64encode(hmac.new(NATIVE_UAA_APP_SECRET, sts.encode("utf-8"), hashlib.sha256).digest()).decode("ascii")

    out: dict[str, str] = {
        "Accept": accept,
        "Content-Type": content_type,
        "Date": rfc1123_date,
        "Ca_version": "1",
        "User-Agent": NATIVE_UAA_USER_AGENT,
        "X-Ca-Appcode": NATIVE_UAA_APPCODE,
        "X-Ca-Key": NATIVE_UAA_APP_KEY,
        "X-Ca-Nonce": nc,
        "X-Ca-Timestamp": ts,
        "X-Ca-Signature-Headers": ",".join(sig_hdr_keys),
        "X-Ca-Signature": sig,
    }
    if content_md5:
        out["Content-MD5"] = content_md5
    if token:
        out["token"] = token
    return out, sts


def build_scene_signature(
    scene_code: str,
    ts_ms: str,
    nonce: str,
    scene_params: str,
    dynamic_secret: str,
) -> str:
    raw = f"{ts_ms}|{nonce}|{scene_params}|{scene_code}|{dynamic_secret}"
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


# ======================== LynkCo API Client ========================
class SessionExpiredError(RuntimeError):
    """Raised when UAA token and refreshToken are both invalid/expired."""


class LynkCoRunnerClient:
    def __init__(self, session: LynkCoSession, debug: bool = False):
        self.session = session
        self.debug = debug
        self.session_mutated = False

    def request(
        self,
        host: str,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
        extra_headers: dict[str, str] | None = None,
        include_token: bool = True,
        token_style: str = "bare",
    ) -> dict[str, Any]:
        """token_style: bare(默认，H5 裸 token) / bearer(bearer<uuid>) / raw(原样)。"""
        sig_headers, _ = build_uaa_signature(method, path)
        headers: dict[str, str] = {
            "User-Agent": (
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
            ),
            "Origin": "https://h5.lynkco.com",
            "Referer": "https://h5.lynkco.com/lynkco3-cordova/index.html",
        }
        headers.update(sig_headers)
        if include_token and self.session.uaa_token:
            if token_style == "bearer":
                headers["token"] = bearer_token(self.session.uaa_token)
            elif token_style == "raw":
                headers["token"] = str(self.session.uaa_token).strip()
            else:
                headers["token"] = normalize_token(self.session.uaa_token)
        if extra_headers:
            headers.update(extra_headers)

        raw_body = None
        if method.upper() != "GET":
            payload_obj = body if body is not None else {}
            raw_body = json.dumps(payload_obj, separators=(",", ":"), ensure_ascii=False).encode("utf-8")

        url = host.rstrip("/") + path
        status, data = _http_json(method, url, headers, raw_body)
        if self.debug:
            print(f"[UAA] {method} {path} -> HTTP {status} | code={data.get('code')}")
        return data

    def partner_request(
        self,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
        extra_headers: dict[str, str] | None = None,
        include_token: bool = True,
    ) -> dict[str, Any]:
        """领地伙伴 / 评论 / 能量流水专用：首选 bearer<uuid>，鉴权失败自动回退裸 token。"""
        res = self.request(
            HOST_API_GW_TOC,
            method,
            path,
            body=body,
            extra_headers=extra_headers,
            include_token=include_token,
            token_style="bearer",
        )
        if include_token and looks_auth_failed(res):
            res_bare = self.request(
                HOST_API_GW_TOC,
                method,
                path,
                body=body,
                extra_headers=extra_headers,
                include_token=include_token,
                token_style="bare",
            )
            if not looks_auth_failed(res_bare):
                return res_bare
        return res

    def native_request(
        self,
        host: str,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
        extra_headers: dict[str, str] | None = None,
        include_token: bool = True,
        scene_code: str | None = None,
        scene_params: str = "",
        dynamic_secret: str | None = None,
    ) -> dict[str, Any]:
        ts_ms = str(_now_ms())
        nonce = str(uuid.uuid4())
        token = self.session.uaa_token if include_token else ""
        raw_body = None
        if method.upper() != "GET":
            payload_obj = body if body is not None else {}
            raw_body = json.dumps(payload_obj, separators=(",", ":"), ensure_ascii=False).encode("utf-8")

        headers, _ = build_native_uaa_signature(
            method=method,
            url_path=path,
            token=token,
            body_bytes=raw_body,
            ts_ms=ts_ms,
            nonce=nonce,
        )
        if extra_headers:
            headers.update(extra_headers)
        if scene_code and dynamic_secret:
            headers["X-Signature"] = build_scene_signature(scene_code, ts_ms, nonce, scene_params, dynamic_secret)

        url = host.rstrip("/") + path
        status, data = _http_json(method, url, headers, raw_body)
        if self.debug:
            print(f"[UAA-NATIVE] {method} {path} -> HTTP {status} | code={data.get('code')}")
        return data

    def refresh_uaa_token(self) -> bool:
        if not self.session.uaa_refresh_token:
            return False
        self.session.ensure_device_ids()
        qs = urllib.parse.urlencode({
            "refreshToken": self.session.uaa_refresh_token,
            "deviceId": self.session.uaa_device_id,
        })
        res = self.request(
            HOST_APP_SERVICES,
            "GET",
            f"/auth/login/refresh?{qs}",
            extra_headers={"OAUTH": "false", "x-requireToken": "false"},
            include_token=False,
        )
        dto = (res.get("data") or {}).get("centerTokenDto") if isinstance(res.get("data"), dict) else None
        if res.get("code") == "success" and isinstance(dto, dict) and dto.get("token"):
            old_tok = self.session.uaa_token
            old_ref = self.session.uaa_refresh_token
            self.session.uaa_token = dto["token"]
            self.session.uaa_refresh_token = dto.get("refreshToken") or self.session.uaa_refresh_token
            self.session.uaa_expire_at = int(dto.get("expireAt") or 0)
            self.session.uaa_refresh_expire_at = int(dto.get("refreshExpireAt") or 0)
            if self.session.uaa_token != old_tok or self.session.uaa_refresh_token != old_ref:
                self.session_mutated = True
            return True
        return False

    def ensure_uaa_token(self) -> dict[str, Any]:
        if not self.session.uaa_token:
            raise SessionExpiredError("LYNKCO_SESSION 缺少 uaa_token，请先在手机 App 设置页一键同步到 GitHub。")
        if self.session.uaa_expire_at and _now_ms() >= (self.session.uaa_expire_at - 180_000):
            self.refresh_uaa_token()
        probe = self.request(HOST_APP_SERVICES, "GET", "/auth/user/info", token_style="raw")
        if probe.get("code") == "success":
            return probe
        if self.refresh_uaa_token():
            probe2 = self.request(HOST_APP_SERVICES, "GET", "/auth/user/info", token_style="raw")
            if probe2.get("code") == "success":
                return probe2
            probe = probe2
        raise SessionExpiredError(f"UAA 登录态已失效且续期失败: {probe.get('code')} / {probe.get('message') or probe}")

    # ---------------- 1. 每日安全签到 ----------------
    def fetch_dynamic_secret(self, scene_code: str = SIGN_IN_SCENE_CODE) -> str:
        res = self.native_request(
            HOST_API_GW_TOC,
            "GET",
            "/app/signature/secret",
            extra_headers={"X-Scene-Code": scene_code},
        )
        data = res.get("data") if isinstance(res.get("data"), dict) else {}
        return str(data.get("secret") or "")

    def fetch_sign_scene(self, scene_code: str = SIGN_IN_SCENE_CODE) -> tuple[str, str, str]:
        res = self.native_request(
            HOST_API_GW_TOC,
            "GET",
            "/app/signature/secret",
            extra_headers={"X-Scene-Code": scene_code},
        )
        data = res.get("data") if isinstance(res.get("data"), dict) else {}
        secret = str(data.get("secret") or "")
        if not _is_biz_ok(res) or not secret:
            return "", scene_code, f"获取场景密钥失败: {res.get('code')} {str(res.get('message') or '')[:80]}"
        return secret, str(data.get("sceneCode") or scene_code), ""

    def _call_secured_sign(self, secret: str, scene: str) -> dict[str, Any]:
        return self.native_request(
            HOST_API_GW_TOC,
            "POST",
            "/up/api/v1/user/sign/upgrade/secured",
            body={},
            extra_headers={"use_security": "true"},
            scene_code=scene,
            scene_params=SIGN_IN_SCENE_PARAMS,
            dynamic_secret=secret,
        )

    def run_daily_sign(self) -> dict[str, Any]:
        """每日安全签到（对齐 lynkauto-1.0.6 tasks.do_sign + action_sign）。"""
        day_info = self.request(HOST_API_GW_TOC, "GET", P_SIGN_INFO)
        day_data = day_info.get("data") if isinstance(day_info.get("data"), dict) else {}
        if int(day_data.get("signStatus") or 0) == 1:
            return {"status": "skipped", "message": f"今日 ({day_data.get('date', '')}) 已签到，幂等跳过"}

        res: dict[str, Any] = {}
        last_err = ""
        secret, scene, err = self.fetch_sign_scene(SIGN_IN_SCENE_CODE)
        if err:
            last_err = err
        elif secret:
            for attempt in range(2):
                res = self._call_secured_sign(secret, scene)
                if str(res.get("code")) == "40002" and attempt == 0:
                    secret, scene, err = self.fetch_sign_scene(SIGN_IN_SCENE_CODE)
                    if secret:
                        continue
                    last_err = err
                break
        if not _is_biz_ok(res):
            for legacy_path in ("/up/api/v1/user/sign/upgrade", P_SIGN_OLD):
                legacy = self.native_request(
                    HOST_API_GW_TOC,
                    "POST",
                    legacy_path,
                    body={},
                    extra_headers={"use_security": "true"},
                )
                if _is_biz_ok(legacy):
                    res = legacy
                    break
                last_err = f"{legacy.get('code')} {str(legacy.get('message') or '')[:80]}"

        if _is_biz_ok(res):
            data = res.get("data") if isinstance(res.get("data"), dict) else {}
            tip = str(data.get("messageTip") or "签到成功")
            if data.get("todayFirstSign") is False:
                tip = "今日已签到"
            reward_text = parse_sign_rewards(data)
            message = f"{tip}（{reward_text}）" if reward_text else f"{tip}（无新增奖励）"
            try:
                time.sleep(0.8)
                check = self.request(HOST_API_GW_TOC, "GET", P_SIGN_INFO)
                cd = check.get("data") if isinstance(check.get("data"), dict) else {}
                if int(cd.get("signStatus") or 0) == 1:
                    message += " · 已复核"
            except Exception:
                pass
            return {"status": "ok", "message": f"{message}（Native 203760416 + SIGN_IN）"}
        return {"status": "failed", "message": f"签到失败: {res.get('code')} {res.get('message') or last_err or res}"}

    # ---------------- 任务状态查询 ----------------
    def get_task_status_map(self) -> dict[str, bool]:
        """Return mapping of normalized taskName -> completed(bool) across energy & point task lists."""
        status_map: dict[str, bool] = {}
        for path in (
            "/up/api/v1/user/collection/detail/energy",
            "/up/api/v1/user/collection/detail/point",
        ):
            res = self.request(HOST_API_GW_TOC, "GET", path)
            cats = (res.get("data") or {}).get("catalogueList") if isinstance(res.get("data"), dict) else None
            if not isinstance(cats, list):
                continue
            for cat in cats:
                for t in cat.get("taskList") or []:
                    name = str(t.get("taskName") or "").strip()
                    done = int(t.get("taskStatus") or 0) == 1
                    if name:
                        status_map[name] = status_map.get(name, False) or done
        return status_map

    def get_energy_tasks(self) -> tuple[dict[str, dict[str, Any]], str]:
        """能量任务映射 taskId → {name,status,reward}（对齐 lynkauto queries.get_energy_tasks）。"""
        res = self.request(HOST_API_GW_TOC, "GET", "/up/api/v1/user/collection/detail/energy")
        if not _is_biz_ok(res):
            return {}, f"查询任务列表失败: {res.get('code')} {str(res.get('message') or '')[:80]}"
        data = res.get("data") if isinstance(res.get("data"), dict) else {}
        tasks: dict[str, dict[str, Any]] = {}
        for cat in (data.get("catalogueList") or []):
            for t in (cat.get("taskList") or []):
                tasks[str(t.get("taskId"))] = {
                    "name": t.get("taskName"),
                    "status": t.get("taskStatus"),
                    "reward": t.get("rewardExplain"),
                }
        return tasks, ""

    DEFAULT_COMMENT_POOL: tuple[str, ...] = (
        "领克设计质感在线，日常出行好伙伴！",
        "分享很用心，给领克车主点赞！",
        "拍得真不错，领克的颜值和质感一直很能打。",
        "实用分享已收藏，祝一路平安顺畅！",
        "领克社区氛围真好，来支持一下精彩内容！",
        "细节体验写得很真实，感谢车友分享！",
    )

    @staticmethod
    def filter_valid_explore_articles(items: Any) -> list[dict[str, Any]]:
        if not isinstance(items, list):
            return []
        valid: list[dict[str, Any]] = []
        for it in items:
            if not isinstance(it, dict):
                continue
            raw_id = it.get("id")
            if raw_id is None:
                continue
            art_id = str(raw_id).strip()
            if not art_id or art_id.lower() == "null":
                continue
            valid.append(it)
        return valid

    def pick_random_explore_article(self, page_size: int = 20) -> dict[str, Any] | None:
        for page_num in (1, 2):
            feed = self.request(
                HOST_API_GW_TOC,
                "GET",
                f"/app/explore/home-page/v3/list?pageNum={page_num}&pageSize={page_size}",
                include_token=False,
            )
            items = ((feed.get("data") or {}).get("queryResult") or {}).get("items")
            valid = self.filter_valid_explore_articles(items)
            if valid:
                return random.choice(valid)
        return None

    def _latest_square_article(self) -> dict[str, str]:
        """探索广场热/新文章（对齐 lynkauto extras._latest_article + _find_article）。"""
        for sort_key in ("hot", "new"):
            for page in range(1, 6):
                body = {"dynamicSort": sort_key, "uniqueId": "", "refreshType": "MORE", "pageNo": page}
                res = self.native_request(
                    HOST_API_GW_TOC,
                    "POST",
                    P_EXPLORE_SQUARE,
                    body=body,
                    extra_headers={
                        "Origin": "https://h5.lynkco.com",
                        "Referer": "https://h5.lynkco.com/",
                        "use_security": "true",
                        "appVersion": "4.2.8",
                        "x-requireToken": "false",
                    },
                )
                found = find_article_in_payload(res)
                if found:
                    return found
        return {}

    # ---------------- 能量体到账判据（对齐 lynkauto-1.0.6 extras.py） ----------------
    def query_growth(self) -> int | None:
        for path, style in ((P_USER_COUNT, "bare"), (P_USER_COUNT_ALT, "bare")):
            try:
                res = self.request(HOST_API_GW_TOC, "GET", path, token_style=style)
            except Exception:
                continue
            data = res.get("data")
            if isinstance(data, dict) and data.get("growth") is not None:
                try:
                    return int(data["growth"])
                except (TypeError, ValueError):
                    continue
        return None

    def energy_growth_flow(self, pages: int = 2) -> list[dict[str, Any]]:
        out: list[dict[str, Any]] = []
        for page in range(1, pages + 1):
            res = self.partner_request("GET", f"{P_ENERGY_FLOW}?pageNum={page}&pageSize=10")
            data = res.get("data")
            rows = data.get("data") if isinstance(data, dict) else (data if isinstance(data, list) else [])
            if isinstance(rows, list):
                out.extend(x for x in rows if isinstance(x, dict))
            if not (isinstance(data, dict) and data.get("hasMore")):
                break
        return out

    def credited_since(self, since_ms: int, keyword: str | None = None) -> tuple[bool, str]:
        for row in self.energy_growth_flow():
            try:
                ts = int(row.get("createAt", 0))
            except (TypeError, ValueError):
                continue
            name = str(row.get("businessName", ""))
            if ts >= since_ms and (not keyword or keyword in name):
                return True, f"+{row.get('growth')} 能量体（{name or '任务奖励'}）"
        return False, "未发现新增能量体到账流水"

    # ---------------- 2. 自动分享热爱 ----------------
    def run_auto_share(self, task_map: dict[str, bool], fallback_content_id: str = "") -> dict[str, Any]:
        """分享热爱闭环（对齐 lynkauto-1.0.6 tasks.do_share_task + action_share）。"""
        for name, done in task_map.items():
            if "分享热爱" in name and done:
                return {"status": "skipped", "message": "今日「分享热爱」任务已完成，幂等跳过"}

        picked = self.pick_random_explore_article(page_size=20)
        article_id = str((picked or {}).get("id") or "").strip()
        if not article_id:
            article_id = (fallback_content_id or "").strip() or DEFAULT_SHARE_CONTENT_ID

        share_url = build_share_link(article_id)
        risk_info = json.dumps(
            {
                "openTimeStamp": _now_ms(),
                "shareContentType": 1,
                "shareContentURL": share_url,
            },
            separators=(",", ":"),
            ensure_ascii=False,
        )
        code_res = self.request(
            HOST_API_GW_TOC,
            "GET",
            "/app/v1/task/getShareCode",
            extra_headers={
                "use_security": "true",
                "risk_type": "1",
                "appVersion": "4.3.1",
                "risk_request_info": risk_info,
            },
        )
        code_str = str(code_res.get("code") or "")
        if "validate" in code_str:
            return {"status": "warn", "message": f"分享码申请触发极验风控 ({code_str})，本次跳过"}
        if code_str != "success":
            return {
                "status": "failed",
                "message": f"获取 shareCode 失败: {code_str} {str(code_res.get('message') or '')[:80]}",
            }
        share_code = str(code_res.get("data") or "").strip()
        if not is_share_code_valid(share_code):
            return {"status": "failed", "message": f"shareCode 格式异常（需 16 位以上十六进制）: {share_code[:16]}"}

        payload = {
            "businessNo": article_id,
            "eventData": {"firstClassification": "文章", "secondClassification": ""},
        }
        steps = (
            ("reporting", "/app/v1/task/reporting?type=99", payload, True),
            (
                "countingservice",
                f"/app/explore/home-page/article/countingservice/add?itemId={article_id}&types=ShareCount",
                {},
                True,
            ),
            (
                "shareReporting",
                f"/app/v1/task/shareReporting?shareCode={urllib.parse.quote(share_code, safe='')}",
                payload,
                False,
            ),
        )
        for step_name, path, body, include_token in steps:
            step_res = self.request(HOST_API_GW_TOC, "POST", path, body=body, include_token=include_token)
            if str(step_res.get("code")) != "success":
                return {
                    "status": "failed",
                    "message": (
                        f"分享步骤 {step_name} 失败: {step_res.get('code')} "
                        f"{str(step_res.get('message') or '')[:80]}"
                    ),
                }

        link = build_share_link(article_id, share_code)
        time.sleep(1.2)
        tasks, _err = self.get_energy_tasks()
        task10 = tasks.get(TASK_ID_SHARE) or {}
        if str(task10.get("status")) == "1":
            return {"status": "ok", "message": f"分享热爱任务已完成（article={article_id}）", "link": link}
        return {
            "status": "ok",
            "message": f"分享上报已提交（任务状态待服务端刷新，article={article_id}）",
            "link": link,
        }

    @classmethod
    def resolve_comment_pool(cls, content: str = "", content_b64: str = "") -> list[str]:
        candidates: list[str] = []
        b64 = (content_b64 or "").strip()
        if b64:
            try:
                decoded = base64.b64decode(b64).decode("utf-8")
                candidates = [ln.strip() for ln in decoded.splitlines() if ln.strip()]
            except Exception:
                candidates = []
        if not candidates and content:
            candidates = [ln.strip() for ln in content.splitlines() if ln.strip()]
        return candidates if candidates else list(cls.DEFAULT_COMMENT_POOL)

    # ---------------- 2.5 随机文章自动评论 ----------------
    def run_auto_comment(
        self,
        task_map: dict[str, bool],
        content: str = "",
        content_b64: str = "",
        event_name: str = "",
        event_schedule: str = "",
        primary_cron: str = "",
        only_primary: bool = True,
    ) -> dict[str, Any]:
        """随机文章评论（对齐 lynkauto-1.0.6 extras.comment_article）。"""
        for name, done in task_map.items():
            if "评论" in name and done:
                return {"status": "skipped", "message": "今日「评论加精」任务已完成，幂等跳过"}

        if (
            only_primary
            and event_name == "schedule"
            and primary_cron
            and event_schedule
            and event_schedule.strip() != primary_cron.strip()
        ):
            return {"status": "skipped", "message": "补漏时段跳过自动评论（仅主定时执行，防每日重复刷评）"}

        title = ""
        latest = self._latest_square_article()
        article_id = str(latest.get("article_id") or "").strip()
        title = str(latest.get("title") or "").strip()
        picked: dict[str, Any] | None = None
        if not article_id:
            picked = self.pick_random_explore_article(page_size=20)
            if not picked:
                return {"status": "failed", "message": "未能从探索广场/文章列表获取有效文章"}
            article_id = str(picked["id"]).strip()

        detail_res = self.partner_request(
            "GET",
            f"/app/explore/home-page/article/content/{article_id}?typeCode=content",
        )
        meta = extract_article_meta(detail_res)
        author_id = str(meta.get("authorId") or (picked or {}).get("authorId") or "").strip()
        cover = str(meta.get("cover") or (picked or {}).get("coverImage") or "").strip()
        title = str(meta.get("title") or title or (picked or {}).get("title") or "").strip()

        pool = self.resolve_comment_pool(content=content, content_b64=content_b64)
        text = random.choice(pool)
        body = {
            "content": text,
            "insideMessage": {
                "accountId": author_id,
                "param": {
                    "contentType": "文章",
                    "contentTitle": text[:50],
                    "baseContent": cover,
                    "baseType": 1,
                },
            },
            "insideMessageJumpUrl": f"pages/exploration/article/index.js?pageCode=LYNKCO_APP_1019&id={article_id}",
        }
        path = (
            "/app/explore/home-page/comment/create"
            f"?displayParentId=0&isPublishLocation=false&logicalParentId=0"
            f"&relaCode={article_id}&relaTypeCode=content&pageType=2&additionalRelaCode=undefined"
        )
        before = self.query_growth()
        since_ms = _now_ms()
        res = self.partner_request("POST", path, body=body)
        code_str = str(res.get("code") or "")
        title_hint = f"《{title[:24]}》({article_id})" if title else f"article={article_id}"
        if "validate" in code_str:
            return {"status": "warn", "message": f"发表评论触发极验风控 ({code_str})，本次跳过"}

        delta: int | None = None
        credited = False
        credit_desc = ""
        if _is_biz_ok(res):
            time.sleep(2)
            after = self.query_growth()
            if before is not None and after is not None:
                delta = after - before
            credited, credit_desc = self.credited_since(since_ms)

        if _is_biz_ok(res):
            extra = f"，{credit_desc}" if credited else "（评论加精由服务端判定）"
            return {
                "status": "ok",
                "message": f"已随机选文发表评论 ({title_hint}){extra}",
                "credited": credited,
                "growth_delta": delta,
            }
        return {
            "status": "failed",
            "message": f"发表评论失败 ({title_hint}): {code_str} {res.get('message', '')}".strip(),
        }

    # ---------------- 3. 自动领地伙伴打卡 ----------------
    def run_partner_clockin(self, task_map: dict[str, bool], content: str, star: int = 5) -> dict[str, Any]:
        """领地伙伴打卡（对齐 lynkauto-1.0.6 extras.partner_clockin）。"""
        for name, done in task_map.items():
            if "领地" in name and "打卡" in name and done:
                return {"status": "skipped", "message": "今日「打卡领地伙伴」任务已完成，幂等跳过"}

        act_res = self.partner_request("GET", "/app/evaluate/partner/clockIn/rule/active")
        act_data = act_res.get("data")
        if (
            not _is_biz_ok(act_res)
            or not act_data
            or act_data is False
            or (isinstance(act_data, dict) and act_data.get("active") is False)
        ):
            return {"status": "skipped", "message": "当前无进行中的领地伙伴打卡活动"}

        plist_res = self.partner_request("GET", "/app/explore/partner/list?pageNum=1&pageSize=10")
        pdata = plist_res.get("data")
        partners = pdata.get("items") if isinstance(pdata, dict) else (pdata if isinstance(pdata, list) else [])
        if not partners:
            return {"status": "failed", "message": "获取领地伙伴列表为空"}

        chosen_id = ""
        store: dict[str, Any] = {}
        for p in (partners or [])[:10]:
            if not isinstance(p, dict) or not p.get("hbId"):
                continue
            pid = str(p["hbId"])
            chk = self.partner_request(
                "GET", f"/app/evaluate/partner/clockIn/rule/check?hbId={urllib.parse.quote(pid, safe='')}"
            )
            cav = chk.get("data")
            available = cav is True or (isinstance(cav, dict) and bool(cav.get("available")))
            if available:
                chosen_id = pid
                detail_res = self.partner_request(
                    "GET", f"/app/explore/partner/detail?hbId={urllib.parse.quote(pid, safe='')}"
                )
                store = extract_store(detail_res) or extract_store({"data": p})
                break
        if not chosen_id:
            return {"status": "warn", "message": "未找到今日可打卡的领地伙伴门店（可能已达日限额）"}

        store.setdefault("hbId", chosen_id)
        hb_name = str(store.get("hbName") or "")
        lon = str(store.get("longitude") or "")
        lat = str(store.get("latitude") or "")
        contact_resp = self.partner_request("GET", "/app/evaluate/partner/contact?contactCodeStatus=1")
        dimensions = build_dimensions(contact_resp, star=star)

        qr_url = f"{PARTNER_SCAN_PAGE}?isSign=1&id={chosen_id}&scanType=5"
        risk_info = json.dumps(
            {
                "scanQRCheckInStoreID": chosen_id,
                "scanQRCheckInStoreName": urllib.parse.quote(hb_name, safe=""),
                "scanQRCheckInStoreQRURL": urllib.parse.quote(qr_url, safe=""),
                "scanQRCheckInStoreGPSLongitude": lon,
                "scanQRCheckInStoreGPSLatitude": lat,
                "scanQRCheckInTimeStamp": _now_ms(),
            },
            separators=(",", ":"),
            ensure_ascii=False,
        )
        payload = {
            "assessAttachmentDtos": [],
            "objId": chosen_id,
            "bizDesc": hb_name,
            "content": content or DEFAULT_PARTNER_CONTENT,
            "dimensions": dimensions,
            "latitude": lat,
            "longitude": lon,
            "city": str(store.get("city") or ""),
            "cityCode": str(store.get("cityCode") or ""),
            "province": str(store.get("province") or ""),
            "provinceCode": str(store.get("provinceCode") or ""),
            "cAmount": 0,
        }
        before = self.query_growth()
        since_ms = _now_ms()
        res = self.partner_request(
            "POST",
            "/app/evaluate/partner/clockIn",
            body=payload,
            extra_headers={
                "use_security": "true",
                "risk_type": "3",
                "risk_request_info": risk_info,
            },
        )
        code = str(res.get("code") or "")
        if code in ("need.validate.check", "risk.need.validate.check"):
            return {
                "status": "warn",
                "message": f"门店 {hb_name} 要求极验滑块二次校验（{code}），请在领克 APP 手动完成一次该门店扫码打卡",
            }
        if "validate" in code:
            return {
                "status": "warn",
                "message": f"门店 {hb_name} 触发极验风控 ({code})，无头环境已跳过（可在手机 App 手动点一次打卡）",
            }

        time.sleep(2)
        after = self.query_growth()
        delta = (after - before) if (before is not None and after is not None) else None
        credited, credit_desc = self.credited_since(since_ms, keyword="打卡领地伙伴")
        if credited or (delta is not None and delta > 0):
            return {
                "status": "ok",
                "message": f"打卡成功：{hb_name} ({chosen_id})，{credit_desc}",
                "growth_delta": delta,
            }
        return {
            "status": "failed",
            "message": (
                f"提交接口返回 {code or '未知'}（{hb_name}），但未检测到能量体到账"
                f"（delta={delta}, {credit_desc}），今日奖励可能已被领取或被风控拦截"
            ),
        }

    # ---------------- 4. 领券中心免费优惠券一键拉取 ----------------
    @staticmethod
    def is_free_claimable_coupon(item: dict[str, Any]) -> bool:
        if int(item.get("couponGetType") or 0) != 1:
            return False
        if int(item.get("integralNumber") or 0) > 0:
            return False
        st = item.get("couponStatusModel") or {}
        disp = item.get("couponDisplayModel") or {}
        if st.get("flagOfAlreadyGet"):
            return False
        if disp:
            return int(disp.get("buttonType") or 0) == 1 and bool(disp.get("buttonEnabled"))
        return bool(st.get("flagOfGet")) and int(st.get("countOfGet") or 0) > 0 and bool(item.get("realReceFlag"))

    def fetch_all_center_coupons(self) -> list[dict[str, Any]]:
        by_id: dict[str, dict[str, Any]] = {}

        def _collect(coupon_type: int | None, flag_rec: bool, sort_type: int) -> None:
            page_no = 1
            cursor = ""
            while page_no <= 10:
                params = [f"sortType={sort_type}"]
                if flag_rec:
                    params.append("flagOfRecommend=true")
                elif coupon_type is not None:
                    params.append(f"couponType={coupon_type}")
                params.extend([f"pageNo={page_no}", "pageSize=20", "backgroundUrlVersion=2"])
                if page_no > 1 and cursor:
                    params.append(f"nextCursor={urllib.parse.quote(cursor, safe='')}")
                res = self.request(HOST_API_GW_TOC, "POST", f"/app/coupon/list?{'&'.join(params)}", body={})
                pdata = res.get("data") if isinstance(res.get("data"), dict) else {}
                rows = pdata.get("data") or []
                for item in rows:
                    cid = str(item.get("id") or "")
                    if cid and cid not in by_id:
                        by_id[cid] = item
                cursor = str(pdata.get("nextCursor") or "")
                total = int(pdata.get("total") or 0)
                if not rows or page_no * 20 >= total:
                    break
                page_no += 1

        _collect(None, True, 3)
        type_res = self.request(HOST_API_GW_TOC, "POST", "/app/coupon/type/list", body={})
        cats = type_res.get("data") if isinstance(type_res.get("data"), list) else []
        for cat in cats:
            if int(cat.get("couponCount") or 0) > 0 and cat.get("id") is not None:
                _collect(int(cat["id"]), False, 1)
        return list(by_id.values())

    def _coupon_count(self) -> Any:
        try:
            res = self.request(HOST_API_GW_TOC, "GET", P_USER_COUNT)
            data = res.get("data") if isinstance(res.get("data"), dict) else {}
            return data.get("couponCount")
        except Exception:
            return None

    def run_pull_free_coupons(self) -> dict[str, Any]:
        items = self.fetch_all_center_coupons()
        paid_count = 0
        eligible_names: list[str] = []
        claimed: list[str] = []
        ineligible_count = 0
        failed: list[str] = []
        before_coupons = self._coupon_count()

        for item in items:
            if int(item.get("couponGetType") or 0) == 2 or int(item.get("integralNumber") or 0) > 0:
                paid_count += 1
                continue
            if not self.is_free_claimable_coupon(item):
                continue
            cid = item.get("id")
            ccode = str(item.get("couponCode") or "")
            cname = str(item.get("couponProductName") or item.get("couponName") or f"#{cid}")
            eligible_names.append(cname)
            res = self.request(
                HOST_API_GW_TOC,
                "POST",
                f"/app/coupon/receive?couponId={cid}&couponCode={urllib.parse.quote(ccode, safe='')}",
                body={},
            )
            if res.get("code") == "success":
                claimed.append(cname)
            else:
                msg = str(res.get("message") or res.get("code") or "")
                if "条件" in msg:
                    ineligible_count += 1
                else:
                    failed.append(f"{cname}: {msg}")

        after_coupons = self._coupon_count()
        if claimed and not failed:
            detail = f"成功领取 {len(claimed)} 张（{'、'.join(claimed[:5])}）"
            if ineligible_count or paid_count:
                detail += f"；跳过条件不符 {ineligible_count} 张、积分券 {paid_count} 张"
            if before_coupons is not None and after_coupons is not None:
                try:
                    if int(after_coupons) <= int(before_coupons):
                        return {
                            "status": "warn",
                            "message": detail + f"；但券数量未变化({before_coupons}→{after_coupons})，请核实是否真正到账",
                        }
                except (TypeError, ValueError):
                    pass
            return {"status": "ok", "message": detail}
        if not claimed and not failed:
            return {
                "status": "skipped",
                "message": f"扫描 {len(items)} 张在架券，无新增符合条件的免费券（跳过条件不符 {ineligible_count} 张、积分券 {paid_count} 张）",
            }
        return {
            "status": "ok" if claimed else "failed",
            "message": f"扫描 {len(items)} 张：领取 {len(claimed)} 张，失败 {len(failed)} 张（{'; '.join(failed[:2])}）",
        }

    # ---------------- 5. 资产摘要 / 权益查询 / 状态查询 ----------------
    def get_asset_summary(self) -> dict[str, Any]:
        cnt = self.request(HOST_API_GW_TOC, "GET", P_USER_COUNT).get("data") or {}
        cont = self.request(HOST_API_GW_TOC, "GET", P_SIGN_CARD).get("data") or {}
        # 官方「能量体」与「成长值」是同一字段 all/count.growth；
        # /app/energy/myEnergy 虽名叫 energy，返回的实为 Co 积分字段（point/expirePoint/incomePoint）。
        growth = cnt.get("growth")
        return {
            "co_points": cnt.get("pointBalance"),
            "growth": growth,
            "coupon_count": cnt.get("couponCount"),
            "energy": growth,
            "continue_days": cont.get("continueDays"),
            "sign_cards": cont.get("signCardNumber"),
        }

    def get_benefit_summary(self) -> dict[str, Any]:
        """权益查询（对齐 lynkauto-1.0.6 queries.get_user_counts + get_my_energy）。"""
        out: dict[str, Any] = {}
        for path, style in ((P_USER_COUNT, "bare"), (P_USER_COUNT_ALT, "bearer")):
            try:
                res = self.request(HOST_API_GW_TOC, "GET", path, token_style=style)
            except Exception:
                continue
            data = res.get("data")
            if isinstance(data, dict) and any(k in data for k in ("growth", "pointBalance", "couponCount")):
                out.update(
                    {
                        "growth": data.get("growth"),
                        "co_points": data.get("pointBalance"),
                        "coupon_count": data.get("couponCount"),
                    }
                )
                break
        try:
            my = self.request(HOST_API_GW_TOC, "GET", P_MY_ENERGY)
            if isinstance(my.get("data"), dict):
                out["my_energy"] = my["data"]
        except Exception:
            pass
        return out

    def get_status_snapshot(self) -> dict[str, Any]:
        """状态查询聚合（对齐 lynkauto-1.0.6 queries.py + dashboard.get_overview）。"""
        snap: dict[str, Any] = {"today": _today_bj_str(), "user": {}, "sign": {}, "tasks": {}}
        day = self.request(HOST_API_GW_TOC, "GET", P_SIGN_INFO)
        dd = day.get("data") if isinstance(day.get("data"), dict) else {}
        snap["sign"] = {
            "signed": str(dd.get("signStatus")) == "1",
            "date": str(dd.get("date") or snap["today"]),
            "user_id": str(dd.get("userId") or ""),
            "continue_days": 0,
            "sign_cards": 0,
        }
        cont = self.request(HOST_API_GW_TOC, "GET", P_SIGN_CARD)
        cd = cont.get("data") if isinstance(cont.get("data"), dict) else {}
        snap["sign"]["continue_days"] = cd.get("continueDays", 0) or 0
        snap["sign"]["sign_cards"] = cd.get("signCardNumber", 0) or 0
        tasks, _err = self.get_energy_tasks()
        snap["tasks"] = tasks
        try:
            ui = self.request(HOST_API_GW_TOC, "GET", P_USER_SELF)
            ud = ui.get("data") if isinstance(ui.get("data"), dict) else {}
            if ud:
                snap["user"] = {
                    "id": str(ud.get("id") or ""),
                    "name": str(ud.get("displayName") or ud.get("nickName") or "").strip(),
                    "city": ud.get("city") or "",
                }
        except Exception:
            pass
        return snap


# ======================== GitHub Secrets Write-back & Issues ========================
def encrypt_github_secret(public_key_b64: str, secret_value: str) -> str:
    from nacl import encoding, public

    pub_key = public.PublicKey(public_key_b64.encode("utf-8"), encoding.Base64Encoder())
    sealed_box = public.SealedBox(pub_key)
    encrypted = sealed_box.encrypt(secret_value.encode("utf-8"))
    return base64.b64encode(encrypted).decode("ascii")


def update_github_secret(repo: str, pat: str, secret_name: str, secret_value: str, api_base: str = "https://api.github.com") -> tuple[bool, str]:
    if not (repo and pat and secret_name):
        return False, "未配置 GH_PAT 或 GITHUB_REPOSITORY，跳过回写"
    base = api_base.rstrip("/")
    headers = {
        "Accept": "application/vnd.github+json",
        "Authorization": f"Bearer {pat}",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "LynkCo-Auto-Runner",
    }
    st, pk_data = _http_json("GET", f"{base}/repos/{repo}/actions/secrets/public-key", headers)
    if st != 200 or not pk_data.get("key") or not pk_data.get("key_id"):
        return False, f"获取仓库公钥失败: HTTP {st} {pk_data.get('message', '')}"

    try:
        encrypted_b64 = encrypt_github_secret(str(pk_data["key"]), secret_value)
    except Exception as exc:
        return False, f"PyNaCl 加密失败: {exc}"

    put_headers = dict(headers)
    put_headers["Content-Type"] = "application/json"
    body = json.dumps(
        {"encrypted_value": encrypted_b64, "key_id": str(pk_data["key_id"])},
        separators=(",", ":"),
    ).encode("utf-8")
    st2, put_data = _http_json("PUT", f"{base}/repos/{repo}/actions/secrets/{secret_name}", put_headers, body)
    if st2 in (201, 204):
        return True, f"已自动回写续期 Session 到 Secret `{secret_name}`"
    return False, f"回写 Secret 失败: HTTP {st2} {put_data.get('message', '')}"


def sync_expiry_issue(
    repo: str,
    gh_token: str,
    expired: bool,
    detail_msg: str,
    api_base: str = "https://api.github.com",
) -> str:
    if not (repo and gh_token):
        return ""
    base = api_base.rstrip("/")
    headers = {
        "Accept": "application/vnd.github+json",
        "Authorization": f"Bearer {gh_token}",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "LynkCo-Auto-Runner",
        "Content-Type": "application/json",
    }
    st, issues_raw = _http_json(
        "GET",
        f"{base}/repos/{repo}/issues?state=open&per_page=30",
        headers,
    )
    existing_num: int | None = None
    items = issues_raw.get("raw") if isinstance(issues_raw.get("raw"), list) else []
    if st == 200:
        for it in items:
            if isinstance(it, dict) and it.get("title") == EXPIRED_ISSUE_TITLE and "pull_request" not in it:
                existing_num = int(it["number"])
                break

    if expired:
        body_md = (
            f"检测到领克登录态失效，自动签到已暂停。\n\n"
            f"- **时间**：{_now_bj_str()}\n"
            f"- **详情**：`{detail_msg}`\n\n"
            f"### 恢复方法\n"
            f"1. 打开手机端 **领克签到助手 (`lynkco-app`)**，确认已处于登录状态；\n"
            f"2. 进入右上角「设置」→「GitHub 自动签到云同步」→ 点击 **「一键同步到 GitHub」**；\n"
            f"3. 下次定时或手动触发成功后，本 Issue 将自动关闭。"
        )
        if existing_num is not None:
            _http_json(
                "POST",
                f"{base}/repos/{repo}/issues/{existing_num}/comments",
                headers,
                json.dumps({"body": body_md}, ensure_ascii=False).encode("utf-8"),
            )
            return f"已在已有告警 Issue #{existing_num} 追加提醒"
        st_c, created = _http_json(
            "POST",
            f"{base}/repos/{repo}/issues",
            headers,
            json.dumps({"title": EXPIRED_ISSUE_TITLE, "body": body_md}, ensure_ascii=False).encode("utf-8"),
        )
        if st_c == 201 and created.get("number"):
            return f"已创建失效告警 Issue #{created['number']}"
        return f"创建告警 Issue 失败 (HTTP {st_c})"

    # Recovery: close existing expired issue if open
    if existing_num is not None:
        _http_json(
            "POST",
            f"{base}/repos/{repo}/issues/{existing_num}/comments",
            headers,
            json.dumps(
                {"body": f"登录态已恢复正常（{_now_bj_str()}），自动关闭本告警 Issue。"},
                ensure_ascii=False,
            ).encode("utf-8"),
        )
        _http_json(
            "PATCH",
            f"{base}/repos/{repo}/issues/{existing_num}",
            headers,
            json.dumps({"state": "closed"}).encode("utf-8"),
        )
        return f"已自动关闭历史失效告警 Issue #{existing_num}"
    return ""


# ======================== Multi-Channel Notifications ========================
def send_notifications(title: str, content_md: str) -> list[str]:
    sent: list[str] = []

    bark_url = os.environ.get("BARK_URL", "").strip()
    if bark_url:
        try:
            url = bark_url.rstrip("/")
            body = json.dumps({"title": title, "body": content_md, "group": "LynkCo"}, ensure_ascii=False).encode("utf-8")
            st, _ = _http_json("POST", url, {"Content-Type": "application/json; charset=utf-8"}, body)
            sent.append(f"Bark(HTTP {st})")
        except Exception as exc:
            sent.append(f"Bark(ERR:{exc})")

    sc_key = os.environ.get("SERVERCHAN_SENDKEY", "").strip()
    if sc_key:
        try:
            form = urllib.parse.urlencode({"title": title, "desp": content_md}).encode("utf-8")
            st, _ = _http_json(
                "POST",
                f"https://sctapi.ftqq.com/{sc_key}.send",
                {"Content-Type": "application/x-www-form-urlencoded"},
                form,
            )
            sent.append(f"ServerChan(HTTP {st})")
        except Exception as exc:
            sent.append(f"ServerChan(ERR:{exc})")

    pp_token = os.environ.get("PUSHPLUS_TOKEN", "").strip()
    if pp_token:
        try:
            body = json.dumps(
                {"token": pp_token, "title": title, "content": content_md, "template": "markdown"},
                ensure_ascii=False,
            ).encode("utf-8")
            st, _ = _http_json("POST", "https://www.pushplus.plus/send", {"Content-Type": "application/json"}, body)
            sent.append(f"PushPlus(HTTP {st})")
        except Exception as exc:
            sent.append(f"PushPlus(ERR:{exc})")

    wecom = os.environ.get("WECOM_WEBHOOK", "").strip()
    if wecom:
        try:
            body = json.dumps({"msgtype": "markdown", "markdown": {"content": f"### {title}\n{content_md}"}}, ensure_ascii=False).encode("utf-8")
            st, _ = _http_json("POST", wecom, {"Content-Type": "application/json"}, body)
            sent.append(f"WeCom(HTTP {st})")
        except Exception as exc:
            sent.append(f"WeCom(ERR:{exc})")

    feishu = os.environ.get("FEISHU_WEBHOOK", "").strip()
    if feishu:
        try:
            body = json.dumps({"msg_type": "text", "content": {"text": f"{title}\n\n{content_md}"}}, ensure_ascii=False).encode("utf-8")
            st, _ = _http_json("POST", feishu, {"Content-Type": "application/json"}, body)
            sent.append(f"Feishu(HTTP {st})")
        except Exception as exc:
            sent.append(f"Feishu(ERR:{exc})")

    dingtalk = os.environ.get("DINGTALK_WEBHOOK", "").strip()
    if dingtalk:
        try:
            body = json.dumps(
                {"msgtype": "markdown", "markdown": {"title": title, "text": f"### {title}\n{content_md}"}},
                ensure_ascii=False,
            ).encode("utf-8")
            st, _ = _http_json("POST", dingtalk, {"Content-Type": "application/json"}, body)
            sent.append(f"DingTalk(HTTP {st})")
        except Exception as exc:
            sent.append(f"DingTalk(ERR:{exc})")

    tg_token = os.environ.get("TG_BOT_TOKEN", "").strip()
    tg_chat = os.environ.get("TG_CHAT_ID", "").strip()
    if tg_token and tg_chat:
        try:
            body = json.dumps({"chat_id": tg_chat, "text": f"{title}\n\n{content_md}"}, ensure_ascii=False).encode("utf-8")
            st, _ = _http_json("POST", f"https://api.telegram.org/bot{tg_token}/sendMessage", {"Content-Type": "application/json"}, body)
            sent.append(f"Telegram(HTTP {st})")
        except Exception as exc:
            sent.append(f"Telegram(ERR:{exc})")

    ntfy_url = os.environ.get("NTFY_URL", "").strip()
    if ntfy_url:
        try:
            ntfy_headers = {
                "Content-Type": "text/plain; charset=utf-8",
                "Title": "LynkCo Auto Check-in",
                "Tags": "car,white_check_mark",
                "Markdown": "yes",
            }
            ntfy_token = os.environ.get("NTFY_TOKEN", "").strip()
            if ntfy_token:
                ntfy_headers["Authorization"] = f"Bearer {ntfy_token}"
            st, _ = _http_json("POST", ntfy_url, ntfy_headers, f"{title}\n\n{content_md}".encode("utf-8"))
            sent.append(f"ntfy(HTTP {st})")
        except Exception as exc:
            sent.append(f"ntfy(ERR:{exc})")

    return sent


def write_step_summary(md: str) -> None:
    summary_file = os.environ.get("GITHUB_STEP_SUMMARY", "").strip()
    if summary_file:
        with open(summary_file, "a", encoding="utf-8") as f:
            f.write(md + "\n")


# ======================== Offline Self-test ========================
def run_selftest() -> int:
    # 1. Native UAA GET vector
    hdr_get, _ = build_native_uaa_signature(
        method="GET",
        url_path="/up/api/v1/user/sign/day/info",
        token="bearer00000000-0000-4000-8000-000000000001",
        ts_ms="1797222291841",
        nonce="9d9cbc2c-c045-49a2-a4b1-2defd3c2aba5",
        date_header="Mon, 14 Dec 2026 04:24:51 GMT",
    )
    assert hdr_get["X-Ca-Signature"] == "i2fa8HI5f5Do8OLKwO1DL+2dIUvFSkYId/6mg5EZFE8="

    # 2. KeyVault SIGN_IN dynamic scene signature vector
    scene_sig = build_scene_signature(
        scene_code=SIGN_IN_SCENE_CODE,
        ts_ms="1797222291841",
        nonce="9d9cbc2c-c045-49a2-a4b1-2defd3c2aba5",
        scene_params=SIGN_IN_SCENE_PARAMS,
        dynamic_secret="3ab54e5e3187b1024f89792f6291a20f",
    )
    assert scene_sig == "d83701be408d3dcc17ba0c5c5de96edd034f56e613dc94412477c627f870d6ed"

    # 3. Free vs Co-point coupon filter
    free_item = {
        "couponGetType": 1,
        "integralNumber": 0,
        "couponStatusModel": {"flagOfAlreadyGet": False, "flagOfGet": True, "countOfGet": 10},
        "couponDisplayModel": {"buttonType": 1, "buttonEnabled": True},
        "realReceFlag": True,
    }
    paid_item = dict(free_item, couponGetType=2, integralNumber=500)
    assert LynkCoRunnerClient.is_free_claimable_coupon(free_item) is True
    assert LynkCoRunnerClient.is_free_claimable_coupon(paid_item) is False

    # 4. Explore article list valid filter (skip null-id UGC dynamics)
    mixed_feed = [
        {"id": "2128813715481563136", "title": "有效文章 A", "origin": 1},
        {"id": None, "ugcId": "8421249882580452039", "title": None, "origin": 2},
        {"id": "null", "title": "无效占位"},
        {"id": "2129620379755556864", "title": "有效文章 B", "origin": 1},
    ]
    valid_articles = LynkCoRunnerClient.filter_valid_explore_articles(mixed_feed)
    assert [a["id"] for a in valid_articles] == ["2128813715481563136", "2129620379755556864"]

    # 4.5 Custom comment pool resolution (Base64 multi-line + default fallback)
    custom_b64 = base64.b64encode("自定义文案一\n\n自定义文案二".encode("utf-8")).decode("ascii")
    assert LynkCoRunnerClient.resolve_comment_pool(content_b64=custom_b64) == ["自定义文案一", "自定义文案二"]
    assert len(LynkCoRunnerClient.resolve_comment_pool()) >= 3

    # 4.8 lynkauto-1.0.6 对齐新增纯函数（token 形态 / 分享码 / 奖励解析 / 评分维度 / 文章元数据 / 门店）
    assert normalize_token("bearer8ccd-1234") == "8ccd-1234"
    assert normalize_token("bearer-1") == "bearer-1"
    assert normalize_token("55caa637-uuid") == "55caa637-uuid"
    assert bearer_token("bearer8ccd-1234") == "bearer8ccd-1234"
    assert bearer_token("55caa637-uuid") == "bearer55caa637-uuid"
    assert looks_auth_failed({"code": "user-login-invalid-expired"}) is True
    assert looks_auth_failed({"code": "200", "message": "操作成功"}) is False
    assert _is_biz_ok({"code": "200", "message": "操作成功"}) is True
    assert _is_biz_ok({"code": "success"}) is True
    assert _is_biz_ok({"code": "40002", "message": "error"}) is False
    assert is_share_code_valid("7fc254244b20" + "a" * 116) is True
    assert is_share_code_valid("1869289d") is False
    assert is_share_code_valid("") is False
    link = build_share_link("2135", "abcd1234")
    assert link.startswith(SHARE_PAGE) and link.endswith("&shareCode=abcd1234")
    assert parse_sign_rewards(
        {"rewardEnergyNumber": 5, "rewardPointNumber": 10, "rewardSignCardNumber": 1}
    ) == "+5 能量体，+10 Co积分，+1 补签卡"
    assert parse_sign_rewards({}) == ""
    dims = build_dimensions({"data": [{"name": "环境"}, {"name": "服务"}]}, star=4)
    assert [d["score"] for d in dims] == [80, 80] and dims[0]["name"] == "环境"
    assert build_dimensions({}, star=5) == [{"name": "商家评分", "score": 100}]
    assert build_dimensions({"data": {"dimensions": [{"name": "x"}]}}, star=1)[0]["score"] == 20
    meta = extract_article_meta({"data": {"data": {"authorId": "A1", "videoCover": "c.jpg", "title": "T"}}})
    assert meta == {"authorId": "A1", "cover": "c.jpg", "title": "T"}
    assert find_article_in_payload({"data": [{"articleId": "999", "title": "X"}]}) == {
        "article_id": "999",
        "title": "X",
    }
    store = extract_store(
        {"data": {"data": {"hbId": "H1", "hbName": "N", "latitude": "30.1", "longitude": "120.2"}}}
    )
    assert store.get("hbId") == "H1" and store.get("latitude") == "30.1"

    # 5. PyNaCl SealedBox round-trip test
    from nacl import encoding, public

    sk = public.PrivateKey.generate()
    pk_b64 = sk.public_key.encode(encoding.Base64Encoder).decode("ascii")
    ct_b64 = encrypt_github_secret(pk_b64, '{"uaa_token":"bearer-test"}')
    plain = public.SealedBox(sk).decrypt(base64.b64decode(ct_b64)).decode("utf-8")
    assert plain == '{"uaa_token":"bearer-test"}'

    print("SELFTEST PASS: UAA H5/Native(203760416) + KeyVault SIGN_IN + Coupon Guard + PyNaCl SealedBox 全部通过。")
    return 0


# ======================== Main Entrypoint ========================
def main() -> int:
    parser = argparse.ArgumentParser(description="领克 GitHub Actions 每日自动任务运行器")
    parser.add_argument("--session", type=Path, help="本地测试会话文件路径（优先读取环境变量 LYNKCO_SESSION）")
    parser.add_argument("--no-jitter", action="store_true", help="跳过随机延迟")
    parser.add_argument("--debug", action="store_true", help="打印详细调试日志")
    parser.add_argument("--selftest", action="store_true", help="运行离线加密与逻辑自检")
    parser.add_argument("--query", action="store_true", help="只读查询：状态/任务/权益（不执行任何写操作）")
    args = parser.parse_args()

    if args.selftest:
        return run_selftest()

    max_jitter = int(os.environ.get("MAX_JITTER_SECONDS", "120") or "0")
    if not args.query and not args.no_jitter and not _env_bool("SKIP_JITTER", False) and max_jitter > 0:
        delay_sec = random.randint(0, max_jitter)
        print(f"[JITTER] 随机等待 {delay_sec} 秒防整点风控...")
        time.sleep(delay_sec)

    raw_session = os.environ.get("LYNKCO_SESSION", "").strip()
    if not raw_session and args.session and args.session.exists():
        raw_session = args.session.read_text(encoding="utf-8").strip()

    repo = os.environ.get("GITHUB_REPOSITORY", "").strip()
    gh_pat = os.environ.get("GH_PAT", "").strip()
    gh_token = os.environ.get("GITHUB_TOKEN", "").strip() or gh_pat
    secret_name = os.environ.get("LYNKCO_SECRET_NAME", "LYNKCO_SESSION").strip() or "LYNKCO_SESSION"

    if not raw_session:
        msg = "未找到 LYNKCO_SESSION 环境变量（请在手机 App 设置页点击「一键同步到 GitHub」）。"
        print(f"[ERROR] {msg}")
        write_step_summary(f"## 领克自动任务失败\n\n- 时间：{_now_bj_str()}\n- 原因：{msg}")
        send_notifications("领克自动签到失败（缺少 Session）", msg)
        return 1

    try:
        sess = LynkCoSession.from_dict(json.loads(raw_session))
    except Exception as exc:
        msg = f"LYNKCO_SESSION JSON 解析失败: {exc}"
        print(f"[ERROR] {msg}")
        write_step_summary(f"## 领克自动任务失败\n\n- 原因：`{msg}`")
        return 1

    client = LynkCoRunnerClient(sess, debug=args.debug or _env_bool("DEBUG", False))

    try:
        user_probe = client.ensure_uaa_token()
    except SessionExpiredError as exc:
        err_msg = str(exc)
        print(f"[EXPIRED] {err_msg}")
        issue_note = sync_expiry_issue(repo, gh_token, expired=True, detail_msg=err_msg)
        md = (
            f"## 领克自动任务：登录态已失效\n\n"
            f"- **时间**：{_now_bj_str()}\n"
            f"- **原因**：`{err_msg}`\n"
            f"- **Issue**：{issue_note or '未配置 GITHUB_TOKEN'}\n\n"
            f"请打开手机端 **领克签到助手** 重新登录后点击「一键同步到 GitHub」。"
        )
        write_step_summary(md)
        send_notifications("领克登录态失效，请手机重新同步", md)
        return 2

    user_data = user_probe.get("data") if isinstance(user_probe.get("data"), dict) else {}
    display_name = _mask_text(str(user_data.get("displayName") or user_data.get("id") or "车主"))

    if args.query:
        try:
            snap = client.get_status_snapshot()
            benefit = client.get_benefit_summary()
            print(json.dumps({"status": snap, "benefit": benefit}, ensure_ascii=False, indent=2))
        except Exception as exc:
            print(f"查询失败: {exc}")
            return 1
        return 0

    enable_sign = _env_bool("ENABLE_SIGN", True)
    enable_share = _env_bool("ENABLE_SHARE", True)
    enable_comment = _env_bool("ENABLE_COMMENT", False)
    enable_coupons = _env_bool("ENABLE_COUPONS", True)
    enable_partner = _env_bool("ENABLE_PARTNER_CLOCKIN", True)
    comment_content = os.environ.get("COMMENT_CONTENT", "").strip()
    comment_content_b64 = os.environ.get("COMMENT_CONTENT_B64", "").strip()
    comment_primary_cron = os.environ.get("COMMENT_PRIMARY_CRON", "").strip()
    comment_only_primary = _env_bool("COMMENT_ONLY_PRIMARY", True)
    event_name = os.environ.get("GITHUB_EVENT_NAME", "").strip()
    event_schedule = os.environ.get("GITHUB_EVENT_SCHEDULE", "").strip()
    partner_content = os.environ.get("PARTNER_CLOCKIN_CONTENT", "环境不错，领克车主到店打卡体验很好！").strip()
    try:
        partner_star = int(os.environ.get("LYNKCO_PARTNER_STAR", os.environ.get("PARTNER_STAR", "5")) or "5")
    except ValueError:
        partner_star = 5
    partner_star = max(1, min(5, partner_star))
    share_content_id = os.environ.get("LYNKCO_SHARE_CONTENT_ID", os.environ.get("SHARE_CONTENT_ID", "")).strip()

    results: list[tuple[str, dict[str, Any]]] = []

    if enable_sign:
        results.append(("每日安全签到", client.run_daily_sign()))

    task_map = client.get_task_status_map() if (enable_share or enable_comment or enable_partner) else {}

    if enable_share:
        results.append(("分享热爱任务", client.run_auto_share(task_map, fallback_content_id=share_content_id)))

    if enable_comment:
        results.append(
            (
                "随机文章评论",
                client.run_auto_comment(
                    task_map,
                    content=comment_content,
                    content_b64=comment_content_b64,
                    event_name=event_name,
                    event_schedule=event_schedule,
                    primary_cron=comment_primary_cron,
                    only_primary=comment_only_primary,
                ),
            )
        )

    if enable_partner:
        results.append(("领地伙伴打卡", client.run_partner_clockin(task_map, partner_content, star=partner_star)))

    if enable_coupons:
        results.append(("免费优惠券拉取", client.run_pull_free_coupons()))

    assets = client.get_asset_summary()
    status_snap: dict[str, Any] = {}
    benefit: dict[str, Any] = {}
    try:
        status_snap = client.get_status_snapshot()
    except Exception:
        pass
    try:
        benefit = client.get_benefit_summary()
    except Exception:
        pass

    # Session write-back if refreshed
    writeback_note = "本次未触发 Token 轮转，无需回写"
    if client.session_mutated:
        if args.session and args.session.exists():
            args.session.write_text(sess.to_json(), encoding="utf-8")
        ok_wb, msg_wb = update_github_secret(repo, gh_pat, secret_name, sess.to_json())
        writeback_note = msg_wb if ok_wb else f"回写跳过/失败：{msg_wb}"

    # Close any previously opened expiry issue on recovery
    issue_recovery = sync_expiry_issue(repo, gh_token, expired=False, detail_msg="")

    # Build report
    icon_map = {"ok": "成功", "skipped": "跳过", "warn": "提示", "failed": "失败"}
    lines = [
        f"## 领克每日自动任务报告",
        f"",
        f"- **执行时间**：{_now_bj_str()}",
        f"- **账号**：`{display_name}`",
        f"- **当前资产**：Co 积分 `{assets.get('co_points')}` | 能量体/成长值 `{assets.get('growth')}` | 优惠券 `{assets.get('coupon_count')}` | 连续签到 `{assets.get('continue_days')}` 天（补签卡 `{assets.get('sign_cards')}`）",
        f"- **会话保活**：{writeback_note}",
    ]
    if issue_recovery:
        lines.append(f"- **告警恢复**：{issue_recovery}")
    if status_snap:
        sign_info = status_snap.get("sign") or {}
        task_snap = status_snap.get("tasks") or {}
        status_parts = [
            f"今日签到 {'已完成' if sign_info.get('signed') else '未完成'}({sign_info.get('date', '')})",
            f"连签 {sign_info.get('continue_days', 0)} 天/补签卡 {sign_info.get('sign_cards', 0)}",
        ]
        task_brief: list[str] = []
        for t in task_snap.values():
            nm = str(t.get("name") or "").strip()
            if nm and any(k in nm for k in ("签到", "分享", "评论", "打卡")):
                task_brief.append(f"{nm}{'✓' if str(t.get('status')) == '1' else '✗'}")
        if task_brief:
            status_parts.append("任务 " + "、".join(task_brief[:6]))
        lines.append("- **状态**：" + " | ".join(status_parts))
    if benefit:
        lines.append(
            f"- **权益**：能量体/成长值 `{benefit.get('growth')}` | Co 积分 `{benefit.get('co_points')}` | 优惠券 `{benefit.get('coupon_count')}`"
        )
    lines.extend(["", "| 任务项 | 状态 | 结果说明 |", "| --- | --- | --- |"])
    has_hard_fail = False
    for title_item, r in results:
        st = str(r.get("status") or "unknown")
        if st == "failed":
            has_hard_fail = True
        lines.append(f"| {title_item} | {icon_map.get(st, st)} | {r.get('message', '')} |")
        if r.get("link"):
            lines.append(f"| 分享链接 | - | {r.get('link')} |")

    report_md = "\n".join(lines)
    print(report_md)
    write_step_summary(report_md)

    notif_title = "领克每日自动任务完成" if not has_hard_fail else "领克自动任务部分失败"
    sent = send_notifications(notif_title, report_md)
    if sent:
        print(f"[NOTIFY] {', '.join(sent)}")

    return 1 if has_hard_fail else 0


if __name__ == "__main__":
    sys.exit(main())
