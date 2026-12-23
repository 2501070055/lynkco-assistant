#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
领克 APP 登录与会话管理工具 —— 获取 / 刷新 / 导出 UAA Session

默认认证网关：https://app-services.lynkco.com.cn（实机验证可用，兼容 --host 覆盖）
与 lynkco_sign.py / lynkco_collect.py / lynkco_ql.py 共用同一套 AliCloud HmacSHA256 签名，
并自动读写标准 `.lynkco_session.json`（同时向下兼容 `.lynkco_token`）。

核心能力：
  1) 获取极验 Geetest v4 配置（--geetest-config）与服务端二次校验（--gt-json）
  2) 发送登录短信验证码（--send-sms）与短信验证码登录（--sms），登录后自动绑定设备（/auth/device/bind）
  3) 账号密码登录（--pwd）：内置 APK 同源 AesCrypto (AES-128-CBC 小写 hex)，支持零依赖纯 Python 兜底
  4) 校验当前 Token（--check）与刷新过期 UAA Token（--refresh）
  5) 一键导出青龙面板 LYNKCO_ACCOUNTS 环境变量格式（--export-ql）

常用示例：
  # 1) 查看极验 Geetest v4 配置
  python lynkco_login.py --geetest-config

  # 2) 使用极验 4 字段 JSON 自动完成二次核验并发送短信
  python lynkco_login.py --send-sms --mobile 138xxxxxxxx --gt-json '{"lotNumber":"...","passToken":"...","genTime":"...","captchaOutput":"..."}'

  # 3) 短信验证码登录（自动写入 .lynkco_session.json 与 .lynkco_token）
  python lynkco_login.py --sms --mobile 138xxxxxxxx --code 123456

  # 4) 密码登录（新设备触发 untrusted.device 时自动提示改用短信登录）
  python lynkco_login.py --pwd --mobile 138xxxxxxxx --password 你的密码 --gt-json gt.json

  # 5) 校验或刷新已有会话 Token
  python lynkco_login.py --check
  python lynkco_login.py --refresh

  # 6) 导出为青龙面板 LYNKCO_ACCOUNTS 格式
  python lynkco_login.py --export-ql
  python lynkco_login.py --export-ql --ql-format hash --remark 主号
