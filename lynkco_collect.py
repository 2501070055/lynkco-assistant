#!/usr/bin/env python3
"""
领克 (Lynk & Co v4.3.1+) 自动化数据采集脚本

覆盖两大网关体系（全部经实机抓包 + 逆向校验通过）：
1. UAA / 个人中心 / 积分 / 能量体 / 签到任务网关
   - Host: https://app-services.lynkco.com.cn, https://app-api-gw-toc.lynkco.com
   - 签名: AliCloud API Gateway HMAC-SHA256 (X-Ca-Key=204644386)
   - 认证: 请求头 token: bearer... (支持 /auth/login/refresh 自动续期)

2. GRIC 车联网云端网关 (一汽/吉利/领克 TSP v2.1)
   - Host: https://gric-api.geely.com, https://gric-hf-api.geely.com (按车型 tspHost 动态路由)
   - 签名: GRIC v2.1 HMAC-SHA256 (X-APP-ID=GEELYCNCH001M0001, X-SIGNATURE)
   - 车架号加密: X-VEHICLE-IDENTIFIER = Base64(AES-128-CBC(VIN))
   - 认证: AUTHORIZATION: <RS256 JWT> (支持 /user/auth/refresh/token 及 UAA OAuth2 access-code 自动换票)

依赖:
    pip install cryptography requests   (可选；无第三方库时自动回退至标准库 urllib 与内置纯 Python AES-128-CBC)

常见用法:
    # 1. 从已 root 且已登录的无线 ADB 设备同步会话并立即采集一次
    python lynkco_collect.py --adb-sync --adb-target 192.168.1.100:5555

    # 2. 使用已保存的 .lynkco_session.json 采集（自动刷新过期 token 并换取 GRIC JWT）
    python lynkco_collect.py

    # 3. 一键幂等执行全套每日任务（安全签到 + 分享热爱 + 领地伙伴打卡 + 免费领券）
    python lynkco_collect.py --daily

    # 4. 定时循环采集（每 300 秒一次，写入 JSON + 追加 CSV 指标记录）
    python lynkco_collect.py --loop --interval 300

    # 5. 手动导入 UAA token / refreshToken 或导出青龙面板变量格式
    python lynkco_collect.py --token "bearer..." --refresh-token "bearer..."
    python lynkco_collect.py --export-ql

    # 6. 离线自检签名与 AES 算法（不发送网络请求）
    python lynkco_collect.py --selftest
"""

from __future__ import annotations

import argparse
import base64
import calendar
import csv
import datetime as dt
import email.utils
import gzip
import hashlib
import hmac
import json
import os
import random
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any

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

# Native APP UAA (KeyVault SWGeelyCode) - required for /app/signature/secret and /up/api/v1/user/sign/*
NATIVE_UAA_APP_KEY = "203760416"
NATIVE_UAA_APP_SECRET = b"e1msl9aqd101gfcjpo873hrs5jg752og"
NATIVE_UAA_APPCODE = "SWGeelyCode"
NATIVE_UAA_USER_AGENT = "ALIYUN-ANDROID-UA"
SIGN_IN_SCENE_CODE = "SIGN_IN"
SIGN_IN_SCENE_PARAMS = '{"path":"/sign/upgrade/secured"}'

HOST_APP_SERVICES = "https://app-services.lynkco.com.cn"
HOST_API_GW_TOC = "https://app-api-gw-toc.lynkco.com"

# ======================== GRIC Gateway v2.1 Constants ========================
GRIC_HOST_AUTH = "https://gric-api.geely.com"
GRIC_HOST_DEFAULT_TSP = "https://gric-hf-api.geely.com"
GRIC_APP_ID = "GEELYCNCH001M0001"
GRIC_SIGN_VERSION = "2.1"
GRIC_APP_SECRET = b"e70024ed24bda3cbd4a6295ed3fac5aa"
GRIC_AES_KEY = b"2cd8bafdd1c4789a"
GRIC_AES_IV = b"765a61ce8a29a2e1"
LOGIN_PWD_AES_KEY = b"db2139561c9fe068"
LOGIN_PWD_AES_IV = b"db2139561c9fe068"

GRIC_TO_BE_SIGNED_HEADERS = frozenset({
    "x-app-id",
    "x-api-signature-nonce",
    "x-timestamp",
    "x-api-signature-version",
    "x-project-id",
    "authorization",
    "accept-language",
    "x-device-id",
    "x-platform",
    "x-app-version",
    "x-ota-version",
    "x-device-brand",
    "x-device-model",
    "x-device-os-version",
    "x-vehicle-identifier",
    "x-vehicle-brand",
    "x-vehicle-series",
    "x-vehicle-model",
    "x-tsp-platform",
    "x-tenant-id",
    "x-sales-platform",
})

DEFAULT_SESSION_FILE = Path(__file__).resolve().parent / ".lynkco_session.json"
DEFAULT_OUT_DIR = Path(__file__).resolve().parent / "collected_data"


def _now_ms() -> int:
    return int(time.time() * 1000)


def _decode_jwt_payload(token: str) -> dict[str, Any]:
    parts = token.split(".")
    if len(parts) < 2:
        return {}
    payload = parts[1]
    payload += "=" * (-len(payload) % 4)
    try:
        return json.loads(base64.urlsafe_b64decode(payload).decode("utf-8"))
    except Exception:
        return {}


_AES_SBOX = (
    0x63, 0x7C, 0x77, 0x7B, 0xF2, 0x6B, 0x6F, 0xC5, 0x30, 0x01, 0x67, 0x2B, 0xFE, 0xD7, 0xAB, 0x76,
    0xCA, 0x82, 0xC9, 0x7D, 0xFA, 0x59, 0x47, 0xF0, 0xAD, 0xD4, 0xA2, 0xAF, 0x9C, 0xA4, 0x72, 0xC0,
    0xB7, 0xFD, 0x93, 0x26, 0x36, 0x3F, 0xF7, 0xCC, 0x34, 0xA5, 0xE5, 0xF1, 0x71, 0xD8, 0x31, 0x15,
    0x04, 0xC7, 0x23, 0xC3, 0x18, 0x96, 0x05, 0x9A, 0x07, 0x12, 0x80, 0xE2, 0xEB, 0x27, 0xB2, 0x75,
    0x09, 0x83, 0x2C, 0x1A, 0x1B, 0x6E, 0x5A, 0xA0, 0x52, 0x3B, 0xD6, 0xB3, 0x29, 0xE3, 0x2F, 0x84,
    0x53, 0xD1, 0x00, 0xED, 0x20, 0xFC, 0xB1, 0x5B, 0x6A, 0xCB, 0xBE, 0x39, 0x4A, 0x4C, 0x58, 0xCF,
    0xD0, 0xEF, 0xAA, 0xFB, 0x43, 0x4D, 0x33, 0x85, 0x45, 0xF9, 0x02, 0x7F, 0x50, 0x3C, 0x9F, 0xA8,
    0x51, 0xA3, 0x40, 0x8F, 0x92, 0x9D, 0x38, 0xF5, 0xBC, 0xB6, 0xDA, 0x21, 0x10, 0xFF, 0xF3, 0xD2,
    0xCD, 0x0C, 0x13, 0xEC, 0x5F, 0x97, 0x44, 0x17, 0xC4, 0xA7, 0x7E, 0x3D, 0x64, 0x5D, 0x19, 0x73,
    0x60, 0x81, 0x4F, 0xDC, 0x22, 0x2A, 0x90, 0x88, 0x46, 0xEE, 0xB8, 0x14, 0xDE, 0x5E, 0x0B, 0xDB,
    0xE0, 0x32, 0x3A, 0x0A, 0x49, 0x06, 0x24, 0x5C, 0xC2, 0xD3, 0xAC, 0x62, 0x91, 0x95, 0xE4, 0x79,
    0xE7, 0xC8, 0x37, 0x6D, 0x8D, 0xD5, 0x4E, 0xA9, 0x6C, 0x56, 0xF4, 0xEA, 0x65, 0x7A, 0xAE, 0x08,
    0xBA, 0x78, 0x25, 0x2E, 0x1C, 0xA6, 0xB4, 0xC6, 0xE8, 0xDD, 0x74, 0x1F, 0x4B, 0xBD, 0x8B, 0x8A,
    0x70, 0x3E, 0xB5, 0x66, 0x48, 0x03, 0xF6, 0x0E, 0x61, 0x35, 0x57, 0xB9, 0x86, 0xC1, 0x1D, 0x9E,
    0xE1, 0xF8, 0x98, 0x11, 0x69, 0xD9, 0x8E, 0x94, 0x9B, 0x1E, 0x87, 0xE9, 0xCE, 0x55, 0x28, 0xDF,
    0x8C, 0xA1, 0x89, 0x0D, 0xBF, 0xE6, 0x42, 0x68, 0x41, 0x99, 0x2D, 0x0F, 0xB0, 0x54, 0xBB, 0x16,
)
_AES_RCON = (0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80, 0x1B, 0x36)


def _xtime(a: int) -> int:
    return ((a << 1) ^ 0x1B) & 0xFF if (a & 0x80) else (a << 1)


def _pure_aes128_cbc_encrypt(data: bytes, key: bytes, iv: bytes) -> bytes:
    w = [list(key[i : i + 4]) for i in range(0, 16, 4)]
    for i in range(4, 44):
        temp = list(w[i - 1])
        if i % 4 == 0:
            temp = [_AES_SBOX[temp[1]] ^ _AES_RCON[i // 4 - 1], _AES_SBOX[temp[2]], _AES_SBOX[temp[3]], _AES_SBOX[temp[0]]]
        w.append([w[i - 4][j] ^ temp[j] for j in range(4)])
    rks = [sum(w[r * 4 : (r + 1) * 4], []) for r in range(11)]

    pad_len = 16 - (len(data) % 16)
    padded = data + bytes([pad_len]) * pad_len
    prev = iv
    out = bytearray()
    for off in range(0, len(padded), 16):
        s = [padded[off + i] ^ prev[i] ^ rks[0][i] for i in range(16)]
        for r in range(1, 11):
            s = [_AES_SBOX[b] for b in s]
            s = [
                s[0], s[5], s[10], s[15],
                s[4], s[9], s[14], s[3],
                s[8], s[13], s[2], s[7],
                s[12], s[1], s[6], s[11],
            ]
            if r < 10:
                nxt = [0] * 16
                for c in range(4):
                    idx = c * 4
                    a0, a1, a2, a3 = s[idx], s[idx + 1], s[idx + 2], s[idx + 3]
                    t = a0 ^ a1 ^ a2 ^ a3
                    nxt[idx] = a0 ^ t ^ _xtime(a0 ^ a1)
                    nxt[idx + 1] = a1 ^ t ^ _xtime(a1 ^ a2)
                    nxt[idx + 2] = a2 ^ t ^ _xtime(a2 ^ a3)
                    nxt[idx + 3] = a3 ^ t ^ _xtime(a3 ^ a0)
                s = nxt
            rk = rks[r]
            s = [s[i] ^ rk[i] for i in range(16)]
        blk = bytes(s)
        out.extend(blk)
        prev = blk
    return bytes(out)


def _aes128_cbc_encrypt(data: bytes, key: bytes, iv: bytes) -> bytes:
    try:
        from cryptography.hazmat.primitives import padding as sym_pad
        from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

        padder = sym_pad.PKCS7(128).padder()
        padded = padder.update(data) + padder.finalize()
        enc = Cipher(algorithms.AES(key), modes.CBC(iv)).encryptor()
        return enc.update(padded) + enc.finalize()
    except Exception:
        pass
    try:
        from Crypto.Cipher import AES as _PyCryptoAES  # type: ignore

        pad_len = 16 - (len(data) % 16)
        padded = data + bytes([pad_len]) * pad_len
        return _PyCryptoAES.new(key, _PyCryptoAES.MODE_CBC, iv).encrypt(padded)
    except Exception:
        return _pure_aes128_cbc_encrypt(data, key, iv)


def aes_encrypt_vin(vin: str) -> str:
    """Encrypt VIN using GRIC WhiteBox AES-128-CBC (PKCS7 padding) + Base64."""
    return base64.b64encode(_aes128_cbc_encrypt(vin.encode("utf-8"), GRIC_AES_KEY, GRIC_AES_IV)).decode("ascii")


def encrypt_login_password(plain_password: str) -> str:
    """Encrypt login password matching APK com.lynkco.user.utils.AesCrypto (lower hex)."""
    return _aes128_cbc_encrypt(plain_password.encode("utf-8"), LOGIN_PWD_AES_KEY, LOGIN_PWD_AES_IV).hex()


try:
    import requests as _requests
    _HTTP_SESSION = _requests.Session()
except Exception:
    _requests = None
    _HTTP_SESSION = None


def _http_json(
    method: str,
    url: str,
    headers: dict[str, str],
    body_bytes: bytes | None = None,
    timeout: int = 20,
    retries: int = 2,
) -> tuple[int, dict[str, Any]]:
    last_exc: Exception | None = None
    for attempt in range(retries + 1):
        try:
            if _HTTP_SESSION is not None:
                resp = _HTTP_SESSION.request(
                    method=method.upper(),
                    url=url,
                    headers=headers,
                    data=body_bytes,
                    timeout=timeout,
                )
                text = resp.text
                try:
                    return resp.status_code, json.loads(text) if text.strip() else {}
                except Exception:
                    return resp.status_code, {"error": text[:300]}

            req = urllib.request.Request(url, data=body_bytes, headers=headers, method=method.upper())
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read()
                if resp.headers.get("Content-Encoding", "").lower() == "gzip":
                    raw = gzip.decompress(raw)
                text = raw.decode("utf-8", errors="replace")
                return resp.status, json.loads(text) if text.strip() else {}
        except urllib.error.HTTPError as exc:
            raw = exc.read()
            try:
                text = raw.decode("utf-8", errors="replace")
                return exc.code, json.loads(text) if text.strip() else {"error": text}
            except Exception:
                return exc.code, {"error": str(exc), "raw": raw.decode("utf-8", errors="replace")}
        except Exception as exc:
            last_exc = exc
            if attempt < retries:
                time.sleep(0.6 * (attempt + 1))
                continue
            raise
    raise RuntimeError(f"HTTP request failed: {last_exc}")


# ======================== Session Persistence ========================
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
    extra: dict[str, Any] = field(default_factory=dict)

    def ensure_device_ids(self) -> None:
        if not self.uaa_device_id:
            self.uaa_device_id = uuid.uuid4().hex
        if not self.gric_device_id:
            self.gric_device_id = str(uuid.uuid4())

    @classmethod
    def load(cls, path: Path) -> "LynkCoSession":
        if not path.exists():
            s = cls()
            s.ensure_device_ids()
            return s
        data = json.loads(path.read_text(encoding="utf-8"))
        valid = {k: v for k, v in data.items() if k in cls.__dataclass_fields__}
        s = cls(**valid)
        s.ensure_device_ids()
        return s

    def save(self, path: Path) -> None:
        self.ensure_device_ids()
        path.write_text(json.dumps(asdict(self), ensure_ascii=False, indent=2), encoding="utf-8")
        try:
            os.chmod(path, 0o600)
        except Exception:
            pass

    def format_ql_export(self, fmt: str = "json", remark: str = "") -> str:
        self.ensure_device_ids()
        if fmt == "hash":
            parts = [self.uaa_token, self.uaa_refresh_token, self.uaa_device_id]
            if remark:
                parts.append(remark)
            return "#".join(parts)
        data = asdict(self)
        data.pop("extra", None)
        if remark:
            data["remark"] = remark
        return json.dumps(data, ensure_ascii=False, separators=(",", ":"))


# ======================== UAA Signer & Client ========================
def build_uaa_signature(
    method: str,
    url_path: str,
    ts_ms: str | None = None,
    nonce: str | None = None,
    content_type: str = "application/json",
    accept: str = "*/*",
) -> tuple[dict[str, str], str]:
    ts_ms = ts_ms or str(_now_ms())
    nonce = nonce or str(uuid.uuid4())
    hdr = {
        "X-Ca-Key": UAA_APP_KEY,
        "X-Ca-Timestamp": ts_ms,
        "X-Ca-Nonce": nonce,
        "X-Ca-Signature-Method": UAA_SIG_METHOD,
    }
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

    parts = [method.upper(), accept, "", content_type, ""]
    for k in UAA_SIGN_ORDER:
        parts.append(f"{k}:{hdr[k]}")
    parts.append(signed_path)
    sts = "\n".join(parts)
    sig = base64.b64encode(hmac.new(UAA_APP_SECRET, sts.encode("utf-8"), hashlib.sha256).digest()).decode("ascii")
    out = dict(hdr)
    out["X-Ca-Signature-Headers"] = UAA_SIG_HEADERS_VALUE
    out["X-Ca-Signature"] = sig
    out["Content-Type"] = content_type
    out["Accept"] = accept
    return out, sts


def build_native_uaa_signature(
    method: str,
    url_path: str,
    token: str = "",
    body_bytes: bytes | None = None,
    ts_ms: str | None = None,
    nonce: str | None = None,
    rfc1123_date: str | None = None,
) -> tuple[dict[str, str], str]:
    upper_method = method.upper()
    ts_ms = ts_ms or str(_now_ms())
    nonce = nonce or str(uuid.uuid4())
    rfc1123_date = rfc1123_date or email.utils.formatdate(usegmt=True)
    accept = "application/json; charset=utf-8"
    if body_bytes is not None:
        content_type = "application/json; charset=utf-8"
        content_md5 = base64.b64encode(hashlib.md5(body_bytes).digest()).decode("ascii")
    else:
        content_type = "application/x-www-form-urlencoded; charset=utf-8"
        content_md5 = ""

    signed_map: dict[str, str] = {
        "x-ca-appcode": NATIVE_UAA_APPCODE,
        "x-ca-key": NATIVE_UAA_APP_KEY,
        "x-ca-nonce": nonce,
        "x-ca-timestamp": ts_ms,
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
        "X-Ca-Nonce": nonce,
        "X-Ca-Timestamp": ts_ms,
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


class UAAClient:
    def __init__(self, session: LynkCoSession, debug: bool = False):
        self.session = session
        self.debug = debug

    def request(
        self,
        host: str,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
        extra_headers: dict[str, str] | None = None,
        include_token: bool = True,
    ) -> dict[str, Any]:
        sig_headers, sts = build_uaa_signature(method, path)
        headers: dict[str, str] = {
            "User-Agent": (
                "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 "
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            ),
            "Origin": "https://h5.lynkco.com",
            "Referer": "https://h5.lynkco.com/lynkco3-cordova/index.html",
        }
        headers.update(sig_headers)
        if include_token and self.session.uaa_token:
            headers["token"] = self.session.uaa_token
        if extra_headers:
            headers.update(extra_headers)

        raw_body = None
        if method.upper() != "GET":
            payload_obj = body if body is not None else {}
            raw_body = json.dumps(payload_obj, separators=(",", ":"), ensure_ascii=False).encode("utf-8")

        url = host.rstrip("/") + path
        status, data = _http_json(method, url, headers, raw_body)
        if self.debug:
            print(f"[UAA] {method} {url} -> HTTP {status} | code={data.get('code')}")
        return data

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
            print(f"[UAA-NATIVE] {method} {url} -> HTTP {status} | code={data.get('code')}")
        return data

    def fetch_dynamic_secret(self, scene_code: str = SIGN_IN_SCENE_CODE) -> str:
        res = self.native_request(
            HOST_API_GW_TOC,
            "GET",
            "/app/signature/secret",
            extra_headers={"X-Scene-Code": scene_code},
        )
        data = res.get("data") if isinstance(res.get("data"), dict) else {}
        return str(data.get("secret") or "")

    def sign_in_secured(self) -> dict[str, Any]:
        secret = self.fetch_dynamic_secret(SIGN_IN_SCENE_CODE)
        if secret:
            res = self.native_request(
                HOST_API_GW_TOC,
                "POST",
                "/up/api/v1/user/sign/upgrade/secured",
                body={},
                extra_headers={"use_security": "true"},
                scene_code=SIGN_IN_SCENE_CODE,
                scene_params=SIGN_IN_SCENE_PARAMS,
                dynamic_secret=secret,
            )
            if str(res.get("code")) == "40002":
                secret = self.fetch_dynamic_secret(SIGN_IN_SCENE_CODE)
                if secret:
                    res = self.native_request(
                        HOST_API_GW_TOC,
                        "POST",
                        "/up/api/v1/user/sign/upgrade/secured",
                        body={},
                        extra_headers={"use_security": "true"},
                        scene_code=SIGN_IN_SCENE_CODE,
                        scene_params=SIGN_IN_SCENE_PARAMS,
                        dynamic_secret=secret,
                    )
            if str(res.get("code")) in ("200", "success") or res.get("success") is True:
                return res
        return self.native_request(
            HOST_API_GW_TOC,
            "POST",
            "/up/api/v1/user/sign/upgrade",
            body={},
            extra_headers={"use_security": "true"},
        )

    def supplement_sign(self, date_val: str | int) -> dict[str, Any]:
        """消耗补签卡对指定日期补签（原生 203760416 签名；支持 YYYY-MM-DD 或毫秒时间戳）。"""
        if isinstance(date_val, str):
            d = dt.date.fromisoformat(date_val.strip())
            local_tz = dt.datetime.now().astimezone().tzinfo
            date_ms = int(dt.datetime(d.year, d.month, d.day, 0, 0, 0, tzinfo=local_tz).timestamp() * 1000)
        else:
            date_ms = int(date_val)
        return self.native_request(
            HOST_API_GW_TOC,
            "POST",
            "/up/api/v1/user/sign/supplementSign",
            body={"date": date_ms},
            extra_headers={"use_security": "true"},
        )

    def refresh_uaa_token(self) -> bool:
        if not self.session.uaa_refresh_token:
            return False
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
            self.session.uaa_token = dto["token"]
            self.session.uaa_refresh_token = dto.get("refreshToken") or self.session.uaa_refresh_token
            self.session.uaa_expire_at = int(dto.get("expireAt") or 0)
            self.session.uaa_refresh_expire_at = int(dto.get("refreshExpireAt") or 0)
            return True
        return False

    def ensure_uaa_token(self) -> dict[str, Any]:
        if not self.session.uaa_token:
            raise RuntimeError("缺少 UAA token；请使用 --adb-sync、--token 或 --login 初始化会话。")
        # Refresh proactively if within 3 minutes of expiry
        if self.session.uaa_expire_at and _now_ms() >= (self.session.uaa_expire_at - 180_000):
            self.refresh_uaa_token()
        probe = self.request(HOST_APP_SERVICES, "GET", "/auth/user/info")
        if probe.get("code") == "success":
            return probe
        if self.refresh_uaa_token():
            probe2 = self.request(HOST_APP_SERVICES, "GET", "/auth/user/info")
            if probe2.get("code") == "success":
                return probe2
        raise RuntimeError(f"UAA token 无效且刷新失败: {probe}")

    def get_geetest_config(self) -> dict[str, Any]:
        return self.request(
            HOST_APP_SERVICES,
            "GET",
            "/auth/v1/security/config?type=GEE_TEST_V4",
            extra_headers={"tenantId": "569001643002"},
            include_token=False,
        )

    def validate_geetest_v4(
        self, lot_number: str, pass_token: str, gen_time: str, captcha_output: str
    ) -> dict[str, Any]:
        return self.request(
            HOST_APP_SERVICES,
            "POST",
            "/auth/v1/security/geeTestV4/validate",
            body={
                "lotNumber": lot_number,
                "passToken": pass_token,
                "genTime": gen_time,
                "captchaOutput": captcha_output,
            },
            extra_headers={"tenantId": "569001643002"},
            include_token=False,
        )

    def send_sms(self, mobile: str, challenge_lot_number: str) -> dict[str, Any]:
        return self.request(
            HOST_APP_SERVICES,
            "POST",
            "/auth/login/sliding/sendSms",
            body={"challenge": challenge_lot_number, "mobile": mobile},
            extra_headers={"tenantId": "569001643002"},
            include_token=False,
        )

    def login_sms(self, mobile: str, code: str, device_model: str = "24122RKC7C") -> dict[str, Any]:
        self.session.ensure_device_ids()
        qs = urllib.parse.urlencode({
            "deviceType": "ANDROID",
            "appVersion": "4.3.1",
            "hardwareDeviceId": self.session.uaa_device_id[:16],
            "mobile": mobile,
            "deviceModel": device_model,
            "deviceId": self.session.uaa_device_id,
            "verificationCode": code,
        })
        res = self.request(
            HOST_APP_SERVICES,
            "POST",
            f"/auth/login/mobileCodeLogin?{qs}",
            body={},
            include_token=False,
        )
        data = res.get("data") if isinstance(res.get("data"), dict) else {}
        dto = data.get("centerTokenDto") or {}
        uinfo = data.get("centerUserInfoDto") or {}
        if res.get("code") == "success" and dto.get("token"):
            self.session.uaa_token = dto["token"]
            self.session.uaa_refresh_token = dto.get("refreshToken", "")
            self.session.uaa_expire_at = int(dto.get("expireAt") or 0)
            self.session.uaa_refresh_expire_at = int(dto.get("refreshExpireAt") or 0)
            self.session.account_id = str(uinfo.get("id") or "")
            if self.session.account_id:
                try:
                    self.bind_device()
                except Exception:
                    pass
        return res

    def login_password(
        self, mobile: str, plain_password: str, challenge_lot_number: str, device_model: str = "24122RKC7C"
    ) -> dict[str, Any]:
        self.session.ensure_device_ids()
        qs = urllib.parse.urlencode({
            "username": mobile.strip(),
            "password": encrypt_login_password(plain_password),
            "challenge": challenge_lot_number.strip(),
            "appVersion": "4.3.1",
            "hardwareDeviceId": self.session.uaa_device_id[:16],
            "deviceType": "ANDROID",
            "deviceId": self.session.uaa_device_id,
            "deviceModel": device_model,
        })
        res = self.request(
            HOST_APP_SERVICES,
            "POST",
            f"/auth/login/sliding/login?{qs}",
            body={},
            extra_headers={"certifyId": ""},
            include_token=False,
        )
        data = res.get("data") if isinstance(res.get("data"), dict) else {}
        dto = data.get("centerTokenDto") or {}
        uinfo = data.get("centerUserInfoDto") or {}
        if res.get("code") == "success" and dto.get("token"):
            self.session.uaa_token = dto["token"]
            self.session.uaa_refresh_token = dto.get("refreshToken", "")
            self.session.uaa_expire_at = int(dto.get("expireAt") or 0)
            self.session.uaa_refresh_expire_at = int(dto.get("refreshExpireAt") or 0)
            self.session.account_id = str(uinfo.get("id") or "")
            if self.session.account_id:
                try:
                    self.bind_device()
                except Exception:
                    pass
        return res

    def bind_device(self) -> dict[str, Any]:
        self.session.ensure_device_ids()
        return self.request(
            HOST_APP_SERVICES,
            "POST",
            "/auth/device/bind",
            body={
                "accountId": self.session.account_id,
                "device": self.session.uaa_device_id,
                "deviceType": "Android",
            },
        )

    def get_oauth_access_code(self) -> str:
        res = self.request(HOST_APP_SERVICES, "GET", "/auth/oauth2/access-code?scope=openid&state=vehiclenet")
        code = ((res.get("data") or {}).get("accessCode")) if isinstance(res.get("data"), dict) else None
        if not code:
            raise RuntimeError(f"获取 OAuth2 accessCode 失败: {res}")
        return str(code)

    # ---------------- 账号任务、探索文章、分享热爱、自动评论 ----------------
    def get_energy_tasks(self) -> dict[str, Any]:
        return self.request(HOST_API_GW_TOC, "GET", "/up/api/v1/user/collection/detail/energy")

    def get_point_tasks(self) -> dict[str, Any]:
        return self.request(HOST_API_GW_TOC, "GET", "/up/api/v1/user/collection/detail/point")

    def get_task_status(self, task_id: int | str) -> dict[str, Any]:
        return self.request(HOST_API_GW_TOC, "GET", f"/up/api/v1/user/task/status?taskId={task_id}")

    def get_explore_articles(self, page_num: int = 1, page_size: int = 10) -> list[dict[str, Any]]:
        res = self.request(
            HOST_API_GW_TOC,
            "GET",
            f"/app/explore/home-page/v3/list?pageNum={page_num}&pageSize={page_size}",
        )
        items = ((res.get("data") or {}).get("queryResult") or {}).get("items")
        return items if isinstance(items, list) else []

    def get_article_detail(self, article_id: str) -> dict[str, Any]:
        res = self.request(
            HOST_API_GW_TOC,
            "GET",
            f"/app/explore/home-page/article/content/{article_id}?typeCode=content",
        )
        inner = (res.get("data") or {}).get("data")
        return inner if isinstance(inner, dict) else {}

    def query_article_comments(self, article_id: str, page_no: int = 1, page_size: int = 10) -> dict[str, Any]:
        return self.request(
            HOST_API_GW_TOC,
            "GET",
            f"/app/explore/home-page/comments/all/query?typeCode=content&relaCode={article_id}&pageNo={page_no}&pageSize={page_size}&pageType=2",
        )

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

    def pick_random_explore_article(self, page_size: int = 20) -> dict[str, Any]:
        for page_num in (1, 2):
            items = self.get_explore_articles(page_num=page_num, page_size=page_size)
            valid = self.filter_valid_explore_articles(items)
            if valid:
                return random.choice(valid)
        raise RuntimeError("未能从 /app/explore/home-page/v3/list 获取到有效文章列表")

    def auto_share_article(self, article_id: str | None = None) -> dict[str, Any]:
        picked_title = ""
        if not article_id:
            picked = self.pick_random_explore_article(page_size=20)
            article_id = str(picked["id"]).strip()
            picked_title = str(picked.get("title") or "").strip()

        deep = f"lynkco://wx/?routeUrl=/pages/exploration/article/index.js?id={article_id}"
        share_url = (
            f"https://h5.lynkco.com/app-h5/dist/web/pages/exploration/article/index.html"
            f"?id={article_id}&isShare={urllib.parse.quote(deep, safe='')}"
        )
        risk_info = json.dumps(
            {
                "openTimeStamp": _now_ms(),
                "shareContentType": 1,
                "shareContentURL": share_url,
            },
            separators=(",", ":"),
            ensure_ascii=False,
        )
        share_code_res = self.request(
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
        share_code = str(share_code_res.get("data") or "") if share_code_res.get("code") == "success" else ""
        payload = {
            "businessNo": str(article_id),
            "eventData": {"firstClassification": "文章", "secondClassification": ""},
        }
        report_99 = self.request(
            HOST_API_GW_TOC,
            "POST",
            "/app/v1/task/reporting?type=99",
            body=payload,
        )
        counting_add = self.request(
            HOST_API_GW_TOC,
            "POST",
            f"/app/explore/home-page/article/countingservice/add?itemId={article_id}&types=ShareCount",
            body={},
        )
        share_view_res: dict[str, Any] = {}
        if share_code:
            # 模拟分享链接被他人浏览，触发「分享热爱」“当日被浏览”奖励条件
            share_view_res = self.request(
                HOST_API_GW_TOC,
                "POST",
                f"/app/v1/task/shareReporting?shareCode={urllib.parse.quote(share_code, safe='')}",
                body=payload,
                include_token=False,
            )
        return {
            "article_id": article_id,
            "article_title": picked_title,
            "share_code": share_code,
            "get_share_code": share_code_res,
            "report_type_99": report_99,
            "counting_add": counting_add,
            "share_view_reporting": share_view_res,
        }

    def auto_comment_article(self, content: str, article_id: str | None = None) -> dict[str, Any]:
        content = content.strip()
        if not content or content.lower() == "auto":
            content = random.choice(self.DEFAULT_COMMENT_POOL)
        picked: dict[str, Any] | None = None
        if not article_id:
            picked = self.pick_random_explore_article(page_size=20)
            article_id = str(picked["id"]).strip()

        detail = self.get_article_detail(str(article_id))
        author_id = str(detail.get("authorId") or (picked or {}).get("authorId") or "")
        cover = str(detail.get("videoCover") or detail.get("coverUrl") or (picked or {}).get("coverImage") or "")
        title = str(detail.get("title") or (picked or {}).get("title") or "")
        body = {
            "content": content,
            "insideMessage": {
                "accountId": author_id,
                "param": {
                    "contentType": "文章",
                    "contentTitle": content[:50],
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
        res = self.request(HOST_API_GW_TOC, "POST", path, body=body)
        return {"article_id": article_id, "article_title": title, "content": content, "response": res}

    def delete_comment(self, comment_id: str, type_code: str = "content") -> dict[str, Any]:
        return self.request(
            HOST_API_GW_TOC,
            "DELETE",
            f"/app/explore/home-page/v3/comment/delete?commentId={comment_id}&typeCode={type_code}",
        )

    # ---------------- 领地伙伴查询与自动到店打卡 ----------------
    def get_partner_clockin_rule_active(self) -> bool:
        res = self.request(HOST_API_GW_TOC, "GET", "/app/evaluate/partner/clockIn/rule/active", include_token=False)
        return res.get("code") == "success" and bool(res.get("data"))

    def get_partner_list(self, page_num: int = 1, page_size: int = 10) -> list[dict[str, Any]]:
        res = self.request(
            HOST_API_GW_TOC,
            "GET",
            f"/app/explore/partner/list?pageNum={page_num}&pageSize={page_size}",
            include_token=False,
        )
        items = (res.get("data") or {}).get("items")
        return items if isinstance(items, list) else []

    def get_partner_detail(self, hb_id: str) -> dict[str, Any]:
        res = self.request(
            HOST_API_GW_TOC,
            "GET",
            f"/app/explore/partner/detail?hbId={urllib.parse.quote(str(hb_id), safe='')}",
            include_token=False,
        )
        data = res.get("data")
        return data if isinstance(data, dict) else {}

    def check_partner_clockin_rule(self, hb_id: str) -> dict[str, Any]:
        return self.request(
            HOST_API_GW_TOC,
            "GET",
            f"/app/evaluate/partner/clockIn/rule/check?hbId={urllib.parse.quote(str(hb_id), safe='')}",
        )

    def get_partner_eval_contacts(self, contact_code_status: int = 1) -> list[dict[str, Any]]:
        res = self.request(
            HOST_API_GW_TOC,
            "GET",
            f"/app/evaluate/partner/contact?contactCodeStatus={contact_code_status}",
            include_token=False,
        )
        data = res.get("data")
        return data if isinstance(data, list) else []

    def auto_partner_clockin(
        self,
        hb_id: str | None = None,
        content: str = "环境不错，领克车主到店打卡体验很好！",
        c_amount: int = 0,
    ) -> dict[str, Any]:
        if not self.get_partner_clockin_rule_active():
            raise RuntimeError("当前无进行中的领地伙伴打卡活动 (/app/evaluate/partner/clockIn/rule/active = false)")

        chosen_id = str(hb_id).strip() if hb_id else ""
        check_res: dict[str, Any] = {}
        if not chosen_id:
            partners = self.get_partner_list(page_num=1, page_size=10)
            if not partners:
                raise RuntimeError("未能从 /app/explore/partner/list 获取领地伙伴列表")
            for p in partners:
                pid = str(p.get("hbId") or "")
                if not pid:
                    continue
                chk = self.check_partner_clockin_rule(pid)
                cdata = chk.get("data") if isinstance(chk.get("data"), dict) else {}
                if chk.get("code") == "success" and cdata.get("available"):
                    chosen_id = pid
                    check_res = chk
                    break
            if not chosen_id:
                chosen_id = str(partners[0].get("hbId") or "")
                check_res = self.check_partner_clockin_rule(chosen_id)
        else:
            check_res = self.check_partner_clockin_rule(chosen_id)

        detail = self.get_partner_detail(chosen_id)
        if not detail:
            raise RuntimeError(f"获取领地伙伴详情失败: hbId={chosen_id}")

        hb_name = str(detail.get("hbName") or "")
        lon = str(detail.get("longitude") or "")
        lat = str(detail.get("latitude") or "")
        city = str(detail.get("city") or "")
        city_code = str(detail.get("cityCode") or "")
        province = str(detail.get("province") or "")
        province_code = str(detail.get("provinceCode") or "")

        contacts = self.get_partner_eval_contacts(1)
        dimensions = [dict(c, score=100) for c in contacts]

        qr_url = (
            "https://h5.lynkco.com/app-h5/dist/web/pages/club/partners/publishEval/page-publish-eval.html"
            f"?isSign=1&id={chosen_id}&scanType=5"
        )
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
            "content": content,
            "dimensions": dimensions,
            "latitude": lat,
            "longitude": lon,
            "city": city,
            "cityCode": city_code,
            "province": province,
            "provinceCode": province_code,
            "cAmount": int(c_amount),
        }
        res = self.request(
            HOST_API_GW_TOC,
            "POST",
            "/app/evaluate/partner/clockIn",
            body=payload,
            extra_headers={
                "use_security": "true",
                "risk_type": "3",
                "risk_request_info": risk_info,
            },
        )
        return {
            "hb_id": chosen_id,
            "hb_name": hb_name,
            "rule_check": check_res,
            "response": res,
        }

    # ---------------- 领券中心扫描与免费优惠券一键拉取 ----------------
    def get_coupon_types(self) -> list[dict[str, Any]]:
        res = self.request(HOST_API_GW_TOC, "POST", "/app/coupon/type/list", body={})
        data = res.get("data")
        return data if isinstance(data, list) else []

    def list_coupons(
        self,
        coupon_type: int | None = None,
        flag_of_recommend: bool = False,
        sort_type: int = 1,
        page_no: int = 1,
        page_size: int = 20,
        next_cursor: str | None = None,
    ) -> dict[str, Any]:
        params = [f"sortType={sort_type}"]
        if flag_of_recommend or coupon_type == -1:
            params.append("flagOfRecommend=true")
        elif coupon_type is not None:
            params.append(f"couponType={coupon_type}")
        params.extend([f"pageNo={page_no}", f"pageSize={page_size}", "backgroundUrlVersion=2"])
        if next_cursor and page_no > 1:
            params.append(f"nextCursor={urllib.parse.quote(str(next_cursor), safe='')}")
        res = self.request(HOST_API_GW_TOC, "POST", f"/app/coupon/list?{'&'.join(params)}", body={})
        return res.get("data") if isinstance(res.get("data"), dict) else {}

    def fetch_all_center_coupons(self) -> list[dict[str, Any]]:
        by_id: dict[str, dict[str, Any]] = {}

        def _collect_query(coupon_type: int | None, flag_rec: bool, sort_type: int) -> None:
            page_no = 1
            cursor = None
            while page_no <= 10:
                page_data = self.list_coupons(
                    coupon_type=coupon_type,
                    flag_of_recommend=flag_rec,
                    sort_type=sort_type,
                    page_no=page_no,
                    page_size=20,
                    next_cursor=cursor,
                )
                rows = page_data.get("data") or []
                for item in rows:
                    cid = str(item.get("id") or "")
                    if cid and cid not in by_id:
                        by_id[cid] = item
                cursor = page_data.get("nextCursor")
                total = int(page_data.get("total") or 0)
                if not rows or page_no * 20 >= total:
                    break
                page_no += 1

        _collect_query(None, True, 3)
        for cat in self.get_coupon_types():
            if int(cat.get("couponCount") or 0) > 0 and cat.get("id") is not None:
                _collect_query(int(cat["id"]), False, 1)
        return list(by_id.values())

    def get_coupon_detail(self, coupon_id: int | str) -> dict[str, Any]:
        res = self.request(
            HOST_API_GW_TOC,
            "POST",
            f"/app/coupon/detail?couponId={coupon_id}&backgroundUrlVersion=2",
            body={},
        )
        return res.get("data") if isinstance(res.get("data"), dict) else {}

    def receive_coupon(self, coupon_id: int | str, coupon_code: str) -> dict[str, Any]:
        return self.request(
            HOST_API_GW_TOC,
            "POST",
            f"/app/coupon/receive?couponId={coupon_id}&couponCode={urllib.parse.quote(str(coupon_code), safe='')}",
            body={},
        )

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

    def get_task_status_map(self) -> dict[str, bool]:
        status_map: dict[str, bool] = {}
        for resp in (self.get_energy_tasks(), self.get_point_tasks()):
            cats = (resp.get("data") or {}).get("catalogueList") if isinstance(resp.get("data"), dict) else None
            if not isinstance(cats, list):
                continue
            for cat in cats:
                for t in cat.get("taskList") or []:
                    name = str(t.get("taskName") or "").strip()
                    done = int(t.get("taskStatus") or 0) == 1
                    if name:
                        status_map[name] = status_map.get(name, False) or done
        return status_map

    @classmethod
    def resolve_comment_pool(cls, raw_text: str = "", comment_file: Path | None = None) -> list[str]:
        parts: list[str] = []
        if comment_file and comment_file.exists():
            parts.append(comment_file.read_text(encoding="utf-8"))
        if raw_text and raw_text.strip() and raw_text.strip().lower() != "auto":
            parts.append(raw_text)
        lines: list[str] = []
        for p in parts:
            for row in p.splitlines():
                for seg in row.split("||"):
                    s = seg.strip()
                    if s:
                        lines.append(s)
        return lines or list(cls.DEFAULT_COMMENT_POOL)

    def run_daily_tasks(
        self,
        enable_sign: bool = True,
        enable_share: bool = True,
        enable_comment: bool = False,
        comment_pool: list[str] | None = None,
        enable_partner: bool = True,
        partner_id: str | None = None,
        enable_coupons: bool = True,
        dry_run: bool = False,
    ) -> dict[str, Any]:
        """一键幂等执行全套每日任务（签到 + 分享热爱 + 可选评论 + 领地伙伴打卡 + 免费领券）。"""
        summary: dict[str, Any] = {}
        if enable_sign:
            sday = self.request(HOST_API_GW_TOC, "GET", "/up/api/v1/user/sign/day/info")
            sdata = sday.get("data") if isinstance(sday.get("data"), dict) else {}
            if int(sdata.get("signStatus") or 0) == 1:
                summary["sign"] = {"status": "skipped", "message": f"今日 ({sdata.get('date', '')}) 已签到"}
            elif dry_run:
                summary["sign"] = {"status": "skipped", "message": "[dry-run] 今日尚未签到，模拟跳过"}
            else:
                res = self.sign_in_secured()
                ok = str(res.get("code")) in ("200", "success") or res.get("success") is True
                summary["sign"] = {"status": "ok" if ok else "failed", "response": res}

        tmap = self.get_task_status_map() if (enable_share or enable_comment or enable_partner) else {}

        if enable_share:
            if any("分享热爱" in k and v for k, v in tmap.items()):
                summary["share"] = {"status": "skipped", "message": "今日「分享热爱」已完成"}
            elif dry_run:
                summary["share"] = {"status": "skipped", "message": "[dry-run] 模拟跳过分享热爱"}
            else:
                out = self.auto_share_article()
                rep_ok = (out.get("report_type_99") or {}).get("code") == "success"
                view_ok = (out.get("share_view_reporting") or {}).get("code") == "success"
                summary["share"] = {"status": "ok" if (rep_ok and view_ok) else "failed", "detail": out}

        if enable_comment:
            if any("评论" in k and v for k, v in tmap.items()):
                summary["comment"] = {"status": "skipped", "message": "今日评论任务已完成"}
            elif dry_run:
                summary["comment"] = {"status": "skipped", "message": "[dry-run] 模拟跳过随机文章评论"}
            else:
                text = random.choice(comment_pool or list(self.DEFAULT_COMMENT_POOL))
                out = self.auto_comment_article(text)
                code_str = str((out.get("response") or {}).get("code") or "")
                st = "ok" if code_str == "success" else ("warn" if "validate" in code_str else "failed")
                summary["comment"] = {"status": st, "detail": out}

        if enable_partner:
            if any("领地" in k and "打卡" in k and v for k, v in tmap.items()):
                summary["partner_clockin"] = {"status": "skipped", "message": "今日「打卡领地伙伴」已完成"}
            elif dry_run:
                summary["partner_clockin"] = {"status": "skipped", "message": "[dry-run] 模拟跳过领地伙伴打卡"}
            else:
                try:
                    out = self.auto_partner_clockin(partner_id or None)
                    resp = out.get("response") or {}
                    code_str = str(resp.get("code") or "")
                    if code_str in ("success", "200") or resp.get("success"):
                        st = "ok"
                    elif "validate" in code_str:
                        st = "warn"
                    else:
                        st = "failed"
                    summary["partner_clockin"] = {"status": st, "detail": out}
                except Exception as exc:
                    summary["partner_clockin"] = {"status": "skipped", "message": str(exc)}

        if enable_coupons:
            out = self.auto_pull_free_coupons(dry_run=dry_run)
            summary["coupons"] = {"status": "ok" if out.get("claimed_count") else "skipped", "detail": out}

        return summary

    def auto_pull_free_coupons(self, dry_run: bool = False) -> dict[str, Any]:
        items = self.fetch_all_center_coupons()
        eligible: list[dict[str, Any]] = []
        skipped_paid: list[dict[str, Any]] = []
        claimed: list[dict[str, Any]] = []
        failed: list[dict[str, Any]] = []

        for item in items:
            if int(item.get("couponGetType") or 0) == 2 or int(item.get("integralNumber") or 0) > 0:
                skipped_paid.append({
                    "id": item.get("id"),
                    "name": item.get("couponProductName"),
                    "points": item.get("integralNumber"),
                })
                continue
            if not self.is_free_claimable_coupon(item):
                continue
            eligible.append(item)
            if dry_run:
                continue
            cid = item.get("id")
            ccode = str(item.get("couponCode") or "")
            res = self.receive_coupon(cid, ccode)
            entry = {
                "id": cid,
                "name": item.get("couponProductName"),
                "category": item.get("couponTypeName"),
                "value": item.get("showInterestsDesc"),
                "code": res.get("code"),
                "message": res.get("message"),
            }
            if res.get("code") == "success":
                claimed.append(entry)
            else:
                failed.append(entry)

        return {
            "scanned_total": len(items),
            "free_eligible_count": len(eligible),
            "skipped_paid_count": len(skipped_paid),
            "claimed_count": len(claimed),
            "failed_count": len(failed),
            "claimed": claimed,
            "failed": failed,
        }


# ======================== GRIC v2.1 Signer & Client ========================
def build_gric_signature(
    method: str,
    url: str,
    headers: dict[str, str],
    body_json: str | None = None,
) -> tuple[str, str]:
    """
    Exact Python implementation of com.geely.snc.network.http.biz.utils.GLSignatureCalculator.computeSignature.
    Returns (base64_hmac_sha256, string_to_sign).
    """
    # 1. Signed headers sorted by lowercase key
    hdr_items = []
    for k, v in headers.items():
        lk = k.lower()
        if lk in GRIC_TO_BE_SIGNED_HEADERS and v is not None:
            if lk == "authorization" and v == "":
                continue
            hdr_items.append((lk, str(v)))
    hdr_items.sort(key=lambda item: item[0])
    s_hdr = "".join(f"{k}:{v}\n" for k, v in hdr_items)

    # 2. Path & query string after ".com"
    idx_com = url.find(".com")
    after_com = url[idx_com + 4 :] if idx_com != -1 else urllib.parse.urlsplit(url).path
    q_part = ""
    if "?" in after_com:
        path, qs = after_com.split("?", 1)
        kv: dict[str, str] = {}
        for seg in qs.split("&"):
            if "=" in seg:
                qk, qv = seg.split("=", 1)
                kv[qk] = qv
        pairs = []
        for qk in sorted(kv):
            qv = kv[qk].replace("*", "%2A").replace("%2F", "/").replace("%3F", "?")
            pairs.append(f"{qk}={qv}")
        if pairs:
            q_part = "&".join(pairs) + "\n"
    else:
        path = after_com

    # 3. Body MD5 (when JSON body present)
    b_part = ""
    if body_json is not None:
        ct = ""
        for k, v in headers.items():
            if k.lower() == "content-type":
                ct = v.lower()
                break
        if "application/json" in ct:
            canon = json.dumps(json.loads(body_json), separators=(",", ":"), ensure_ascii=False)
            md5_digest = hashlib.md5(canon.encode("utf-8")).digest()
            b_part = base64.b64encode(md5_digest).decode("ascii") + "\n"

    sts = f"{s_hdr}{q_part}{b_part}{method.upper()}\n{path}"
    sig = base64.b64encode(hmac.new(GRIC_APP_SECRET, sts.encode("utf-8"), hashlib.sha256).digest()).decode("ascii")
    return sig, sts


class GRICClient:
    def __init__(self, session: LynkCoSession, uaa: UAAClient, debug: bool = False):
        self.session = session
        self.uaa = uaa
        self.debug = debug

    def _base_headers(
        self,
        vin: str | None = None,
        series_code: str | None = None,
        tsp_platform: str | int | None = None,
        include_auth: bool = True,
    ) -> dict[str, str]:
        self.session.ensure_device_ids()
        h: dict[str, str] = {
            "X-TENANT-ID": "LYNKCO",
            "X-PLATFORM": "Android",
            "X-SALES-PLATFORM": "LYNKCO",
            "X-DEVICE-BRAND": "xiaomi",
            "X-DEVICE-MODEL": "24122RKC7C",
            "X-DEVICE-OS-VERSION": "Android 15 (API 35)",
            "X-APP-VERSION": "4.3.1",
            "X-APP-ID": GRIC_APP_ID,
            "ACCEPT": "application/json; charset=UTF-8",
            "Content-Type": "application/json; charset=UTF-8",
            "ACCEPT-LANGUAGE": "zh_CN",
            "X-API-SIGNATURE-VERSION": GRIC_SIGN_VERSION,
            "X-API-SIGNATURE-NONCE": str(uuid.uuid4()),
            "X-TIMESTAMP": str(_now_ms()),
            "X-DEVICE-ID": self.session.gric_device_id,
            "User-Agent": "okhttp/3.12.6",
        }
        if include_auth and self.session.gric_access_token:
            h["AUTHORIZATION"] = self.session.gric_access_token
        if vin:
            h["X-VEHICLE-IDENTIFIER"] = aes_encrypt_vin(vin)
            h["X-VEHICLE-BRAND"] = "LYNKCO"
            if series_code:
                h["X-VEHICLE-SERIES"] = base64.b64encode(series_code.encode("utf-8")).decode("ascii")
            if tsp_platform is not None:
                h["X-TSP-PLATFORM"] = str(tsp_platform)
        return h

    def request(
        self,
        method: str,
        url: str,
        body: dict[str, Any] | None = None,
        vin: str | None = None,
        series_code: str | None = None,
        tsp_platform: str | int | None = None,
        include_auth: bool = True,
    ) -> dict[str, Any]:
        headers = self._base_headers(
            vin=vin,
            series_code=series_code,
            tsp_platform=tsp_platform,
            include_auth=include_auth,
        )
        body_json = json.dumps(body, separators=(",", ":"), ensure_ascii=False) if body is not None else None
        sig, _ = build_gric_signature(method, url, headers, body_json=body_json)
        headers["X-SIGNATURE"] = sig
        raw_body = body_json.encode("utf-8") if body_json is not None else None
        status, data = _http_json(method, url, headers, raw_body)
        if self.debug:
            print(f"[GRIC] {method} {url} -> HTTP {status} | code={data.get('code')} msg={data.get('msg')}")
        return data

    def _apply_token_data(self, data: dict[str, Any]) -> None:
        self.session.gric_access_token = data["accessToken"]
        self.session.gric_refresh_token = data.get("refreshToken") or self.session.gric_refresh_token
        self.session.gric_expire_at = int(data.get("accessExpiresTimestamp") or 0)
        claims = _decode_jwt_payload(self.session.gric_access_token)
        if claims.get("userId"):
            self.session.gric_user_id = str(claims["userId"])
        if claims.get("deviceId"):
            self.session.gric_device_id = str(claims["deviceId"])

    def exchange_from_uaa(self) -> bool:
        access_code = self.uaa.get_oauth_access_code()
        res = self.request(
            "POST",
            f"{GRIC_HOST_AUTH}/ms-midground-user/api/v1.0/user/auth/get/token",
            body={"authCode": access_code, "identityType": "1"},
            include_auth=False,
        )
        data = res.get("data") if isinstance(res.get("data"), dict) else {}
        if str(res.get("code")) == "0" and data.get("accessToken"):
            self._apply_token_data(data)
            return True
        return False

    def refresh_gric_token(self) -> bool:
        if not self.session.gric_refresh_token:
            return False
        res = self.request(
            "POST",
            f"{GRIC_HOST_AUTH}/ms-midground-user/api/v1.0/user/auth/refresh/token",
            body={"refreshToken": self.session.gric_refresh_token},
            include_auth=bool(self.session.gric_access_token),
        )
        data = res.get("data") if isinstance(res.get("data"), dict) else {}
        if str(res.get("code")) == "0" and data.get("accessToken"):
            self._apply_token_data(data)
            return True
        return False

    def ensure_gric_token(self) -> None:
        if self.session.gric_access_token:
            claims = _decode_jwt_payload(self.session.gric_access_token)
            exp_ms = int(claims.get("exp", 0)) * 1000 or self.session.gric_expire_at
            # Keep deviceId consistent with JWT if present
            if claims.get("deviceId"):
                self.session.gric_device_id = str(claims["deviceId"])
            if not exp_ms or _now_ms() < (exp_ms - 300_000):
                return
            if self.refresh_gric_token():
                return
        if not self.exchange_from_uaa():
            raise RuntimeError("无法换取或刷新 GRIC JWT token。")


# ======================== ADB Root Session Sync ========================
def _adb_su(target: str | None, cmd: str) -> bytes:
    base = ["adb"]
    if target:
        base.extend(["-s", target])
    base.extend(["shell", f"su -c '{cmd}'"])
    proc = subprocess.run(base, capture_output=True, check=False)
    if proc.returncode != 0:
        raise RuntimeError(f"ADB 命令失败 ({proc.returncode}): {proc.stderr.decode('utf-8', 'replace')}")
    return proc.stdout


def sync_session_from_adb(session: LynkCoSession, target: str | None) -> dict[str, str]:
    """Pull live UAA token, GRIC JWT, and device UUIDs from a rooted device with com.lynkco.customer logged in."""
    info: dict[str, str] = {}
    sp_out = _adb_su(
        target,
        "grep -h user_business_token /data/user/0/com.lynkco.customer/shared_prefs/c_*_app_vars.xml 2>/dev/null || true",
    ).decode("utf-8", "replace")
    m_tok = re.search(r'name="user_business_token">([^<]+)<', sp_out)
    if m_tok:
        session.uaa_token = m_tok.group(1).strip()
        info["uaa_token"] = session.uaa_token

    m_acc = _adb_su(
        target,
        "grep -h user_business_id /data/user/0/com.lynkco.customer/shared_prefs/c_*_app_vars.xml 2>/dev/null || true",
    ).decode("utf-8", "replace")
    acc_hit = re.search(r'name="user_business_id">([^<]+)<', m_acc)
    if acc_hit:
        session.account_id = acc_hit.group(1).strip()
        info["account_id"] = session.account_id

    # Pull GRIC tokens & UUID from MMKV binary files cleanly using Printable ASCII scan
    mod_login = _adb_su(target, "cat /data/user/0/com.lynkco.customer/files/mmkv/MOD_LOGIN 2>/dev/null || true")
    jwts = re.findall(rb"eyJ[A-Za-z0-9_-]+\.eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+", mod_login)
    for raw_j in jwts:
        j = raw_j.decode("ascii", "ignore")
        claims = _decode_jwt_payload(j)
        if claims.get("typ") == "Bearer":
            session.gric_access_token = j
            session.gric_expire_at = int(claims.get("exp", 0)) * 1000
            if claims.get("deviceId"):
                session.gric_device_id = str(claims["deviceId"])
            if claims.get("userId"):
                session.gric_user_id = str(claims["userId"])
            info["gric_access_token"] = j[:40] + "..."
        elif claims.get("typ") == "Refresh":
            session.gric_refresh_token = j
            info["gric_refresh_token"] = j[:40] + "..."

    one_sdk = _adb_su(target, "cat /data/user/0/com.lynkco.customer/files/mmkv/ONE_SDK_NETWORK 2>/dev/null || true")
    m_uuid = re.search(rb"UUID%\$([0-9a-fA-F-]{36})", one_sdk)
    if m_uuid:
        session.gric_device_id = m_uuid.group(1).decode("ascii")
        info["gric_device_id"] = session.gric_device_id

    swx = _adb_su(target, "cat /data/user/0/com.lynkco.customer/files/mmkv/swx_user_data 2>/dev/null || true")
    m_dev = re.search(rb"([0-9a-f]{32})", swx)
    if m_dev:
        session.uaa_device_id = m_dev.group(1).decode("ascii")
        info["uaa_device_id"] = session.uaa_device_id

    # Check if UAA refreshToken exists inside shared_prefs XMLs
    sp_ref = _adb_su(
        target,
        "grep -hoE 'bearer[0-9a-f-]{36}' /data/user/0/com.lynkco.customer/shared_prefs/*.xml /data/user/0/com.lynkco.customer/files/mmkv/* 2>/dev/null || true",
    ).decode("utf-8", "replace")
    bearers = [b.strip() for b in sp_ref.splitlines() if b.strip().startswith("bearer")]
    for b in bearers:
        if b != session.uaa_token:
            session.uaa_refresh_token = b
            info["uaa_refresh_token"] = b
            break

    return info


# ======================== Data Collection Pipeline ========================
def collect_all(
    uaa: UAAClient,
    gric: GRICClient,
    include_capabilities: bool = False,
    do_sign: bool = False,
    include_gric: bool = True,
) -> dict[str, Any]:
    now = dt.datetime.now()
    collected_at = now.isoformat(timespec="seconds")

    # 1. Ensure UAA session valid (probe returns /auth/user/info)
    user_info = uaa.ensure_uaa_token()

    # 2. Personal & Member & Energy & Sign-in & Task APIs (UAA)
    car_owner = uaa.request(HOST_APP_SERVICES, "GET", "/app/setUp/check/car/owner")
    all_count = uaa.request(HOST_API_GW_TOC, "GET", "/app/setUp/all/count")
    member_info = uaa.request(HOST_API_GW_TOC, "GET", "/app/member/service/memberInFo")
    my_energy = uaa.request(HOST_API_GW_TOC, "GET", "/app/energy/myEnergy")
    energy_expire = uaa.request(HOST_API_GW_TOC, "GET", "/app/energy/expire")
    my_growth = uaa.request(HOST_API_GW_TOC, "GET", "/app/energy/my/growth")

    sign_day = uaa.request(HOST_API_GW_TOC, "GET", "/up/api/v1/user/sign/day/info")
    if do_sign and isinstance(sign_day.get("data"), dict) and sign_day["data"].get("signStatus") == 0:
        sign_action = uaa.sign_in_secured()
        sign_day = uaa.request(HOST_API_GW_TOC, "GET", "/up/api/v1/user/sign/day/info")
    else:
        sign_action = None

    last_day = calendar.monthrange(now.year, now.month)[1]
    sign_calendar = uaa.request(
        HOST_API_GW_TOC,
        "POST",
        "/up/api/v1/user/sign/sign/info",
        body={
            "startDate": f"{now.year:04d}-{now.month:02d}-01",
            "endDate": f"{now.year:04d}-{now.month:02d}-{last_day:02d}",
        },
    )
    continue_days = uaa.request(HOST_API_GW_TOC, "GET", "/up/api/v1/userReward/getContinueDaysAndSignCard")
    task_list = uaa.request(HOST_API_GW_TOC, "GET", "/up/api/v1/userReward/getTaskList")
    col_energy = uaa.request(HOST_API_GW_TOC, "GET", "/up/api/v1/user/collection/detail/energy")
    col_point = uaa.request(HOST_API_GW_TOC, "GET", "/up/api/v1/user/collection/detail/point")

    # 3. Ensure GRIC session valid & collect vehicle cloud APIs (optional when --no-gric)
    vehicles_collected: list[dict[str, Any]] = []
    if include_gric:
        gric.ensure_gric_token()
        fav_resp = gric.request(
            "GET",
            f"{GRIC_HOST_AUTH}/ms-vehicle-core/api/v1.0/vehicle/favorite-vehicles",
        )
        vehicles_raw = fav_resp.get("data") if isinstance(fav_resp.get("data"), list) else []
    else:
        vehicles_raw = []

    for v in vehicles_raw:
        vin = v.get("vin")
        if not vin:
            continue
        series_code = v.get("seriesCode") or "BX11-B1"
        tsp_platform = v.get("tspPlatform") if v.get("tspPlatform") is not None else 2
        tsp_host = (v.get("tspHost") or GRIC_HOST_DEFAULT_TSP).rstrip("/")

        v_detail = gric.request(
            "GET",
            f"{tsp_host}/ms-vehicle-account/api/v1.0/vehicle-detail?os=1",
            vin=vin,
            series_code=series_code,
            tsp_platform=tsp_platform,
        )
        v_status = gric.request(
            "GET",
            f"{tsp_host}/ms-vehicle-status/api/v2.0/vehicle/status/latest?latest=&target=new",
            vin=vin,
            series_code=series_code,
            tsp_platform=tsp_platform,
        )
        v_msg_count = gric.request(
            "GET",
            f"{tsp_host}/ms-app-message-center/api/v2.0/car/message/messageCount",
            vin=vin,
            series_code=series_code,
            tsp_platform=tsp_platform,
        )
        v_msg_alarms = gric.request(
            "POST",
            f"{tsp_host}/ms-app-message-center/api/v2.0/car/message/list",
            body={"pageNum": 1, "pageSize": 20, "msgType": 1},
            vin=vin,
            series_code=series_code,
            tsp_platform=tsp_platform,
        )
        v_msg_reminds = gric.request(
            "POST",
            f"{tsp_host}/ms-app-message-center/api/v2.0/car/message/list",
            body={"pageNum": 1, "pageSize": 20, "msgType": 2},
            vin=vin,
            series_code=series_code,
            tsp_platform=tsp_platform,
        )
        v_entry: dict[str, Any] = {
            "vehicle": v,
            "detail": v_detail.get("data"),
            "status_latest": v_status.get("data"),
            "message_count": v_msg_count.get("data"),
            "messages_alarm": v_msg_alarms.get("data"),
            "messages_remind": v_msg_reminds.get("data"),
        }
        if include_capabilities:
            v_caps = gric.request(
                "GET",
                f"{tsp_host}/ms-vehicle-capability-set/api/app/v1/vehicle/capability/available",
                vin=vin,
                series_code=series_code,
                tsp_platform=tsp_platform,
            )
            v_entry["capabilities"] = v_caps.get("data")
        vehicles_collected.append(v_entry)

    return {
        "collected_at": collected_at,
        "user": {
            "info": user_info.get("data"),
            "is_car_owner": car_owner.get("data"),
            "all_count": all_count.get("data"),
            "member_info": member_info.get("data"),
        },
        "points_energy": {
            "my_energy": my_energy.get("data"),
            "energy_expire": energy_expire.get("data"),
            "my_growth": my_growth.get("data"),
            "collection_energy": col_energy.get("data"),
            "collection_point": col_point.get("data"),
        },
        "sign_tasks": {
            "sign_day": sign_day.get("data"),
            "sign_action": sign_action,
            "continue_and_card": continue_days.get("data"),
            "task_list": task_list.get("data"),
            "month_calendar": sign_calendar.get("data"),
        },
        "vehicles": vehicles_collected,
    }


def save_outputs(result: dict[str, Any], out_dir: Path) -> tuple[Path, Path, Path]:
    out_dir.mkdir(parents=True, exist_ok=True)
    hist_dir = out_dir / "history"
    hist_dir.mkdir(parents=True, exist_ok=True)

    latest_json = out_dir / "lynkco_latest.json"
    latest_json.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")

    stamp = dt.datetime.now().strftime("%Y%m%d_%H%M%S")
    hist_json = hist_dir / f"collect_{stamp}.json"
    hist_json.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")

    # Append flattened metrics row to CSV
    csv_path = out_dir / "lynkco_metrics.csv"
    uinfo = (result.get("user") or {}).get("info") or {}
    counts = (result.get("user") or {}).get("all_count") or {}
    energy = (result.get("points_energy") or {}).get("my_energy") or {}
    sday = (result.get("sign_tasks") or {}).get("sign_day") or {}
    cont = (result.get("sign_tasks") or {}).get("continue_and_card") or {}

    vehicles = result.get("vehicles") or [{}]
    fieldnames = [
        "collected_at",
        "account_id",
        "display_name",
        "point_balance",
        "growth",
        "coupon_count",
        "point_income",
        "sign_status",
        "continue_days",
        "vin",
        "plate_no",
        "model_name",
        "odometer_km",
        "fuel_level_pct",
        "dte_km",
        "battery_voltage",
        "latitude",
        "longitude",
        "unread_messages",
    ]
    # 旧版 CSV 曾把 /app/energy/myEnergy.incomePoint 误命名为 energy_income，读取时无缝迁移表头
    if csv_path.exists():
        raw_text = csv_path.read_text(encoding="utf-8-sig")
        csv_lines = raw_text.splitlines(keepends=True)
        if csv_lines and "energy_income" in csv_lines[0]:
            csv_lines[0] = csv_lines[0].replace("energy_income", "point_income")
            csv_path.write_text("".join(csv_lines), encoding="utf-8-sig")

    write_header = not csv_path.exists()
    with csv_path.open("a", encoding="utf-8-sig", newline="") as fh:
        writer = csv.DictWriter(fh, fieldnames=fieldnames)
        if write_header:
            writer.writeheader()
        for vent in vehicles:
            veh = vent.get("vehicle") or {}
            st = vent.get("status_latest") or {}
            running = st.get("runningStatus") or {}
            basic = st.get("basic") or {}
            pos = basic.get("position") or {}
            maint = st.get("additionalMaintenanceStatus") or {}
            mcnt = vent.get("message_count") or {}
            writer.writerow({
                "collected_at": result.get("collected_at"),
                "account_id": uinfo.get("id"),
                "display_name": uinfo.get("displayName"),
                "point_balance": counts.get("pointBalance"),
                "growth": counts.get("growth"),
                "coupon_count": counts.get("couponCount"),
                "point_income": energy.get("incomePoint"),
                "sign_status": sday.get("signStatus"),
                "continue_days": cont.get("continueDays"),
                "vin": veh.get("vin"),
                "plate_no": veh.get("plateNo"),
                "model_name": veh.get("modelName"),
                "odometer_km": maint.get("odometer"),
                "fuel_level_pct": running.get("fuelLevel"),
                "dte_km": basic.get("distanceToEmpty"),
                "battery_voltage": maint.get("voltage"),
                "latitude": pos.get("latitude"),
                "longitude": pos.get("longitude"),
                "unread_messages": mcnt.get("unreadTotal"),
            })
    return latest_json, hist_json, csv_path


def print_summary(result: dict[str, Any]) -> None:
    uinfo = (result.get("user") or {}).get("info") or {}
    counts = (result.get("user") or {}).get("all_count") or {}
    member = ((result.get("user") or {}).get("member_info") or {}).get("accountLevelVo") or {}
    energy = (result.get("points_energy") or {}).get("my_energy") or {}
    sday = (result.get("sign_tasks") or {}).get("sign_day") or {}
    cont = (result.get("sign_tasks") or {}).get("continue_and_card") or {}
    tasks = (result.get("sign_tasks") or {}).get("task_list") or []

    print(f"\n=== 领克数据采集报告 ({result.get('collected_at')}) ===")
    print(
        f"[用户] {uinfo.get('displayName')} (ID={uinfo.get('id')}, 车主={result['user'].get('is_car_owner')}, "
        f"等级={member.get('name')}, 成长值={counts.get('growth')})"
    )
    print(
        f"[积分/能量] Co积分={counts.get('pointBalance')} | 累计Co积分={energy.get('incomePoint')} | "
        f"能量体/成长值={counts.get('growth')} | 优惠券={counts.get('couponCount')} | 勋章={counts.get('medalCount')}"
    )
    sign_txt = "已签到" if sday.get("signStatus") == 1 else "未签到"
    print(
        f"[签到/任务] 今日({sday.get('date')})={sign_txt} | 连续签到={cont.get('continueDays')}天 | "
        f"补签卡={cont.get('signCardNumber')}张 | 任务数={len(tasks)}"
    )
    for t in tasks[:5]:
        print(f"   - {t.get('taskName')}: 进度={t.get('taskProcess')} 奖励={t.get('rewardContent')}")

    for vent in result.get("vehicles") or []:
        v = vent.get("vehicle") or {}
        st = vent.get("status_latest") or {}
        running = st.get("runningStatus") or {}
        basic = st.get("basic") or {}
        pos = basic.get("position") or {}
        maint = st.get("additionalMaintenanceStatus") or {}
        safe = st.get("drivingSafetyStatus") or {}
        mcnt = vent.get("message_count") or {}
        print(
            f"[车辆] {v.get('nickName') or v.get('modelName')} ({v.get('plateNo')}, VIN={v.get('vin')}, "
            f"车系={v.get('seriesName')})"
        )
        print(
            f"   里程={maint.get('odometer')} km | 剩余油量={running.get('fuelLevel')}% | "
            f"续航={basic.get('distanceToEmpty')} km | 平均油耗={running.get('aveFuelConsumption')} L/100km | "
            f"电瓶={maint.get('voltage')} V"
        )
        print(
            f"   胎压(kPa): 左前={maint.get('tyreStatusDriver')} 右前={maint.get('tyreStatusPassenger')} "
            f"左后={maint.get('tyreStatusDriverRear')} 右后={maint.get('tyreStatusPassengerRear')}"
        )
        print(
            f"   车门锁={safe.get('doorLockStatusDriver')}/{safe.get('doorLockStatusPassenger')}/"
            f"{safe.get('doorLockStatusDriverRear')}/{safe.get('doorLockStatusPassengerRear')} | "
            f"定位=({pos.get('latitude')}, {pos.get('longitude')}) | "
            f"未读消息={mcnt.get('unreadTotal')} (告警={mcnt.get('alarmsUnreadTotal')}, 提醒={mcnt.get('remindUnreadTotal')})"
        )


def run_selftest() -> int:
    # 1. Verify AES-128-CBC VIN encryption (both primary and pure-Python fallback) + password encryption
    got_vin = aes_encrypt_vin("L6T00000000000001")
    pure_vin = base64.b64encode(_pure_aes128_cbc_encrypt(b"L6T00000000000001", GRIC_AES_KEY, GRIC_AES_IV)).decode("ascii")
    exp_vin = "1pcfFzcUzGo/mjRlOuwYNhiWV+rO5JqoRqmf1o+YNYc="
    assert got_vin == exp_vin, f"AES VIN mismatch: {got_vin} != {exp_vin}"
    assert pure_vin == exp_vin, f"Pure-Python AES VIN mismatch: {pure_vin} != {exp_vin}"

    pwd_hex = encrypt_login_password("TestPwd123")
    assert len(pwd_hex) == 32 and all(ch in "0123456789abcdef" for ch in pwd_hex)
    assert pwd_hex == _pure_aes128_cbc_encrypt(b"TestPwd123", LOGIN_PWD_AES_KEY, LOGIN_PWD_AES_IV).hex()

    # 2. Verify GRIC v2.1 POST signature
    sample_headers = {
        "X-TENANT-ID": "LYNKCO",
        "X-PLATFORM": "Android",
        "X-SALES-PLATFORM": "LYNKCO",
        "X-DEVICE-BRAND": "xiaomi",
        "X-DEVICE-MODEL": "24122RKC7C",
        "X-DEVICE-OS-VERSION": "Android 15 (API 35)",
        "X-APP-VERSION": "4.3.1",
        "X-APP-ID": "GEELYCNCH001M0001",
        "ACCEPT": "application/json; charset=UTF-8",
        "Content-Type": "application/json; charset=UTF-8",
        "ACCEPT-LANGUAGE": "zh_CN",
        "X-API-SIGNATURE-VERSION": "2.1",
        "X-API-SIGNATURE-NONCE": "42192fcd-37ad-40a3-afa3-98767dd6e962",
        "X-TIMESTAMP": "1797222293248",
        "X-DEVICE-ID": "00000000-0000-4000-8000-000000000002",
    }
    got_post, _ = build_gric_signature(
        "POST",
        "https://gric-api.geely.com/ms-midground-user/api/v1.0/user/auth/get/token",
        sample_headers,
        body_json='{"authCode":"1000000000000000000","identityType":"1"}',
    )
    exp_post = "HKJlxiGEolWkIq4qrgjS+wKC+NLIUQcxJjnQUejDMe8="
    assert got_post == exp_post, f"GRIC POST signature mismatch: {got_post} != {exp_post}"

    # 3. Verify UAA signature builds cleanly
    uaa_hdr, uaa_sts = build_uaa_signature("GET", "/up/api/v1/user/sign/day/info?b=2&a=1", "1700000000000", "nonce-1")
    assert "X-Ca-Signature" in uaa_hdr and "?a=1&b=2" in uaa_sts

    # 4. Verify Native UAA (203760416) & KeyVault SIGN_IN dynamic signature
    nat_get, _ = build_native_uaa_signature(
        method="GET",
        url_path="/up/api/v1/user/sign/day/info",
        token="bearer00000000-0000-4000-8000-000000000001",
        body_bytes=None,
        ts_ms="1797222291841",
        nonce="9d9cbc2c-c045-49a2-a4b1-2defd3c2aba5",
        rfc1123_date="Mon, 14 Dec 2026 04:24:51 GMT",
    )
    assert nat_get["X-Ca-Signature"] == "i2fa8HI5f5Do8OLKwO1DL+2dIUvFSkYId/6mg5EZFE8="

    nat_post, _ = build_native_uaa_signature(
        method="POST",
        url_path="/app/api/userwhite/isHitQuery",
        token="",
        body_bytes=b'{"ruleCode":"APPXSMS"}',
        ts_ms="1797221326510",
        nonce="4573488a-78f2-4356-9ef3-522e4a29e10a",
        rfc1123_date="Mon, 14 Dec 2026 04:08:46 GMT",
    )
    assert nat_post["Content-MD5"] == "ukYRayH5HLYck1iTDXf8DA=="
    assert nat_post["X-Ca-Signature"] == "3mjj3QKVN0peepF9qfXi/wMryuJ82NqdMb7u6yApeus="

    scene_sig = build_scene_signature(
        scene_code=SIGN_IN_SCENE_CODE,
        ts_ms="1797222291841",
        nonce="9d9cbc2c-c045-49a2-a4b1-2defd3c2aba5",
        scene_params=SIGN_IN_SCENE_PARAMS,
        dynamic_secret="3ab54e5e3187b1024f89792f6291a20f",
    )
    assert scene_sig == "d83701be408d3dcc17ba0c5c5de96edd034f56e613dc94412477c627f870d6ed"

    # 5. Verify comment & share endpoint signing normalization
    cmt_path = (
        "/app/explore/home-page/comment/create"
        "?displayParentId=0&isPublishLocation=false&logicalParentId=0"
        "&relaCode=12345&relaTypeCode=content&pageType=2&additionalRelaCode=undefined"
    )
    cmt_hdr, cmt_sts = build_uaa_signature("POST", cmt_path, "1700000000000", "nonce-2")
    assert "X-Ca-Signature" in cmt_hdr and "additionalRelaCode=undefined&displayParentId=0" in cmt_sts

    # 6. Verify coupon receive & list path normalization
    cpn_hdr, cpn_sts = build_uaa_signature("POST", "/app/coupon/receive?couponCode=abc&couponId=123", "1700000000000", "nonce-3")
    assert "X-Ca-Signature" in cpn_hdr and "couponCode=abc&couponId=123" in cpn_sts

    # 7. Verify explore article list filtering skips null-id UGC dynamics
    valid_arts = UAAClient.filter_valid_explore_articles([
        {"id": "2128813715481563136", "title": "有效文章 A"},
        {"id": None, "ugcId": "8421249882580452039", "title": None},
        {"id": "null", "title": "占位"},
        {"id": "2129620379755556864", "title": "有效文章 B"},
    ])
    assert [a["id"] for a in valid_arts] == ["2128813715481563136", "2129620379755556864"]

    # 8. Verify comment pool resolution & QingLong export format
    assert UAAClient.resolve_comment_pool("句子A||句子B\n句子C") == ["句子A", "句子B", "句子C"]
    tmp_s = LynkCoSession(uaa_token="bearer-1", uaa_refresh_token="ref-1", uaa_device_id="dev-1")
    assert tmp_s.format_ql_export("hash", "主号") == "bearer-1#ref-1#dev-1#主号"

    print("SELFTEST PASS: AES-128-CBC(含纯Python兜底) + AesCrypto密码加密 + GRIC v2.1 + UAA H5/Native(203760416) + SIGN_IN + Task/Coupon/QL导出 全部通过。")
    return 0


def interactive_login(uaa: UAAClient, mobile: str) -> None:
    cfg = uaa.get_geetest_config()
    print("Geetest 配置:", json.dumps(cfg, ensure_ascii=False))
    print("提示: 请通过真实前端/客户端完成 Geetest v4 滑块并输入 4 个校验字段 JSON (含 lotNumber/passToken/genTime/captchaOutput):")
    raw_gt = input("Geetest JSON> ").strip()
    gt = json.loads(raw_gt)
    val = uaa.validate_geetest_v4(gt["lotNumber"], gt["passToken"], str(gt["genTime"]), gt["captchaOutput"])
    print("Geetest 校验结果:", val)
    if val.get("code") != "success":
        raise RuntimeError(f"极验校验未通过: {val}")
    sms_res = uaa.send_sms(mobile, gt["lotNumber"])
    print("发送短信结果:", sms_res)
    sms_code = input("短信验证码> ").strip()
    login_res = uaa.login_sms(mobile, sms_code)
    print("登录结果:", login_res.get("code"), login_res.get("message"))
    if login_res.get("code") != "success":
        raise RuntimeError(f"登录失败: {login_res}")


def main() -> int:
    parser = argparse.ArgumentParser(description="领克 APP (UAA + GRIC) 自动数据采集脚本")
    parser.add_argument("--session", type=Path, default=DEFAULT_SESSION_FILE, help="会话持久化文件路径")
    parser.add_argument("--out-dir", type=Path, default=DEFAULT_OUT_DIR, help="输出 JSON/CSV 目录")
    parser.add_argument("--adb-sync", action="store_true", help="从已 root 设备同步在线 token/UUID")
    parser.add_argument("--adb-target", default="", help="ADB 设备序列号或 host:port (如 192.168.1.100:5555)")
    parser.add_argument("--token", default="", help="手动指定 UAA bearer token")
    parser.add_argument("--refresh-token", default="", help="手动指定 UAA refreshToken")
    parser.add_argument("--login", default="", help="通过手机号 + Geetest v4 参数交互登录")
    parser.add_argument("--do-sign", action="store_true", help="若今日未签到则顺带执行一次签到")
    parser.add_argument("--supplement", default="", help="消耗补签卡对指定日期补签（格式 YYYY-MM-DD）")
    parser.add_argument("--daily", action="store_true", help="一键幂等执行全套每日任务（签到+分享热爱+打卡+免费领券）")
    parser.add_argument("--with-comment", action="store_true", help="配合 --daily 开启随机文章自动评论")
    parser.add_argument("--comment-file", type=Path, default=None, help="自定义评论池文本文件路径（每行一条）")
    parser.add_argument("--dry-run", action="store_true", help="配合 --daily / --pull-coupons 仅预览不写操作")
    parser.add_argument("--list-tasks", action="store_true", help="查询并打印账号能量体与积分任务清单")
    parser.add_argument("--do-share", action="store_true", help="自动执行文章分享+被浏览上报（完成分享热爱任务）")
    parser.add_argument("--do-comment", default="", help="自动对指定/随机文章发表一条评论（传 auto 则随机选预设文案）")
    parser.add_argument("--target-id", default="", help="指定自动分享/评论的目标文章 ID（留空从文章列表随机选择）")
    parser.add_argument("--do-partner-clockin", action="store_true", help="自动查询可用领地伙伴并提交一次扫码打卡评价")
    parser.add_argument("--partner-id", default="", help="指定领地伙伴门店 hbId（留空自动筛选可用门店）")
    parser.add_argument("--list-coupons", action="store_true", help="拉取并打印领券中心全部在架优惠券及可领状态")
    parser.add_argument("--pull-coupons", action="store_true", help="一键扫描领券中心并自动领取全部符合条件的免费优惠券")
    parser.add_argument("--export-ql", action="store_true", help="将当前会话导出为青龙面板 LYNKCO_ACCOUNTS 环境变量格式")
    parser.add_argument("--ql-format", choices=("json", "hash"), default="json", help="青龙导出格式（默认 json）")
    parser.add_argument("--remark", default="", help="配合 --export-ql 指定账号备注名")
    parser.add_argument("--no-gric", "--no-crypto", dest="no_gric", action="store_true", help="跳过 GRIC 车况接口，仅采集 UAA 个人与签到数据")
    parser.add_argument("--include-capabilities", action="store_true", help="同时采集车辆完整能力集")
    parser.add_argument("--loop", action="store_true", help="开启循环定时采集")
    parser.add_argument("--interval", type=int, default=300, help="循环采集间隔秒数 (默认 300)")
    parser.add_argument("--json", action="store_true", help="仅向 stdout 输出原始 JSON")
    parser.add_argument("--debug", action="store_true", help="打印详细 HTTP 状态")
    parser.add_argument("--selftest", action="store_true", help="离线自检签名与加密算法")
    args = parser.parse_args()

    if args.selftest:
        return run_selftest()

    session = LynkCoSession.load(args.session)
    # 环境变量回退（便于定时脚本与无会话文件环境）
    if not session.uaa_token and os.environ.get("LYNKCO_SESSION", "").strip():
        try:
            env_obj = json.loads(os.environ["LYNKCO_SESSION"].strip())
            if isinstance(env_obj, dict):
                for k in LynkCoSession.__dataclass_fields__:
                    if k in env_obj and env_obj[k] not in (None, ""):
                        setattr(session, k, env_obj[k])
        except Exception:
            pass
    if not session.uaa_token and os.environ.get("LYNKCO_TOKEN", "").strip():
        session.uaa_token = os.environ["LYNKCO_TOKEN"].strip()
    if not session.uaa_refresh_token and os.environ.get("LYNKCO_REFRESH_TOKEN", "").strip():
        session.uaa_refresh_token = os.environ["LYNKCO_REFRESH_TOKEN"].strip()
    if os.environ.get("LYNKCO_DEVICE_ID", "").strip():
        session.uaa_device_id = os.environ["LYNKCO_DEVICE_ID"].strip()

    if args.token:
        session.uaa_token = args.token.strip()
    if args.refresh_token:
        session.uaa_refresh_token = args.refresh_token.strip()

    if args.adb_sync:
        synced = sync_session_from_adb(session, args.adb_target or None)
        if not args.json:
            print("ADB 同步完成:", json.dumps(synced, ensure_ascii=False))
        session.save(args.session)

    if args.export_ql:
        if not session.uaa_token and not session.uaa_refresh_token:
            print("当前会话为空，无法导出青龙变量。", file=sys.stderr)
            return 2
        print(session.format_ql_export(fmt=args.ql_format, remark=args.remark))
        return 0

    uaa = UAAClient(session, debug=args.debug)
    gric = GRICClient(session, uaa, debug=args.debug)

    if args.login:
        interactive_login(uaa, args.login)
        session.save(args.session)

    if (
        args.daily
        or args.supplement
        or args.list_tasks
        or args.do_share
        or args.do_comment
        or args.do_partner_clockin
        or args.list_coupons
        or args.pull_coupons
    ):
        uaa.ensure_uaa_token()
        if args.daily:
            pool = uaa.resolve_comment_pool(args.do_comment, args.comment_file)
            daily_out = uaa.run_daily_tasks(
                enable_sign=True,
                enable_share=True,
                enable_comment=bool(args.with_comment or args.do_comment),
                comment_pool=pool,
                enable_partner=True,
                partner_id=args.partner_id or None,
                enable_coupons=True,
                dry_run=args.dry_run,
            )
            print(json.dumps(daily_out, ensure_ascii=False, indent=2))
            session.save(args.session)
            return 0
        if args.do_sign:
            sday = uaa.request(HOST_API_GW_TOC, "GET", "/up/api/v1/user/sign/day/info")
            if isinstance(sday.get("data"), dict) and sday["data"].get("signStatus") == 1:
                print("今日已签到，幂等跳过。")
            else:
                sign_out = uaa.sign_in_secured()
                print("安全签到结果:", json.dumps(sign_out, ensure_ascii=False, indent=2))
        if args.supplement:
            sup_out = uaa.supplement_sign(args.supplement)
            print("补签结果:", json.dumps(sup_out, ensure_ascii=False, indent=2))
        if args.do_share:
            share_out = uaa.auto_share_article(args.target_id or None)
            print("自动分享结果:", json.dumps(share_out, ensure_ascii=False, indent=2))
        if args.do_comment:
            pool = uaa.resolve_comment_pool(args.do_comment, args.comment_file)
            chosen_cmt = random.choice(pool) if (args.do_comment.strip().lower() == "auto" or args.comment_file) else args.do_comment
            cmt_out = uaa.auto_comment_article(chosen_cmt, args.target_id or None)
            print("自动评论结果:", json.dumps(cmt_out, ensure_ascii=False, indent=2))
        if args.do_partner_clockin:
            ck_out = uaa.auto_partner_clockin(args.partner_id or None)
            print("领地伙伴打卡结果:", json.dumps(ck_out, ensure_ascii=False, indent=2))
        if args.list_coupons:
            coupons = uaa.fetch_all_center_coupons()
            print(f"\n=== 领券中心全部在架优惠券 (共 {len(coupons)} 张) ===")
            for item in coupons:
                st = item.get("couponStatusModel") or {}
                disp = item.get("couponDisplayModel") or {}
                is_free = uaa.is_free_claimable_coupon(item)
                cost = f"{item.get('integralNumber')}积分" if int(item.get("integralNumber") or 0) > 0 else "免费"
                tag = "可免领" if is_free else ("已领" if st.get("flagOfAlreadyGet") else disp.get("buttonText") or "受限/未开放")
                print(
                    f"  [{tag}][{cost}] id={item.get('id')} {item.get('couponProductName')} "
                    f"({item.get('couponTypeName')} | 额度={item.get('showInterestsDesc')} | 余={disp.get('remainCount', st.get('countOfGet'))})"
                )
        if args.pull_coupons:
            pull_out = uaa.auto_pull_free_coupons(dry_run=args.dry_run)
            print("一键拉取免费优惠券结果:", json.dumps(pull_out, ensure_ascii=False, indent=2))
        if args.list_tasks:
            for label, resp in [("能量体任务", uaa.get_energy_tasks()), ("Co积分任务", uaa.get_point_tasks())]:
                data = resp.get("data") if isinstance(resp.get("data"), dict) else {}
                print(f"\n=== {label} ({data.get('collectionName')}, 总计={data.get('taskNum')}) ===")
                for cat in data.get("catalogueList") or []:
                    print(f"  [{cat.get('catalogueName')}]")
                    for t in cat.get("taskList") or []:
                        st = "已完成" if t.get("taskStatus") == 1 else "未完成"
                        rw = t.get("rewardExplain") or t.get("pointExplain") or ""
                        print(f"    [{st}] id={t.get('taskId')} {t.get('taskName')} ({rw}) - {t.get('taskExplain')}")
        session.save(args.session)
        return 0

    while True:
        result = collect_all(
            uaa=uaa,
            gric=gric,
            include_capabilities=args.include_capabilities,
            do_sign=args.do_sign,
            include_gric=not args.no_gric,
        )
        session.save(args.session)
        latest_json, hist_json, csv_path = save_outputs(result, args.out_dir)

        if args.json:
            print(json.dumps(result, ensure_ascii=False, indent=2))
        else:
            print_summary(result)
            print(f"\n已保存: {latest_json} | 历史快照: {hist_json} | 指标CSV: {csv_path}")

        if not args.loop:
            break
        if not args.json:
            print(f"等待 {args.interval} 秒后进行下一轮采集...")
        time.sleep(max(10, args.interval))

    return 0


if __name__ == "__main__":
    sys.exit(main())