"""

from __future__ import annotations

import argparse
import base64
import gzip
import json
import os
import sys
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

from lynkco_sign import build_signature

AUTH_HOST = "https://app-services.lynkco.com.cn"
LYNKCO_TENANT_ID = "569001643002"
APP_ID = "30000090"
APP_VERSION = "4.3.1"
DEFAULT_DEVICE_MODEL = "24122RKC7C"
LOGIN_PWD_AES_KEY = b"db2139561c9fe068"
LOGIN_PWD_AES_IV = b"db2139561c9fe068"

BASE_DIR = Path(__file__).resolve().parent
TOKEN_FILE = str(BASE_DIR / ".lynkco_token")
SESSION_FILE = BASE_DIR / ".lynkco_session.json"


# ---------------------------------------------------------------- 密码加密 (AesCrypto)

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


def encrypt_login_password(plain_password: str) -> str:
    """
    对应 APK `com.lynkco.user.utils.AesCrypto.encrypt`:
    使用 AES-128-CBC (PKCS7) 加密明文密码并输出小写十六进制字符串。
    """
    raw = plain_password.encode("utf-8")
    try:
        from cryptography.hazmat.primitives import padding as sym_pad
        from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

        padder = sym_pad.PKCS7(128).padder()
        padded = padder.update(raw) + padder.finalize()
        enc = Cipher(algorithms.AES(LOGIN_PWD_AES_KEY), modes.CBC(LOGIN_PWD_AES_IV)).encryptor()
        return (enc.update(padded) + enc.finalize()).hex()
    except Exception:
        return _pure_aes128_cbc_encrypt(raw, LOGIN_PWD_AES_KEY, LOGIN_PWD_AES_IV).hex()


# ---------------------------------------------------------------- 认证客户端

class AuthClient:
    def __init__(self, host: str = AUTH_HOST, debug: bool = False):
        self.host = host.rstrip("/")
        self.debug = debug
        self.session = _requests.Session() if _requests is not None else None

    def _req(
        self,
        method: str,
        path: str,
        body: bytes = b"",
        extra: dict[str, str] | None = None,
        token: str | None = None,
    ) -> tuple[int, dict[str, Any]]:
        headers, sts = build_signature(method, path)
        req_headers: dict[str, str] = {
            "User-Agent": (
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
            ),
            "Origin": "https://h5.lynkco.com",
            "Referer": "https://h5.lynkco.com/lynkco3-cordova/index.html",
        }
        req_headers.update(headers)
        if token:
            req_headers["token"] = token
        if extra:
            req_headers.update(extra)

        url = self.host + path
        if self.debug:
            print(f"\n--- {method} {url}")
            print(f"--- string_to_sign ---\n{sts}\n----------------------")

        payload = None if method.upper() == "GET" else (body if body else b"{}")

        if self.session is not None:
            r = self.session.request(method.upper(), url, headers=req_headers, data=payload, timeout=20)
            status = r.status_code
            text = r.text
        else:
            req = urllib.request.Request(url, data=payload, headers=req_headers, method=method.upper())
            try:
                with urllib.request.urlopen(req, timeout=20) as resp:
                    status = resp.status
                    raw = resp.read()
                    if resp.headers.get("Content-Encoding", "").lower() == "gzip":
                        raw = gzip.decompress(raw)
                    text = raw.decode("utf-8", errors="replace")
            except urllib.error.HTTPError as exc:
                status = exc.code
                text = exc.read().decode("utf-8", errors="replace")

        if self.debug:
            print(f"--- HTTP {status} | body: {text[:800]}")

        try:
            data = json.loads(text) if text.strip() else {}
            if not isinstance(data, dict):
                data = {"code": f"http-{status}", "data": data}
            return status, data
        except Exception:
            return status, {"code": f"http-{status}", "message": text[:400]}

    # ---------------- 极验 Geetest v4

    def get_geetest_config(self) -> tuple[int, dict[str, Any]]:
        return self._req(
            "GET",
            "/auth/v1/security/config?type=GEE_TEST_V4",
            extra={"tenantId": LYNKCO_TENANT_ID},
        )

    def validate_geetest_v4(
        self, lot_number: str, pass_token: str, gen_time: str, captcha_output: str
    ) -> tuple[int, dict[str, Any]]:
        body = json.dumps(
            {
                "lotNumber": lot_number,
                "passToken": pass_token,
                "genTime": str(gen_time),
                "captchaOutput": captcha_output,
            },
            separators=(",", ":"),
            ensure_ascii=False,
        ).encode("utf-8")
        return self._req(
            "POST",
            "/auth/v1/security/geeTestV4/validate",
            body=body,
            extra={"tenantId": LYNKCO_TENANT_ID},
        )

    # ---------------- 登录与刷新

    def get_image_captcha(self, mobile: str) -> tuple[str | None, dict[str, Any]]:
        _, r = self._req("GET", f"/auth/login/verifycode/image?mobile={urllib.parse.quote(mobile, safe='')}")
        if str(r.get("code")) == "success" and r.get("data"):
            return str(r["data"]), r
        return None, r

    def send_sms(self, mobile: str, challenge: str, app_id: str | None = None) -> tuple[int, dict[str, Any]]:
        body_obj: dict[str, Any] = {"challenge": challenge, "mobile": mobile}
        if app_id:
            body_obj["appId"] = app_id
        return self._req(
            "POST",
            "/auth/login/sliding/sendSms",
            body=json.dumps(body_obj, separators=(",", ":"), ensure_ascii=False).encode("utf-8"),
            extra={"tenantId": LYNKCO_TENANT_ID},
        )

    def sms_login(
        self,
        mobile: str,
        verification_code: str,
        device_id: str | None = None,
        device_model: str = DEFAULT_DEVICE_MODEL,
    ) -> tuple[int, dict[str, Any]]:
        dev_id = device_id or uuid.uuid4().hex
        qs = urllib.parse.urlencode({
            "deviceType": "ANDROID",
            "appVersion": APP_VERSION,
            "hardwareDeviceId": dev_id[:16],
            "mobile": mobile.strip(),
            "deviceModel": device_model,
            "deviceId": dev_id,
            "verificationCode": verification_code.strip(),
        })
        return self._req("POST", f"/auth/login/mobileCodeLogin?{qs}", body=b"{}")

    def pwd_login(
        self,
        username: str,
        password: str,
        challenge: str,
        device_id: str | None = None,
        device_model: str = DEFAULT_DEVICE_MODEL,
        already_encrypted: bool = False,
    ) -> tuple[int, dict[str, Any]]:
        dev_id = device_id or uuid.uuid4().hex
        enc_pwd = password if already_encrypted else encrypt_login_password(password)
        qs = urllib.parse.urlencode({
            "username": username.strip(),
            "password": enc_pwd,
            "challenge": challenge.strip(),
            "appVersion": APP_VERSION,
            "hardwareDeviceId": dev_id[:16],
            "deviceType": "ANDROID",
            "deviceId": dev_id,
            "deviceModel": device_model,
        })
        return self._req("POST", f"/auth/login/sliding/login?{qs}", body=b"{}", extra={"certifyId": ""})

    def bind_device(self, token: str, account_id: str, device_id: str) -> tuple[int, dict[str, Any]]:
        body = json.dumps(
            {"accountId": account_id, "device": device_id, "deviceType": "Android"},
            separators=(",", ":"),
            ensure_ascii=False,
        ).encode("utf-8")
        return self._req("POST", "/auth/device/bind", body=body, token=token)

    def refresh_token(self, refresh_token: str, device_id: str) -> tuple[int, dict[str, Any]]:
        qs = urllib.parse.urlencode({"refreshToken": refresh_token, "deviceId": device_id})
        return self._req(
            "GET",
            f"/auth/login/refresh?{qs}",
            extra={"OAUTH": "false", "x-requireToken": "false"},
        )

    def user_info(self, token: str) -> tuple[int, dict[str, Any]]:
        return self._req("GET", "/auth/user/info", token=token)

    def onekey_login(self, access_token: str, body: dict[str, Any] | None = None) -> tuple[int, dict[str, Any]]:
        b = dict(body or {})
        b["accessToken"] = access_token
        return self._req("POST", "/auth/login/onekey/mobileLogin", body=json.dumps(b, ensure_ascii=False).encode("utf-8"))

    def thirdparty_login(self, body: dict[str, Any]) -> tuple[int, dict[str, Any]]:
        return self._req("POST", "/auth/login/thirdparty/login", body=json.dumps(body, ensure_ascii=False).encode("utf-8"))


# ---------------------------------------------------------------- 会话存取与导出

def extract_token(resp: dict[str, Any]) -> dict[str, Any]:
    """从登录/刷新响应里提取 centerTokenDto 或 token 字典，兼容多层嵌套。"""
    if not isinstance(resp, dict):
        return {}
    data = resp.get("data")
    if isinstance(data, dict) and isinstance(data.get("centerTokenDto"), dict):
        dto = dict(data["centerTokenDto"])
        uinfo = data.get("centerUserInfoDto")
        if isinstance(uinfo, dict) and uinfo.get("id"):
            dto["accountId"] = str(uinfo["id"])
        return dto
    for key in ("data", "result"):
        inner = resp.get(key)
        if isinstance(inner, dict):
            hit = extract_token(inner)
            if hit:
                return hit
    if any(k in resp for k in ("accessToken", "token", "refreshToken")):
        return resp
    return {}


def load_session_dict(session_path: Path = SESSION_FILE) -> dict[str, Any]:
    if session_path.exists():
        try:
            d = json.loads(session_path.read_text(encoding="utf-8"))
            if isinstance(d, dict):
                return d
        except Exception:
            pass
    return {}


def save_session(
    tok_data: dict[str, Any],
    device_id: str,
    session_path: Path = SESSION_FILE,
    legacy_token_path: str = TOKEN_FILE,
) -> tuple[str, dict[str, Any]]:
    """同时保存标准 .lynkco_session.json（与所有脚本和 App 互通）与兼容 .lynkco_token。"""
    existing = load_session_dict(session_path)
    token = str(tok_data.get("token") or tok_data.get("accessToken") or "").strip()
    refresh = str(tok_data.get("refreshToken") or existing.get("uaa_refresh_token") or "").strip()
    expire_at = int(tok_data.get("expireAt") or existing.get("uaa_expire_at") or 0)
    refresh_expire_at = int(tok_data.get("refreshExpireAt") or existing.get("uaa_refresh_expire_at") or 0)
    account_id = str(tok_data.get("accountId") or existing.get("account_id") or "").strip()
    uaa_dev = device_id or str(existing.get("uaa_device_id") or uuid.uuid4().hex)

    merged: dict[str, Any] = {
        "uaa_token": token,
        "uaa_refresh_token": refresh,
        "uaa_expire_at": expire_at,
        "uaa_refresh_expire_at": refresh_expire_at,
        "uaa_device_id": uaa_dev,
        "account_id": account_id,
        "gric_access_token": str(existing.get("gric_access_token") or ""),
        "gric_refresh_token": str(existing.get("gric_refresh_token") or ""),
        "gric_expire_at": int(existing.get("gric_expire_at") or 0),
        "gric_device_id": str(existing.get("gric_device_id") or str(uuid.uuid4())),
        "gric_user_id": str(existing.get("gric_user_id") or ""),
    }
    session_path.write_text(json.dumps(merged, ensure_ascii=False, indent=2), encoding="utf-8")
    try:
        os.chmod(session_path, 0o600)
    except Exception:
        pass

    save_token(tok_data, path=legacy_token_path)
    return token, merged


def save_token(data: dict[str, Any], path: str = TOKEN_FILE) -> str:
    token = str(data.get("accessToken") or data.get("token") or "").strip()
    refresh = str(data.get("refreshToken") or "").strip()
    with open(path, "w", encoding="utf8") as f:
        json.dump({"token": token, "refreshToken": refresh, "raw": data}, f, ensure_ascii=False, indent=2)
    try:
        os.chmod(path, 0o600)
    except Exception:
        pass
    return token


def load_token(path: str = TOKEN_FILE, session_path: Path = SESSION_FILE) -> str:
    sess = load_session_dict(session_path)
    if sess.get("uaa_token"):
        return str(sess["uaa_token"]).strip()
    if not os.path.exists(path):
        return ""
    try:
        with open(path, encoding="utf8") as f:
            return str(json.load(f).get("token", "")).strip()
    except Exception:
        return ""


def parse_geetest_json(raw_or_path: str) -> dict[str, str]:
    text = raw_or_path.strip()
    p = Path(text)
    if p.is_file():
        text = p.read_text(encoding="utf-8").strip()
    obj = json.loads(text)
    if isinstance(obj.get("data"), dict):
        obj = obj["data"]
    lot = str(obj.get("lotNumber") or obj.get("lot_number") or "").strip()
    pt = str(obj.get("passToken") or obj.get("pass_token") or "").strip()
    gt = str(obj.get("genTime") or obj.get("gen_time") or "").strip()
    co = str(obj.get("captchaOutput") or obj.get("captcha_output") or "").strip()
    if not all((lot, pt, gt, co)):
        raise ValueError("Geetest JSON 缺少必需字段 (lotNumber/passToken/genTime/captchaOutput)")
    return {"lotNumber": lot, "passToken": pt, "genTime": gt, "captchaOutput": co}


def format_ql_export(sess: dict[str, Any], fmt: str = "json", remark: str = "") -> str:
    if fmt == "hash":
        parts = [
            str(sess.get("uaa_token") or ""),
            str(sess.get("uaa_refresh_token") or ""),
            str(sess.get("uaa_device_id") or ""),
        ]
        if remark:
            parts.append(remark)
        return "#".join(parts)
    out = dict(sess)
    if remark:
        out["remark"] = remark
    return json.dumps(out, ensure_ascii=False, separators=(",", ":"))


def explain_slider() -> None:
    print("""
极验 Geetest v4 滑块获取方式
────────────────────────────
领克登录（发送短信 / 密码登录）需要先完成一次极验 Geetest v4 滑块并通过服务端二次校验：
  1) 获取极验配置：
       python lynkco_login.py --geetest-config
  2) 推荐方式 A（最省事）：直接用手机安装本仓库的 Android 客户端 `lynkco-app`，
     内置官方极验 WebView 一键短信登录，随后在「设置 → 导出与维护」一键复制标准会话 JSON，
     即可直接用于 .lynkco_session.json、青龙面板 LYNKCO_ACCOUNTS 或 GitHub Actions。
  3) 方式 B（抓包/浏览器）：在浏览器或抓包工具中完成极验滑块，复制返回的 4 个字段：
       lotNumber / passToken / genTime / captchaOutput
     然后运行：
       python lynkco_login.py --send-sms --mobile 138xxxxxxxx --gt-json gt.json
       python lynkco_login.py --sms --mobile 138xxxxxxxx --code 123456
""")


def selftest() -> int:
    # 1. Verify AesCrypto password encryption (AES-128-CBC PKCS7 lower hex)
    got_hex = encrypt_login_password("TestPwd123")
    pure_hex = _pure_aes128_cbc_encrypt(b"TestPwd123", LOGIN_PWD_AES_KEY, LOGIN_PWD_AES_IV).hex()
    assert got_hex == pure_hex and len(got_hex) == 32 and all(c in "0123456789abcdef" for c in got_hex)

    # 2. Verify Geetest JSON parser supports both camelCase and snake_case
    gt = parse_geetest_json('{"data":{"lot_number":"lot1","pass_token":"pt1","gen_time":123,"captcha_output":"out1"}}')
    assert gt == {"lotNumber": "lot1", "passToken": "pt1", "genTime": "123", "captchaOutput": "out1"}

    # 3. Verify extract_token extracts centerTokenDto + accountId
    extracted = extract_token({
        "code": "success",
        "data": {
            "centerTokenDto": {"token": "bearer-1", "refreshToken": "ref-1", "expireAt": 999},
            "centerUserInfoDto": {"id": "888"},
        },
    })
    assert extracted["token"] == "bearer-1" and extracted["refreshToken"] == "ref-1" and extracted["accountId"] == "888"

    # 4. Verify QingLong export formatting
    ql_hash = format_ql_export({"uaa_token": "t1", "uaa_refresh_token": "r1", "uaa_device_id": "d1"}, "hash", "主号")
    assert ql_hash == "t1#r1#d1#主号"

    print("SELFTEST PASS: AesCrypto 密码加密 + Geetest JSON 解析 + Token 提取 + 青龙导出 全部通过。")
    return 0


# ---------------------------------------------------------------- 主流程

def main() -> None:
    ap = argparse.ArgumentParser(
        description="领克 APP 登录与会话管理工具",
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    ap.add_argument("--host", default=AUTH_HOST, help=f"认证网关，默认 {AUTH_HOST}")
    ap.add_argument("--session", type=Path, default=SESSION_FILE, help="标准会话文件路径（默认 .lynkco_session.json）")
    ap.add_argument("--mobile", help="手机号")
    ap.add_argument("--code", help="短信验证码（不给则交互输入）")
    ap.add_argument("--challenge", help="已通过极验核验的 lotNumber")
    ap.add_argument("--gt-json", help="极验 4 字段 JSON 字符串或文件路径（自动完成服务端二次校验）")
    ap.add_argument("--password", help="登录密码（自动 AesCrypto 加密）")
    ap.add_argument("--device-id", default="", help="指定 32 位 deviceId（默认沿用已有会话或自动生成）")

    ap.add_argument("--geetest-config", action="store_true", help="获取极验 Geetest v4 配置")
    ap.add_argument("--send-sms", action="store_true", help="发短信验证码（需 --gt-json 或 --challenge）")
    ap.add_argument("--sms", action="store_true", help="短信验证码登录")
    ap.add_argument("--pwd", action="store_true", help="极验 + 密码登录")
    ap.add_argument("--check", action="store_true", help="校验 token 是否有效")
    ap.add_argument("--refresh", action="store_true", help="使用 refreshToken 刷新 UAA token")
    ap.add_argument("--token", help="要校验的 token（默认读取 .lynkco_session.json / .lynkco_token）")
    ap.add_argument("--export-ql", action="store_true", help="导出为青龙面板 LYNKCO_ACCOUNTS 环境变量格式")
    ap.add_argument("--ql-format", choices=("json", "hash"), default="json", help="青龙导出格式（默认 json）")
    ap.add_argument("--remark", default="", help="导出青龙变量时的账号备注名")
    ap.add_argument("--explain", action="store_true", help="说明极验滑块获取方式")
    ap.add_argument("--debug", action="store_true")
    ap.add_argument("--selftest", action="store_true", help="离线自检加密与解析逻辑")
    args = ap.parse_args()

    if args.selftest:
        sys.exit(selftest())
    if args.explain:
        explain_slider()
        return

    existing_sess = load_session_dict(args.session)
    dev_id = args.device_id.strip() or str(existing_sess.get("uaa_device_id") or uuid.uuid4().hex)

    # ---- 导出青龙格式
    if args.export_ql:
        if not existing_sess.get("uaa_token") and not existing_sess.get("uaa_refresh_token"):
            print(f"未在 {args.session} 中找到有效会话，请先登录。", file=sys.stderr)
            sys.exit(2)
        print(format_ql_export(existing_sess, fmt=args.ql_format, remark=args.remark))
        return

    c = AuthClient(host=args.host, debug=args.debug)

    # ---- 获取极验配置
    if args.geetest_config:
        http, r = c.get_geetest_config()
        print(f"[{http}] {json.dumps(r, ensure_ascii=False, indent=2)}")
        d = r.get("data") if isinstance(r.get("data"), dict) else {}
        if d.get("resourcePath") and d.get("captchaId"):
            print(f"\n极验页面 URL: {d['resourcePath']}?captchaId={d['captchaId']}")
        return

    # ---- 校验 token
    if args.check:
        token = args.token or load_token(session_path=args.session)
        if not token:
            print("没有 token 可校验，请先登录。", file=sys.stderr)
            sys.exit(2)
        _, r = c.user_info(token)
        print(json.dumps(r, ensure_ascii=False)[:500])
        ok = str(r.get("code")) in ("success", "200")
        print("token 有效" if ok else "token 无效或已过期（可尝试 python lynkco_login.py --refresh）")
        sys.exit(0 if ok else 1)

    # ---- 刷新 token
    if args.refresh:
        ref = str(existing_sess.get("uaa_refresh_token") or os.environ.get("LYNKCO_REFRESH_TOKEN", "")).strip()
        if not ref:
            print("未找到 refreshToken，请先完成登录。", file=sys.stderr)
            sys.exit(2)
        http, r = c.refresh_token(ref, dev_id)
        print(f"[{http}] {json.dumps(r, ensure_ascii=False)[:600]}")
        tok = extract_token(r)
        if str(r.get("code")) != "success" or not tok.get("token"):
            print("刷新失败，请重新登录。", file=sys.stderr)
            sys.exit(1)
        new_tok, _ = save_session(tok, dev_id, session_path=args.session)
        print(f"\n刷新成功，已更新 {args.session}")
        print(f"accessToken: {new_tok[:24]}...")
        return

    # 通用极验二次校验辅助
    def _resolve_challenge() -> str:
        if args.gt_json:
            gt = parse_geetest_json(args.gt_json)
            v_http, v_res = c.validate_geetest_v4(gt["lotNumber"], gt["passToken"], gt["genTime"], gt["captchaOutput"])
            print(f"[Geetest 核验 {v_http}] {json.dumps(v_res, ensure_ascii=False)[:400]}")
            v_data = v_res.get("data") if isinstance(v_res.get("data"), dict) else {}
            if v_res.get("code") != "success" or not v_data.get("pass"):
                print("极验服务端二次核验未通过。", file=sys.stderr)
                sys.exit(1)
            return gt["lotNumber"]
        return (args.challenge or "").strip()

    # ---- 发短信
    if args.send_sms:
        if not args.mobile:
            print("需要 --mobile", file=sys.stderr)
            sys.exit(2)
        challenge = _resolve_challenge()
        if not challenge:
            print("需要 --gt-json 或 --challenge", file=sys.stderr)
            explain_slider()
            sys.exit(2)
        http, r = c.send_sms(args.mobile, challenge)
        print(f"[{http}] {json.dumps(r, ensure_ascii=False)[:500]}")
        if str(r.get("code")) in ("success", "200"):
            print("\n短信已发送，收到验证码后运行：")
            print(f"  python lynkco_login.py --sms --mobile {args.mobile} --code <验证码>")
            return
        sys.exit(1)

    # ---- 短信登录
    if args.sms:
        if not args.mobile:
            print("需要 --mobile", file=sys.stderr)
            sys.exit(2)
        code_str = (args.code or "").strip()
        if not code_str:
            code_str = input("请输入收到的短信验证码：").strip()
        if not code_str:
            print("未输入验证码。", file=sys.stderr)
            sys.exit(2)

        http, r = c.sms_login(args.mobile, code_str, device_id=dev_id)
        print(f"\n[{http}] {json.dumps(r, ensure_ascii=False)[:600]}")
        if str(r.get("code")) not in ("success", "200"):
            print("\n登录失败。")
            sys.exit(1)

        tok = extract_token(r)
        if not tok:
            print("响应里没找到 token 字段。", file=sys.stderr)
            sys.exit(1)

        token, merged = save_session(tok, dev_id, session_path=args.session)
        if merged.get("account_id"):
            try:
                c.bind_device(token, merged["account_id"], dev_id)
            except Exception:
                pass
        print(f"\n登录成功，已保存到 {args.session}（同时兼容 {TOKEN_FILE}）")
        print(f"accessToken: {token[:24]}...")
        print("\n下一步可用命令：")
        print("  python lynkco_sign.py                 # 立即签到")
        print("  python lynkco_collect.py --daily      # 执行全套每日任务")
        print("  python lynkco_login.py --export-ql    # 导出青龙面板环境变量")
        return

    # ---- 密码登录
    if args.pwd:
        if not args.mobile or not args.password:
            print("需要 --mobile 和 --password", file=sys.stderr)
            sys.exit(2)
        challenge = _resolve_challenge()
        if not challenge:
            print("需要 --gt-json 或 --challenge", file=sys.stderr)
            explain_slider()
            sys.exit(2)
        http, r = c.pwd_login(args.mobile, args.password, challenge, device_id=dev_id)
        print(f"[{http}] {json.dumps(r, ensure_ascii=False)[:500]}")
        if str(r.get("code")) == "untrusted.device":
            print("\n该 deviceId 为新设备，触发了 untrusted.device 风控；请先完成一次短信验证码登录完成设备绑定。")
            sys.exit(1)
        if str(r.get("code")) not in ("success", "200"):
            print("\n登录失败。")
            sys.exit(1)
        tok = extract_token(r)
        if tok:
            token, merged = save_session(tok, dev_id, session_path=args.session)
            if merged.get("account_id"):
                try:
                    c.bind_device(token, merged["account_id"], dev_id)
                except Exception:
                    pass
            print(f"\n登录成功，已保存到 {args.session}")
            print(f"accessToken: {token[:24]}...")
        return

    ap.print_help()


if __name__ == "__main__":
    main()
