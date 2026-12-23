#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
new Env('领克APP每日任务');
cron: 17 9,21 * * *

领克 APP (Lynk & Co v4.3.x) 青龙面板专用多账号无人值守脚本

核心特性：
1. 单文件零强制外部依赖：仅需 Python 3.8+ 标准库即可完整运行（自动兼容 requests / cryptography / pycryptodome，无第三方库时无缝回退 urllib + 内置纯 Python AES-128-CBC）。
2. 全格式多账号支持：通过环境变量 LYNKCO_ACCOUNTS（支持青龙同名多条自动 & 拼接、换行、@、JSON 对象/数组、token#refresh#deviceId#备注、键值对、纯 token），同时兼容 LYNKCO_SESSION / LYNKCO_TOKEN。
3. 双层 Token 续期保活：
   - 默认自动启用本地持久化状态文件（.lynkco_ql_state.json），跨次执行自动继承轮转后的最新 Token，若用户在青龙修改了环境变量则自动热替换。
   - 可选配置 QL_CLIENT_ID / QL_CLIENT_SECRET 通过青龙 OpenAPI 自动回写刷新后的环境变量。
4. 全套幂等每日任务（均可独立开关）：
   - 每日原生安全签到（Native 203760416 + KeyVault SIGN_IN 动态防重放签名 + 40002 重试 + 旧版兜底）
   - 分享热爱任务（幂等检测 + 随机探索文章 + 分享码 + 模拟浏览完整闭环）
   - 随机文章自动评论（默认关闭，支持自定义多行评论池 + 每日至多评论一次本地去重）
   - 领地伙伴到店打卡（幂等检测 + 自动筛选可用门店 + 无头遇极验风控自动温和跳过）
   - 领券中心免费优惠券一键拉取（永久跳过 Co 积分兑换券，自动跳过门槛不符券）
   - 可选 GRIC 实时车况速览与低油量/低电瓶电压提醒
5. 通知集成：自动调用青龙内置 notify.py，同时支持 PushPlus / Server酱 / 企微 / 飞书 / 钉钉 / Bark / Telegram / ntfy 8 渠道直推与按需静默模式。

详细部署教程与全部环境变量说明请查阅同仓库文档：QINGLONG_GUIDE.md
"""

from __future__ import annotations

import argparse
import base64
import datetime as dt
import email.utils
import gzip
import hashlib
import hmac
import importlib.util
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

SCRIPT_VERSION = "1.0.0"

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
P_SIGN_CALENDAR = "/up/api/v1/user/sign/sign/info"
P_SIGN_CARD = "/up/api/v1/userReward/getContinueDaysAndSignCard"
P_SIGN_OLD = "/up/api/v1/user/sign"
P_ENERGY_FLOW = "/app/energy/growth/flow"
P_EXPLORE_SQUARE = "/app/explore/home-page/square/index2"
P_USER_COUNT_ALT = "/wx-miniprogram/v2/user/manage/all/count"
P_USER_COUNT = "/app/setUp/all/count"
P_MY_ENERGY = "/app/energy/myEnergy"
P_USER_SELF = "/wx-miniprogram/setUp/user/self/info"
PARTNER_SCAN_PAGE = (
    "https://h5.lynkco.com/app-h5/dist/web/pages/club/partners/"
    "publishEval/page-publish-eval.html"
)
SHARE_PAGE = "https://h5.lynkco.com/app-h5/dist/web/pages/exploration/article/index.html"
DEFAULT_SHARE_CONTENT_ID = "2072260486405246976"
DEFAULT_PARTNER_CONTENT = "门店环境不错，服务热情，值得推荐！"
DEFAULT_COMMENT_CONTENT = "写得真好，感谢分享！"
TASK_ID_SIGN = "8"
TASK_ID_SHARE = "10"

# ======================== GRIC Gateway v2.1 Constants ========================
GRIC_HOST_AUTH = "https://gric-api.geely.com"
GRIC_HOST_DEFAULT_TSP = "https://gric-hf-api.geely.com"
GRIC_APP_ID = "GEELYCNCH001M0001"
GRIC_SIGN_VERSION = "2.1"
GRIC_APP_SECRET = b"e70024ed24bda3cbd4a6295ed3fac5aa"
GRIC_AES_KEY = b"2cd8bafdd1c4789a"
GRIC_AES_IV = b"765a61ce8a29a2e1"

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

BEIJING_TZ = dt.timezone(dt.timedelta(hours=8))

try:
    import requests as _requests
    _HTTP_SESSION = _requests.Session()
except Exception:
    _requests = None
    _HTTP_SESSION = None


# ======================== Time & Env Helpers ========================
def _now_ms() -> int:
    return int(time.time() * 1000)


def _now_bj() -> dt.datetime:
    return dt.datetime.now(BEIJING_TZ)


def _now_bj_str() -> str:
    return _now_bj().strftime("%Y-%m-%d %H:%M:%S (UTC+8)")


def _today_bj_str() -> str:
    return _now_bj().strftime("%Y-%m-%d")


def _env_str(name: str, default: str = "") -> str:
    val = os.environ.get(name)
    return val.strip() if val is not None and val.strip() != "" else default


def _env_bool(name: str, default: bool = False) -> bool:
    raw = os.environ.get(name, "").strip().lower()
    if not raw:
        return default
    return raw in ("1", "true", "yes", "on", "y")


def _env_int(name: str, default: int) -> int:
    raw = os.environ.get(name, "").strip()
    if not raw:
        return default
    try:
        return int(raw)
    except ValueError:
        return default


def _env_float(name: str, default: float) -> float:
    raw = os.environ.get(name, "").strip()
    if not raw:
        return default
    try:
        return float(raw)
    except ValueError:
        return default


def _mask_text(val: str) -> str:
    val = str(val or "").strip()
    if not val:
        return "***"
    if len(val) <= 2:
        return val[0] + "*"
    if len(val) <= 4:
        return val[0] + "**" + val[-1]
    return f"{val[:2]}***{val[-2:]}"


def _mask_vin(vin: str) -> str:
    vin = str(vin or "").strip()
    if len(vin) <= 7:
        return _mask_text(vin)
    return f"{vin[:3]}***{vin[-4:]}"


def _is_biz_ok(resp: dict[str, Any]) -> bool:
    return str(resp.get("code")) in ("200", "success") or resp.get("success") is True


def normalize_token(value: Any) -> str:
    """剥掉 bearer 前缀（对齐 lynkauto storage.normalize_token）。

    只剥真正的 `bearer<token>` 形式，不误伤 `bearer-xxx` 这类测试/占位串。
    """
    s = str(value or "").strip()
    if s[:6].lower() == "bearer" and (len(s) == 6 or s[6] != "-"):
        s = s[6:].strip()
    return s


def bearer_token(value: Any) -> str:
    """H5 partner 通道（打卡/评论/能量流水/门店）要求 `bearer<uuid>` 形态。"""
    bare = normalize_token(value)
    return f"bearer{bare}" if bare else ""


def looks_auth_failed(resp: dict[str, Any]) -> bool:
    """判定响应是否是 token 形态不匹配导致的鉴权失败（用于 bearer/bare 自动回退）。"""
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
    """shareCode 必须是 16 位以上的十六进制串（lynkauto tasks.do_share_task 同款护栏）。"""
    return bool(re.match(r"^[A-Fa-f0-9]{16,}$", str(code or "").strip()))


def build_share_link(content_id: str, share_code: str = "") -> str:
    deep = f"lynkco://wx/?routeUrl=/pages/exploration/article/index.js?id={content_id}"
    link = f"{SHARE_PAGE}?id={content_id}&isShare={urllib.parse.quote(deep, safe='')}"
    if share_code:
        link += f"&shareCode={share_code}"
    return link


def parse_sign_rewards(data: dict[str, Any]) -> str:
    """把签到返回的奖励字段拼成 '+X 能量体，+Y Co积分，+Z 补签卡'。"""
    rewards: list[str] = []
    if data.get("rewardEnergyNumber"):
        rewards.append(f"+{data['rewardEnergyNumber']} 能量体")
    if data.get("rewardPointNumber"):
        rewards.append(f"+{data['rewardPointNumber']} Co积分")
    if data.get("rewardSignCardNumber"):
        rewards.append(f"+{data['rewardSignCardNumber']} 补签卡")
    return "，".join(rewards)


def extract_store(resp: dict[str, Any]) -> dict[str, Any]:
    """兼容 {data:{...}} 与 {data:{data:{...}}} 两种门店详情结构（对齐 lynkauto extras._extract_store）。"""
    data = resp.get("data")
    raw: Any = data if isinstance(data, dict) else resp
    if isinstance(raw, dict) and isinstance(raw.get("data"), dict):
        raw = raw["data"]
    if not isinstance(raw, dict):
        return {}
    keys = ("hbId", "hbName", "longitude", "latitude", "city", "cityCode", "province", "provinceCode")
    return {k: raw.get(k) for k in keys if raw.get(k) is not None}


def build_dimensions(contact_resp: dict[str, Any], star: int = 5) -> list[dict[str, Any]]:
    """把 1~5 星映射成 20~100 分评分维度（对齐 lynkauto extras._dimensions）。"""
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
    """递归提取文章详情里的 authorId / 封面 / 标题（对齐 lynkauto extras._article_meta）。"""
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
    """在探索广场响应树里递归找第一个 articleId（对齐 lynkauto extras._find_article）。"""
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


def _decode_jwt_payload(token: str) -> dict[str, Any]:
    parts = token.split(".")
    if len(parts) < 2:
        return {}
    payload = parts[1]
    payload += "=" * (-len(payload) % 4)
    try:
        obj = json.loads(base64.urlsafe_b64decode(payload).decode("utf-8"))
        return obj if isinstance(obj, dict) else {}
    except Exception:
        return {}


# ======================== Pure-Python AES-128-CBC Fallback ========================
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


def _aes128_expand_key(key: bytes) -> list[list[int]]:
    if len(key) != 16:
        raise ValueError("AES-128 key must be 16 bytes")
    w = [list(key[i : i + 4]) for i in range(0, 16, 4)]
    for i in range(4, 44):
        temp = list(w[i - 1])
        if i % 4 == 0:
            temp = [_AES_SBOX[temp[1]] ^ _AES_RCON[i // 4 - 1], _AES_SBOX[temp[2]], _AES_SBOX[temp[3]], _AES_SBOX[temp[0]]]
        w.append([w[i - 4][j] ^ temp[j] for j in range(4)])
    return [sum(w[r * 4 : (r + 1) * 4], []) for r in range(11)]


def _aes128_encrypt_block(block: bytes, round_keys: list[list[int]]) -> bytes:
    s = [block[i] ^ round_keys[0][i] for i in range(16)]
    for r in range(1, 11):
        s = [_AES_SBOX[b] for b in s]
        # ShiftRows (column-major state)
        s = [
            s[0], s[5], s[10], s[15],
            s[4], s[9], s[14], s[3],
            s[8], s[13], s[2], s[7],
            s[12], s[1], s[6], s[11],
        ]
        if r < 10:
            out = [0] * 16
            for c in range(4):
                i = c * 4
                a0, a1, a2, a3 = s[i], s[i + 1], s[i + 2], s[i + 3]
                t = a0 ^ a1 ^ a2 ^ a3
                out[i] = a0 ^ t ^ _xtime(a0 ^ a1)
                out[i + 1] = a1 ^ t ^ _xtime(a1 ^ a2)
                out[i + 2] = a2 ^ t ^ _xtime(a2 ^ a3)
                out[i + 3] = a3 ^ t ^ _xtime(a3 ^ a0)
            s = out
        rk = round_keys[r]
        s = [s[i] ^ rk[i] for i in range(16)]
    return bytes(s)


def _pure_aes128_cbc_encrypt(data: bytes, key: bytes, iv: bytes) -> bytes:
    if len(key) != 16 or len(iv) != 16:
        raise ValueError("AES-128-CBC requires 16-byte key and IV")
    pad_len = 16 - (len(data) % 16)
    padded = data + bytes([pad_len]) * pad_len
    rks = _aes128_expand_key(key)
    prev = iv
    out = bytearray()
    for off in range(0, len(padded), 16):
        blk = bytes(padded[off + i] ^ prev[i] for i in range(16))
        enc = _aes128_encrypt_block(blk, rks)
        out.extend(enc)
        prev = enc
    return bytes(out)


def aes128_cbc_encrypt(data: bytes, key: bytes, iv: bytes) -> bytes:
    """Encrypt with PKCS7 padding; prefers cryptography/pycryptodome, falls back to pure-Python AES-128."""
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
        pass
    return _pure_aes128_cbc_encrypt(data, key, iv)


def aes_encrypt_vin(vin: str) -> str:
    return base64.b64encode(aes128_cbc_encrypt(vin.encode("utf-8"), GRIC_AES_KEY, GRIC_AES_IV)).decode("ascii")


# ======================== HTTP Client ========================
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
                try:
                    data = resp.json() if resp.text.strip() else {}
                    if not isinstance(data, dict):
                        data = {"raw": data}
                except Exception:
                    data = {"raw": resp.text[:500]}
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
                raw = exc.read()
                text = raw.decode("utf-8", errors="replace")
            try:
                data = json.loads(text) if text.strip() else {}
                if not isinstance(data, dict):
                    data = {"raw": data}
            except Exception:
                data = {"raw": text[:500]}
            return status, data
        except Exception as exc:
            last_exc = exc
            if attempt < retries:
                time.sleep(0.8 * (attempt + 1))
                continue
            raise
    raise RuntimeError(f"HTTP 请求失败: {last_exc}")


# ======================== Session & Account Model ========================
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

    def ensure_device_ids(self) -> None:
        if not self.uaa_device_id:
            self.uaa_device_id = uuid.uuid4().hex
        if not self.gric_device_id:
            self.gric_device_id = str(uuid.uuid4())

    @classmethod
    def from_mapping(cls, raw: dict[str, Any]) -> "LynkCoSession":
        def _pick(*keys: str, default: Any = "") -> Any:
            for k in keys:
                if k in raw and raw[k] not in (None, ""):
                    return raw[k]
            return default

        def _int(*keys: str) -> int:
            v = _pick(*keys, default=0)
            try:
                return int(v or 0)
            except (TypeError, ValueError):
                return 0

        s = cls(
            uaa_token=str(_pick("uaa_token", "uaaToken", "token", "accessToken")).strip(),
            uaa_refresh_token=str(_pick("uaa_refresh_token", "uaaRefreshToken", "refresh_token", "refreshToken", "refresh")).strip(),
            uaa_expire_at=_int("uaa_expire_at", "uaaExpireAt", "expireAt"),
            uaa_refresh_expire_at=_int("uaa_refresh_expire_at", "uaaRefreshExpireAt", "refreshExpireAt"),
            uaa_device_id=str(_pick("uaa_device_id", "uaaDeviceId", "device_id", "deviceId")).strip(),
            account_id=str(_pick("account_id", "accountId")).strip(),
            gric_access_token=str(_pick("gric_access_token", "gricAccessToken")).strip(),
            gric_refresh_token=str(_pick("gric_refresh_token", "gricRefreshToken")).strip(),
            gric_expire_at=_int("gric_expire_at", "gricExpireAt"),
            gric_device_id=str(_pick("gric_device_id", "gricDeviceId")).strip(),
            gric_user_id=str(_pick("gric_user_id", "gricUserId")).strip(),
        )
        s.ensure_device_ids()
        return s

    def to_dict(self) -> dict[str, Any]:
        self.ensure_device_ids()
        return asdict(self)

    def to_json(self) -> str:
        return json.dumps(self.to_dict(), ensure_ascii=False, separators=(",", ":"))


@dataclass
class AccountConfig:
    index: int
    remark: str
    session: LynkCoSession
    source_env: str
    source_format: str   # "json" | "hash" | "kv" | "raw" | "file"
    source_hash: str
    raw_entry: str

    def format_updated_value(self) -> str:
        if self.source_format == "json":
            d = self.session.to_dict()
            if self.remark:
                d["remark"] = self.remark
            return json.dumps(d, ensure_ascii=False, separators=(",", ":"))
        if self.source_format == "hash":
            parts = [
                self.session.uaa_token,
                self.session.uaa_refresh_token,
                self.session.uaa_device_id,
            ]
            if self.remark:
                parts.append(self.remark)
            return "#".join(parts)
        if self.source_format == "kv":
            parts = [f"token={self.session.uaa_token}"]
            if self.session.uaa_refresh_token:
                parts.append(f"refresh={self.session.uaa_refresh_token}")
            if self.session.uaa_device_id:
                parts.append(f"deviceId={self.session.uaa_device_id}")
            if self.remark:
                parts.append(f"remark={self.remark}")
            return ";".join(parts)
        return self.session.uaa_token


# ======================== Multi-Account Parser ========================
def _split_account_entries(raw: str) -> list[str]:
    text = raw.strip()
    if not text:
        return []
    # 1. Try whole JSON (dict or list of dicts)
    if text[0] in "{[":
        try:
            parsed = json.loads(text)
            if isinstance(parsed, dict):
                return [json.dumps(parsed, ensure_ascii=False, separators=(",", ":"))]
            if isinstance(parsed, list):
                return [
                    json.dumps(item, ensure_ascii=False, separators=(",", ":"))
                    if isinstance(item, dict)
                    else str(item).strip()
                    for item in parsed
                    if item
                ]
        except Exception:
            pass

    # 2. Lexer split on top-level newlines / & / @ (never splitting inside JSON {...})
    entries: list[str] = []
    buf: list[str] = []
    brace_depth = 0
    in_str = False
    escape = False
    for ch in text:
        if in_str:
            buf.append(ch)
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == '"':
                in_str = False
            continue
        if ch == '"':
            in_str = True
            buf.append(ch)
            continue
        if ch == "{":
            brace_depth += 1
            buf.append(ch)
            continue
        if ch == "}":
            brace_depth = max(0, brace_depth - 1)
            buf.append(ch)
            continue
        if brace_depth == 0 and ch in ("\n", "\r", "&", "@"):
            seg = "".join(buf).strip()
            if seg and not seg.startswith("#"):
                entries.append(seg)
            buf = []
        else:
            buf.append(ch)
    tail = "".join(buf).strip()
    if tail and not tail.startswith("#"):
        entries.append(tail)
    return entries


def _parse_single_account(entry: str, idx: int, source_env: str) -> AccountConfig | None:
    seg = entry.strip()
    if not seg:
        return None
    src_hash = hashlib.sha256(seg.encode("utf-8")).hexdigest()[:16]

    # Format A: JSON object
    if seg.startswith("{"):
        try:
            obj = json.loads(seg)
            if not isinstance(obj, dict):
                return None
            sess = LynkCoSession.from_mapping(obj)
            if not sess.uaa_token and not sess.uaa_refresh_token:
                return None
            remark = str(obj.get("remark") or obj.get("name") or obj.get("alias") or "").strip()
            return AccountConfig(idx, remark, sess, source_env, "json", src_hash, seg)
        except Exception:
            return None

    # Format B: token#refresh_token#device_id#remark
    if "#" in seg and "=" not in seg.split("#", 1)[0]:
        parts = [p.strip() for p in seg.split("#")]
        tok = parts[0] if len(parts) > 0 else ""
        ref = parts[1] if len(parts) > 1 else ""
        dev = parts[2] if len(parts) > 2 else ""
        rem = parts[3] if len(parts) > 3 else ""
        if not tok and not ref:
            return None
        sess = LynkCoSession.from_mapping({"uaa_token": tok, "uaa_refresh_token": ref, "uaa_device_id": dev})
        return AccountConfig(idx, rem, sess, source_env, "hash", src_hash, seg)

    # Format C: key=value;key2=value2
    if "=" in seg:
        kv: dict[str, str] = {}
        for part in re.split(r"[;|,]", seg):
            if "=" in part:
                k, v = part.split("=", 1)
                kv[k.strip()] = v.strip()
        sess = LynkCoSession.from_mapping(kv)
        if not sess.uaa_token and not sess.uaa_refresh_token:
            return None
        rem = str(kv.get("remark") or kv.get("name") or kv.get("alias") or "").strip()
        return AccountConfig(idx, rem, sess, source_env, "kv", src_hash, seg)

    # Format D: bare token string
    sess = LynkCoSession.from_mapping({"uaa_token": seg})
    return AccountConfig(idx, "", sess, source_env, "raw", src_hash, seg)


def load_accounts(accounts_file: Path | None = None) -> tuple[list[AccountConfig], str]:
    """Load one or more accounts from env vars (QL standard) or local session file."""
    env_candidates = (
        ("LYNKCO_ACCOUNTS", os.environ.get("LYNKCO_ACCOUNTS", "")),
        ("LYNKCO_SESSION", os.environ.get("LYNKCO_SESSION", "")),
        ("LYNKCO_COOKIE", os.environ.get("LYNKCO_COOKIE", "")),
    )
    for env_name, raw in env_candidates:
        if raw and raw.strip():
            entries = _split_account_entries(raw)
            accounts: list[AccountConfig] = []
            for idx, entry in enumerate(entries, start=1):
                acc = _parse_single_account(entry, idx, env_name)
                if acc is not None:
                    accounts.append(acc)
            if accounts:
                return accounts, env_name

    # Single-account LYNKCO_TOKEN fallback
    single_tok = _env_str("LYNKCO_TOKEN")
    single_ref = _env_str("LYNKCO_REFRESH_TOKEN")
    if single_tok or single_ref:
        raw_desc = f"{single_tok}#{single_ref}#{_env_str('LYNKCO_DEVICE_ID')}"
        sess = LynkCoSession.from_mapping({
            "uaa_token": single_tok,
            "uaa_refresh_token": single_ref,
            "uaa_device_id": _env_str("LYNKCO_DEVICE_ID"),
        })
        acc = AccountConfig(
            index=1,
            remark=_env_str("LYNKCO_REMARK"),
            session=sess,
            source_env="LYNKCO_TOKEN",
            source_format="raw",
            source_hash=hashlib.sha256(raw_desc.encode("utf-8")).hexdigest()[:16],
            raw_entry=single_tok,
        )
        return [acc], "LYNKCO_TOKEN"

    # File fallback (CLI --accounts-file or local .lynkco_session.json)
    candidates: list[Path] = []
    if accounts_file:
        candidates.append(accounts_file)
    candidates.append(Path(__file__).resolve().parent / ".lynkco_session.json")
    for p in candidates:
        if p.exists():
            raw = p.read_text(encoding="utf-8").strip()
            entries = _split_account_entries(raw)
            accounts = []
            for idx, entry in enumerate(entries, start=1):
                acc = _parse_single_account(entry, idx, f"FILE:{p.name}")
                if acc is not None:
                    acc.source_format = "file"
                    accounts.append(acc)
            if accounts:
                return accounts, f"FILE:{p}"
    return [], ""


# ======================== Persistent State Store ========================
class QLStateStore:
    """Persists rotated tokens and daily comment markers across QingLong runs."""

    def __init__(self, path: Path):
        self.path = path
        self.data: dict[str, Any] = {"version": 1, "accounts": {}, "comment_dates": {}}
        self._load()

    def _load(self) -> None:
        if not self.path.exists():
            return
        try:
            raw = json.loads(self.path.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                self.data["accounts"] = raw.get("accounts") if isinstance(raw.get("accounts"), dict) else {}
                self.data["comment_dates"] = raw.get("comment_dates") if isinstance(raw.get("comment_dates"), dict) else {}
        except Exception:
            pass

    def _slot_key(self, acc: AccountConfig) -> str:
        if acc.session.account_id:
            return f"acc:{acc.session.account_id}"
        return f"slot:{acc.index}"

    def hydrate(self, acc: AccountConfig) -> bool:
        """
        If env config has NOT changed since last run (same source_hash),
        restore newer rotated tokens from local state file.
        Returns True if cached rotated tokens were applied.
        """
        accounts_map: dict[str, Any] = self.data["accounts"]
        rec = accounts_map.get(self._slot_key(acc))
        if not isinstance(rec, dict):
            # Secondary match by source_hash (in case user reordered accounts)
            for candidate in accounts_map.values():
                if isinstance(candidate, dict) and candidate.get("source_hash") == acc.source_hash:
                    rec = candidate
                    break
        if not isinstance(rec, dict):
            return False
        if rec.get("source_hash") != acc.source_hash:
            # Env var changed by user -> trust the new env var credentials!
            return False
        cached_sess = rec.get("session")
        if not isinstance(cached_sess, dict):
            return False
        restored = LynkCoSession.from_mapping(cached_sess)
        if restored.uaa_token or restored.uaa_refresh_token:
            acc.session = restored
            return True
        return False

    def has_commented_today(self, account_id: str, slot_key: str, today_str: str) -> bool:
        cd = self.data.get("comment_dates") or {}
        if account_id and cd.get(f"acc:{account_id}") == today_str:
            return True
        return cd.get(slot_key) == today_str

    def mark_commented_today(self, account_id: str, slot_key: str, today_str: str) -> None:
        cd = self.data.setdefault("comment_dates", {})
        if account_id:
            cd[f"acc:{account_id}"] = today_str
        cd[slot_key] = today_str

    def update_account(self, acc: AccountConfig, status: str) -> None:
        key = self._slot_key(acc)
        self.data.setdefault("accounts", {})[key] = {
            "source_hash": acc.source_hash,
            "remark": acc.remark,
            "session": acc.session.to_dict(),
            "last_run_at": _now_bj_str(),
            "last_status": status,
        }

    def save(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_name(f"{self.path.name}.tmp.{os.getpid()}")
        tmp.write_text(json.dumps(self.data, ensure_ascii=False, indent=2), encoding="utf-8")
        try:
            os.chmod(tmp, 0o600)
        except Exception:
            pass
        os.replace(tmp, self.path)


# ======================== QingLong OpenAPI Writeback (Optional) ========================
def writeback_qinglong_envs(accounts: list[AccountConfig], env_name: str, mutated_indices: set[int]) -> str:
    """Optionally write rotated sessions back to QingLong Panel via official OpenAPI."""
    client_id = _env_str("QL_CLIENT_ID")
    client_secret = _env_str("QL_CLIENT_SECRET")
    if not (client_id and client_secret):
        return ""
    if not mutated_indices:
        return ""
    if not env_name or env_name.startswith("FILE:"):
        return ""

    ql_url = _env_str("QL_URL", "http://127.0.0.1:5700").rstrip("/")
    target_env = _env_str("QL_ENV_NAME", env_name)

    try:
        qs = urllib.parse.urlencode({"client_id": client_id, "client_secret": client_secret})
        st, auth_res = _http_json("GET", f"{ql_url}/open/auth/token?{qs}", {"Accept": "application/json"}, retries=1)
        token = ((auth_res.get("data") or {}).get("token")) if isinstance(auth_res.get("data"), dict) else ""
        if st != 200 or not token:
            return f"青龙 OpenAPI 鉴权失败 (HTTP {st})"

        hdr = {
            "Authorization": f"Bearer {token}",
            "Content-Type": "application/json",
            "Accept": "application/json",
        }
        st_l, list_res = _http_json(
            "GET",
            f"{ql_url}/open/envs?searchValue={urllib.parse.quote(target_env, safe='')}",
            hdr,
            retries=1,
        )
        envs = list_res.get("data") if isinstance(list_res.get("data"), list) else []
        matched = [e for e in envs if isinstance(e, dict) and e.get("name") == target_env and int(e.get("status", 0)) == 0]
        if st_l != 200 or not matched:
            return f"青龙 OpenAPI 未找到启用的环境变量 `{target_env}`"

        updated_count = 0
        if len(matched) == len(accounts):
            # 1-to-1 mapping: each QingLong env row holds 1 account
            for env_item, acc in zip(matched, accounts):
                if acc.index not in mutated_indices:
                    continue
                payload: dict[str, Any] = {
                    "name": target_env,
                    "value": acc.format_updated_value(),
                    "remarks": env_item.get("remarks") or acc.remark or "",
                }
                if "id" in env_item:
                    payload["id"] = env_item["id"]
                elif "_id" in env_item:
                    payload["_id"] = env_item["_id"]
                st_u, _ = _http_json("PUT", f"{ql_url}/open/envs", hdr, json.dumps(payload, ensure_ascii=False).encode("utf-8"), retries=1)
                if st_u == 200:
                    updated_count += 1
        elif len(matched) == 1:
            # Single QingLong env row holds all accounts
            env_item = matched[0]
            if len(accounts) == 1:
                new_val = accounts[0].format_updated_value()
            elif all(a.source_format == "json" for a in accounts):
                new_val = json.dumps(
                    [dict(a.session.to_dict(), **({"remark": a.remark} if a.remark else {})) for a in accounts],
                    ensure_ascii=False,
                    separators=(",", ":"),
                )
            else:
                new_val = "\n".join(a.format_updated_value() for a in accounts)
            payload = {
                "name": target_env,
                "value": new_val,
                "remarks": env_item.get("remarks") or "",
            }
            if "id" in env_item:
                payload["id"] = env_item["id"]
            elif "_id" in env_item:
                payload["_id"] = env_item["_id"]
            st_u, _ = _http_json("PUT", f"{ql_url}/open/envs", hdr, json.dumps(payload, ensure_ascii=False).encode("utf-8"), retries=1)
            if st_u == 200:
                updated_count = len(mutated_indices)
        else:
            return f"青龙变量 `{target_env}` 条数({len(matched)})与账号数({len(accounts)})不一致，已仅保活到本地状态文件"

        return f"青龙 OpenAPI 已回写 {updated_count} 个账号到 `{target_env}`"
    except Exception as exc:
        return f"青龙 OpenAPI 回写异常（本地状态文件仍已保活）: {exc}"


# ======================== Gateway Signers ========================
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


def build_gric_signature(
    method: str,
    url: str,
    headers: dict[str, str],
    body_json: str | None = None,
) -> tuple[str, str]:
    hdr_items = []
    for k, v in headers.items():
        lk = k.lower()
        if lk in GRIC_TO_BE_SIGNED_HEADERS and v is not None:
            if lk == "authorization" and v == "":
                continue
            hdr_items.append((lk, str(v)))
    hdr_items.sort(key=lambda item: item[0])
    s_hdr = "".join(f"{k}:{v}\n" for k, v in hdr_items)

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


# ======================== LynkCo API Client ========================
class SessionExpiredError(RuntimeError):
    """Raised when both UAA token and refreshToken are invalid or expired."""


class LynkCoQLClient:
    DEFAULT_COMMENT_POOL: tuple[str, ...] = (
        "领克设计质感在线，日常出行好伙伴！",
        "分享很用心，给领克车主点赞！",
        "拍得真不错，领克的颜值和质感一直很能打。",
        "实用分享已收藏，祝一路平安顺畅！",
        "领克社区氛围真好，来支持一下精彩内容！",
        "细节体验写得很真实，感谢车友分享！",
    )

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
        """UAA H5 通道（204644386）请求。

        token_style 对齐 lynkauto-1.0.6 的通道差异：
          - "bare"   ：默认，剥掉 bearer 前缀（签到/分享/查询/领券等 h5_json 行为）
          - "bearer" ：bearer<uuid>（打卡/评论/能量流水等 partner_call 行为）
          - "raw"    ：原样发送（账号体系接口，如 /auth/user/info、access-code）
        """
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
        """领地伙伴 / 评论 / 能量流水专用（lynkauto partner_call 同构）。

        首选 `bearer<uuid>`（APP 体系 token 的合法形态），若网关返回
        `user-login-invalid-expired` / 401，则自动回退到裸 UUID 再试一次：
        实测小程序裸 token 下 check / growth/flow / 各类查询只认裸 UUID。
        """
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
            self.session.uaa_token = str(dto["token"])
            self.session.uaa_refresh_token = str(dto.get("refreshToken") or self.session.uaa_refresh_token)
            self.session.uaa_expire_at = int(dto.get("expireAt") or 0)
            self.session.uaa_refresh_expire_at = int(dto.get("refreshExpireAt") or 0)
            if self.session.uaa_token != old_tok or self.session.uaa_refresh_token != old_ref:
                self.session_mutated = True
            return True
        return False

    def ensure_uaa_token(self) -> dict[str, Any]:
        if not self.session.uaa_token and self.session.uaa_refresh_token:
            self.refresh_uaa_token()
        if not self.session.uaa_token:
            raise SessionExpiredError("缺少 uaa_token，请检查环境变量配置")
        if self.session.uaa_expire_at and _now_ms() >= (self.session.uaa_expire_at - 180_000):
            self.refresh_uaa_token()
        probe = self.request(HOST_APP_SERVICES, "GET", "/auth/user/info", token_style="raw")
        if probe.get("code") == "success":
            u = probe.get("data") if isinstance(probe.get("data"), dict) else {}
            if u.get("id"):
                self.session.account_id = str(u["id"])
            return probe
        if self.refresh_uaa_token():
            probe2 = self.request(HOST_APP_SERVICES, "GET", "/auth/user/info", token_style="raw")
            if probe2.get("code") == "success":
                u = probe2.get("data") if isinstance(probe2.get("data"), dict) else {}
                if u.get("id"):
                    self.session.account_id = str(u["id"])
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
        """取 KeyVault 动态安全密钥，返回 (secret, sceneCode, err)。"""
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

    def run_daily_sign(self, dry_run: bool = False) -> dict[str, Any]:
        """每日安全签到（对齐 lynkauto-1.0.6 tasks.do_sign + action_sign）。

        KeyVault SIGN_IN 动态签名 → 40002 轮转重试 → 旧版 upgrade/sign 兜底 →
        解析奖励明细（能量体/Co积分/补签卡）→ 签后复核 day/info。
        """
        day_info = self.request(HOST_API_GW_TOC, "GET", P_SIGN_INFO)
        day_data = day_info.get("data") if isinstance(day_info.get("data"), dict) else {}
        if int(day_data.get("signStatus") or 0) == 1:
            return {"status": "skipped", "message": f"今日 ({day_data.get('date', '')}) 已签到，幂等跳过"}
        if dry_run:
            return {"status": "skipped", "message": f"[dry-run] 今日 ({day_data.get('date', '')}) 尚未签到，模拟跳过"}

        res: dict[str, Any] = {}
        last_err = ""
        secret, scene, err = self.fetch_sign_scene(SIGN_IN_SCENE_CODE)
        if err:
            last_err = err
        elif secret:
            for attempt in range(2):
                res = self._call_secured_sign(secret, scene)
                if str(res.get("code")) == "40002" and attempt == 0:
                    # 密钥已轮转（40002）：重取密钥后重试一次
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

    # ---------------- 任务状态与文章筛选 ----------------
    def get_task_status_map(self) -> dict[str, bool]:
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

    @classmethod
    def resolve_comment_pool(cls, raw_text: str = "", raw_b64: str = "") -> list[str]:
        combined = raw_text.strip()
        if raw_b64.strip():
            try:
                decoded = base64.b64decode(raw_b64.strip()).decode("utf-8", errors="ignore").strip()
                if decoded:
                    combined = f"{decoded}\n{combined}".strip() if combined else decoded
            except Exception:
                pass
        if not combined:
            return list(cls.DEFAULT_COMMENT_POOL)
        lines: list[str] = []
        for block in combined.splitlines():
            for seg in block.split("||"):
                s = seg.strip()
                if s:
                    lines.append(s)
        return lines or list(cls.DEFAULT_COMMENT_POOL)

    # ---------------- 2. 分享热爱 ----------------
    def run_auto_share(
        self,
        task_map: dict[str, bool],
        dry_run: bool = False,
        fallback_content_id: str = "",
    ) -> dict[str, Any]:
        """分享热爱任务闭环（对齐 lynkauto-1.0.6 tasks.do_share_task + action_share）。

        幂等检测 → 取文章（失败用 fallback/默认文章）→ getShareCode（校验 16+ 位十六进制）
        → reporting(99) → countingservice/add → shareReporting 匿名上报 →
        复核任务 10 状态并生成带 shareCode 的分享链接。
        """
        for name, done in task_map.items():
            if "分享热爱" in name and done:
                return {"status": "skipped", "message": "今日「分享热爱」任务已完成，幂等跳过"}
        if dry_run:
            return {"status": "skipped", "message": "[dry-run] 今日「分享热爱」未完成，模拟跳过"}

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

    # ---------------- 能量体到账判据（对齐 lynkauto-1.0.6 extras.py） ----------------
    def query_growth(self) -> int | None:
        """查真正的「能量体」= growth（all/count.growth）。"""
        for path, style in ((P_USER_COUNT, "bare"), (P_USER_COUNT_ALT, "bearer")):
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
        """能量体流水 /app/energy/growth/flow（最多 pages 页，每页 10 条）。"""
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
        """检查 since_ms 之后是否新增能量体到账流水。"""
        for row in self.energy_growth_flow():
            try:
                ts = int(row.get("createAt", 0))
            except (TypeError, ValueError):
                continue
            name = str(row.get("businessName", ""))
            if ts >= since_ms and (not keyword or keyword in name):
                return True, f"+{row.get('growth')} 能量体（{name or '任务奖励'}）"
        return False, "未发现新增能量体到账流水"

    # ---------------- 3. 随机文章自动评论 ----------------
    def run_auto_comment(
        self,
        task_map: dict[str, bool],
        comment_pool: list[str],
        target_article_id: str = "",
        already_commented_today: bool = False,
        dry_run: bool = False,
    ) -> dict[str, Any]:
        """随机文章评论（对齐 lynkauto-1.0.6 extras.comment_article）。

        取文：探索广场 square/index2 热/新文章 → 回退探索列表；详情走 partner 通道；
        递归提取 authorId/封面/标题；评论后以 growth 差额 + /app/energy/growth/flow 流水判定到账。
        """
        if already_commented_today:
            return {"status": "skipped", "message": "今日已执行过自动评论（本地去重），幂等跳过"}
        for name, done in task_map.items():
            if "评论" in name and done:
                return {"status": "skipped", "message": "今日评论任务已完成，幂等跳过"}
        if dry_run:
            return {"status": "skipped", "message": "[dry-run] 模拟跳过随机文章评论"}

        title = ""
        article_id = target_article_id.strip()
        if not article_id:
            latest = self._latest_square_article()
            if latest:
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

        text = random.choice(comment_pool or list(self.DEFAULT_COMMENT_POOL))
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

    # ---------------- 4. 领地伙伴到店打卡 ----------------
    def run_partner_clockin(
        self,
        task_map: dict[str, bool],
        content: str,
        target_hb_id: str = "",
        dry_run: bool = False,
        star: int = 5,
    ) -> dict[str, Any]:
        """领地伙伴到店打卡（对齐 lynkauto-1.0.6 extras.partner_clockin）。

        活动检测 → 选可用门店 → 门店详情/评分维度（star 1~5 → 20~100 分）→ 风控头提交 →
        以能量体 growth 差额 + /app/energy/growth/flow 流水判到账，不把 code:success 当成功。
        """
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
        if dry_run:
            return {"status": "skipped", "message": "[dry-run] 领地伙伴打卡活动进行中，模拟跳过"}

        chosen_id = target_hb_id.strip()
        store: dict[str, Any] = {}
        if chosen_id:
            detail_res = self.partner_request(
                "GET", f"/app/explore/partner/detail?hbId={urllib.parse.quote(chosen_id, safe='')}"
            )
            store = extract_store(detail_res) or {"hbId": chosen_id, "hbName": ""}
            chk = self.partner_request(
                "GET", f"/app/evaluate/partner/clockIn/rule/check?hbId={urllib.parse.quote(chosen_id, safe='')}"
            )
            cav = chk.get("data")
            available = cav is True or (isinstance(cav, dict) and bool(cav.get("available")))
            if not available:
                return {
                    "status": "warn",
                    "message": f"指定门店今日不可打卡（hbId={chosen_id}, code={chk.get('code')}）",
                }
        else:
            plist_res = self.partner_request("GET", "/app/explore/partner/list?pageNum=1&pageSize=10")
            pdata = plist_res.get("data")
            partners = pdata.get("items") if isinstance(pdata, dict) else (pdata if isinstance(pdata, list) else [])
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
            return {"status": "warn", "message": f"门店 {hb_name} 触发极验风控 ({code})，无头环境已跳过"}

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
                f"（delta={delta}, {credit_desc}），今日奖励可能已领取或被风控拦截"
            ),
        }

    # ---------------- 5. 免费优惠券一键拉取 ----------------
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

    def run_pull_free_coupons(self, dry_run: bool = False) -> dict[str, Any]:
        items = self.fetch_all_center_coupons()
        paid_count = 0
        eligible_names: list[str] = []
        claimed: list[str] = []
        ineligible_count = 0
        failed: list[str] = []
        before_coupons = None if dry_run else self._coupon_count()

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
            if dry_run:
                continue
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

        if dry_run:
            return {
                "status": "skipped",
                "message": f"[dry-run] 扫描 {len(items)} 张，发现 {len(eligible_names)} 张免费可领券、跳过积分券 {paid_count} 张",
            }
        after_coupons = None if dry_run else self._coupon_count()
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

    # ---------------- 6. 资产与可选 GRIC 车况 ----------------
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
        """权益查询（对齐 lynkauto-1.0.6 queries.get_user_counts + get_my_energy）。

        返回 Co 积分 / 能量体(growth) / 券数量 / 我的能量明细（my_energy 原样）。
        """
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
        """状态查询聚合（对齐 lynkauto-1.0.6 queries.py + dashboard.get_overview）。

        返回今日签到状态、连签/补签卡、能量任务状态、用户信息。
        """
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

    def _gric_request(
        self,
        method: str,
        url: str,
        body: dict[str, Any] | None = None,
        vin: str | None = None,
        series_code: str | None = None,
        tsp_platform: str | int | None = None,
        include_auth: bool = True,
    ) -> dict[str, Any]:
        self.session.ensure_device_ids()
        headers: dict[str, str] = {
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
            headers["AUTHORIZATION"] = self.session.gric_access_token
        if vin:
            headers["X-VEHICLE-IDENTIFIER"] = aes_encrypt_vin(vin)
            headers["X-VEHICLE-BRAND"] = "LYNKCO"
            if series_code:
                headers["X-VEHICLE-SERIES"] = base64.b64encode(series_code.encode("utf-8")).decode("ascii")
            if tsp_platform is not None:
                headers["X-TSP-PLATFORM"] = str(tsp_platform)
        body_json = json.dumps(body, separators=(",", ":"), ensure_ascii=False) if body is not None else None
        sig, _ = build_gric_signature(method, url, headers, body_json=body_json)
        headers["X-SIGNATURE"] = sig
        raw_body = body_json.encode("utf-8") if body_json is not None else None
        status, data = _http_json(method, url, headers, raw_body)
        if self.debug:
            print(f"[GRIC] {method} {url} -> HTTP {status} | code={data.get('code')}")
        return data

    def _apply_gric_token(self, data: dict[str, Any]) -> None:
        self.session.gric_access_token = str(data["accessToken"])
        self.session.gric_refresh_token = str(data.get("refreshToken") or self.session.gric_refresh_token)
        self.session.gric_expire_at = int(data.get("accessExpiresTimestamp") or 0)
        claims = _decode_jwt_payload(self.session.gric_access_token)
        if claims.get("userId"):
            self.session.gric_user_id = str(claims["userId"])
        if claims.get("deviceId"):
            self.session.gric_device_id = str(claims["deviceId"])
        self.session_mutated = True

    def ensure_gric_token(self) -> bool:
        if self.session.gric_access_token:
            claims = _decode_jwt_payload(self.session.gric_access_token)
            exp_ms = int(claims.get("exp", 0)) * 1000 or self.session.gric_expire_at
            if claims.get("deviceId"):
                self.session.gric_device_id = str(claims["deviceId"])
            if not exp_ms or _now_ms() < (exp_ms - 300_000):
                return True
            if self.session.gric_refresh_token:
                res = self._gric_request(
                    "POST",
                    f"{GRIC_HOST_AUTH}/ms-midground-user/api/v1.0/user/auth/refresh/token",
                    body={"refreshToken": self.session.gric_refresh_token},
                    include_auth=True,
                )
                d = res.get("data") if isinstance(res.get("data"), dict) else {}
                if str(res.get("code")) == "0" and d.get("accessToken"):
                    self._apply_gric_token(d)
                    return True
        ac_res = self.request(
            HOST_APP_SERVICES, "GET", "/auth/oauth2/access-code?scope=openid&state=vehiclenet", token_style="raw"
        )
        access_code = ((ac_res.get("data") or {}).get("accessCode")) if isinstance(ac_res.get("data"), dict) else ""
        if not access_code:
            return False
        res = self._gric_request(
            "POST",
            f"{GRIC_HOST_AUTH}/ms-midground-user/api/v1.0/user/auth/get/token",
            body={"authCode": str(access_code), "identityType": "1"},
            include_auth=False,
        )
        d = res.get("data") if isinstance(res.get("data"), dict) else {}
        if str(res.get("code")) == "0" and d.get("accessToken"):
            self._apply_gric_token(d)
            return True
        return False

    def get_vehicle_summaries(self, low_fuel_pct: float = 15.0, low_batt_v: float = 11.8) -> tuple[list[str], list[str]]:
        """Returns (summary_lines, alert_lines)."""
        if not self.ensure_gric_token():
            return [], ["GRIC 车联网授权换票失败"]
        fav = self._gric_request("GET", f"{GRIC_HOST_AUTH}/ms-vehicle-core/api/v1.0/vehicle/favorite-vehicles")
        vehicles = fav.get("data") if isinstance(fav.get("data"), list) else []
        lines: list[str] = []
        alerts: list[str] = []
        for v in vehicles:
            vin = str(v.get("vin") or "")
            if not vin:
                continue
            series_code = str(v.get("seriesCode") or "BX11-B1")
            tsp_platform = v.get("tspPlatform") if v.get("tspPlatform") is not None else 2
            tsp_host = str(v.get("tspHost") or GRIC_HOST_DEFAULT_TSP).rstrip("/")

            st = (
                self._gric_request(
                    "GET",
                    f"{tsp_host}/ms-vehicle-status/api/v2.0/vehicle/status/latest?latest=&target=new",
                    vin=vin,
                    series_code=series_code,
                    tsp_platform=tsp_platform,
                ).get("data")
                or {}
            )
            mc = (
                self._gric_request(
                    "GET",
                    f"{tsp_host}/ms-app-message-center/api/v2.0/car/message/messageCount",
                    vin=vin,
                    series_code=series_code,
                    tsp_platform=tsp_platform,
                ).get("data")
                or {}
            )
            running = st.get("runningStatus") or {}
            basic = st.get("basic") or {}
            maint = st.get("additionalMaintenanceStatus") or {}
            label = v.get("nickName") or v.get("modelName") or _mask_vin(vin)
            plate = _mask_text(str(v.get("plateNo") or ""))
            fuel = running.get("fuelLevel")
            dte = basic.get("distanceToEmpty")
            odo = maint.get("odometer")
            volt = maint.get("voltage")
            unread_alarm = mc.get("alarmsUnreadTotal")
            lines.append(
                f"{label}({plate}): 油量 {fuel}% | 续航 {dte}km | 里程 {odo}km | 电瓶 {volt}V | 未读告警 {unread_alarm}"
            )
            try:
                if fuel is not None and float(fuel) > 0 and float(fuel) <= low_fuel_pct:
                    alerts.append(f"{label} 油量偏低 ({fuel}% <= {low_fuel_pct}%)")
            except (TypeError, ValueError):
                pass
            try:
                if volt is not None and float(volt) > 0 and float(volt) <= low_batt_v:
                    alerts.append(f"{label} 12V 电瓶电压偏低 ({volt}V <= {low_batt_v}V)")
            except (TypeError, ValueError):
                pass
        return lines, alerts


# ======================== QingLong notify.py + 8-Channel Notifications ========================
def _load_ql_notify_module():
    custom = _env_str("QL_NOTIFY_PATH")
    candidates: list[Path] = []
    if custom:
        p = Path(custom)
        candidates.append(p if p.is_file() else p / "notify.py")
    here = Path(__file__).resolve().parent
    candidates.extend([
        here / "notify.py",
        here.parent / "notify.py",
        Path("/ql/data/scripts/notify.py"),
        Path("/ql/scripts/notify.py"),
        Path("/ql/data/deps/notify.py"),
    ])
    for path in candidates:
        if path.is_file():
            try:
                spec = importlib.util.spec_from_file_location("ql_notify", str(path))
                if spec and spec.loader:
                    mod = importlib.util.module_from_spec(spec)
                    spec.loader.exec_module(mod)
                    if hasattr(mod, "send") and callable(mod.send):
                        return mod
            except Exception:
                continue
    try:
        import notify as mod  # type: ignore

        if hasattr(mod, "send") and callable(mod.send):
            return mod
    except Exception:
        pass
    return None


def send_notifications(title: str, content_plain: str, content_md: str) -> list[str]:
    sent: list[str] = []

    # 1. QingLong native notify.py
    if _env_bool("LYNKCO_QL_NOTIFY", True):
        ql_notify = _load_ql_notify_module()
        if ql_notify is not None:
            try:
                ql_notify.send(title, content_plain)
                sent.append("QL-notify.py(OK)")
            except Exception as exc:
                sent.append(f"QL-notify.py(ERR:{exc})")

    # 2. Built-in 8 standalone push channels
    bark_url = _env_str("BARK_URL")
    if bark_url:
        try:
            body = json.dumps({"title": title, "body": content_plain, "group": "LynkCo"}, ensure_ascii=False).encode("utf-8")
            st, _ = _http_json("POST", bark_url.rstrip("/"), {"Content-Type": "application/json; charset=utf-8"}, body, retries=1)
            sent.append(f"Bark(HTTP {st})")
        except Exception as exc:
            sent.append(f"Bark(ERR:{exc})")

    sc_key = _env_str("SERVERCHAN_SENDKEY")
    if sc_key:
        try:
            form = urllib.parse.urlencode({"title": title, "desp": content_md}).encode("utf-8")
            st, _ = _http_json("POST", f"https://sctapi.ftqq.com/{sc_key}.send", {"Content-Type": "application/x-www-form-urlencoded"}, form, retries=1)
            sent.append(f"ServerChan(HTTP {st})")
        except Exception as exc:
            sent.append(f"ServerChan(ERR:{exc})")

    pp_token = _env_str("PUSHPLUS_TOKEN")
    if pp_token:
        try:
            body = json.dumps({"token": pp_token, "title": title, "content": content_md, "template": "markdown"}, ensure_ascii=False).encode("utf-8")
            st, _ = _http_json("POST", "https://www.pushplus.plus/send", {"Content-Type": "application/json"}, body, retries=1)
            sent.append(f"PushPlus(HTTP {st})")
        except Exception as exc:
            sent.append(f"PushPlus(ERR:{exc})")

    wecom = _env_str("WECOM_WEBHOOK")
    if wecom:
        try:
            body = json.dumps({"msgtype": "markdown", "markdown": {"content": f"### {title}\n{content_md}"}}, ensure_ascii=False).encode("utf-8")
            st, _ = _http_json("POST", wecom, {"Content-Type": "application/json"}, body, retries=1)
            sent.append(f"WeCom(HTTP {st})")
        except Exception as exc:
            sent.append(f"WeCom(ERR:{exc})")

    feishu = _env_str("FEISHU_WEBHOOK")
    if feishu:
        try:
            body = json.dumps({"msg_type": "text", "content": {"text": f"{title}\n\n{content_plain}"}}, ensure_ascii=False).encode("utf-8")
            st, _ = _http_json("POST", feishu, {"Content-Type": "application/json"}, body, retries=1)
            sent.append(f"Feishu(HTTP {st})")
        except Exception as exc:
            sent.append(f"Feishu(ERR:{exc})")

    dingtalk = _env_str("DINGTALK_WEBHOOK")
    if dingtalk:
        try:
            body = json.dumps({"msgtype": "markdown", "markdown": {"title": title, "text": f"### {title}\n{content_md}"}}, ensure_ascii=False).encode("utf-8")
            st, _ = _http_json("POST", dingtalk, {"Content-Type": "application/json"}, body, retries=1)
            sent.append(f"DingTalk(HTTP {st})")
        except Exception as exc:
            sent.append(f"DingTalk(ERR:{exc})")

    tg_token = _env_str("TG_BOT_TOKEN")
    tg_chat = _env_str("TG_CHAT_ID")
    if tg_token and tg_chat:
        try:
            body = json.dumps({"chat_id": tg_chat, "text": f"{title}\n\n{content_plain}"}, ensure_ascii=False).encode("utf-8")
            st, _ = _http_json("POST", f"https://api.telegram.org/bot{tg_token}/sendMessage", {"Content-Type": "application/json"}, body, retries=1)
            sent.append(f"Telegram(HTTP {st})")
        except Exception as exc:
            sent.append(f"Telegram(ERR:{exc})")

    ntfy_url = _env_str("NTFY_URL")
    if ntfy_url:
        try:
            ntfy_headers = {
                "Content-Type": "text/plain; charset=utf-8",
                "Title": "LynkCo QL Auto Task",
                "Tags": "car,white_check_mark",
                "Markdown": "yes",
            }
            ntfy_token = _env_str("NTFY_TOKEN")
            if ntfy_token:
                ntfy_headers["Authorization"] = f"Bearer {ntfy_token}"
            st, _ = _http_json("POST", ntfy_url, ntfy_headers, f"{title}\n\n{content_md}".encode("utf-8"), retries=1)
            sent.append(f"ntfy(HTTP {st})")
        except Exception as exc:
            sent.append(f"ntfy(ERR:{exc})")

    return sent


# ======================== Offline Self-Test ========================
def run_selftest() -> int:
    import tempfile

    # 1. Pure-Python AES-128-CBC & primary AES VIN vector
    pure_vin = base64.b64encode(_pure_aes128_cbc_encrypt(b"L6T00000000000001", GRIC_AES_KEY, GRIC_AES_IV)).decode("ascii")
    exp_vin = "1pcfFzcUzGo/mjRlOuwYNhiWV+rO5JqoRqmf1o+YNYc="
    assert pure_vin == exp_vin, f"Pure AES VIN mismatch: {pure_vin} != {exp_vin}"
    assert aes_encrypt_vin("L6T00000000000001") == exp_vin
    for sz in (0, 1, 15, 16, 17, 31, 32, 48):
        sample = bytes((i * 13 + 7) % 256 for i in range(sz))
        assert _pure_aes128_cbc_encrypt(sample, GRIC_AES_KEY, GRIC_AES_IV) == aes128_cbc_encrypt(sample, GRIC_AES_KEY, GRIC_AES_IV)

    # 2. GRIC v2.1 POST signature vector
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
    assert got_post == "HKJlxiGEolWkIq4qrgjS+wKC+NLIUQcxJjnQUejDMe8="

    # 3. UAA H5 / Native (203760416) / KeyVault SIGN_IN vectors
    uaa_hdr, uaa_sts = build_uaa_signature("GET", "/up/api/v1/user/sign/day/info?b=2&a=1", "1700000000000", "nonce-1")
    assert "X-Ca-Signature" in uaa_hdr and "?a=1&b=2" in uaa_sts

    nat_get, _ = build_native_uaa_signature(
        method="GET",
        url_path="/up/api/v1/user/sign/day/info",
        token="bearer00000000-0000-4000-8000-000000000001",
        body_bytes=None,
        ts_ms="1797222291841",
        nonce="9d9cbc2c-c045-49a2-a4b1-2defd3c2aba5",
        date_header="Mon, 14 Dec 2026 04:24:51 GMT",
    )
    assert nat_get["X-Ca-Signature"] == "i2fa8HI5f5Do8OLKwO1DL+2dIUvFSkYId/6mg5EZFE8="

    nat_post, _ = build_native_uaa_signature(
        method="POST",
        url_path="/app/api/userwhite/isHitQuery",
        token="",
        body_bytes=b'{"ruleCode":"APPXSMS"}',
        ts_ms="1797221326510",
        nonce="4573488a-78f2-4356-9ef3-522e4a29e10a",
        date_header="Mon, 14 Dec 2026 04:08:46 GMT",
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

    # 4. Multi-account parser (QingLong &-joined JSON, # format, KV format, bare token)
    ql_joined = (
        '{"uaa_token":"bearer-1","uaa_refresh_token":"ref-1","remark":"主号"}'
        "&bearer-2#ref-2#dev-2#副号"
        "\ntoken=bearer-3;refresh=ref-3;remark=备用"
        "@bearer-4"
    )
    segs = _split_account_entries(ql_joined)
    assert len(segs) == 4, f"Expected 4 entries, got {len(segs)}: {segs}"
    parsed_accs = [_parse_single_account(s, i + 1, "LYNKCO_ACCOUNTS") for i, s in enumerate(segs)]
    assert all(a is not None for a in parsed_accs)
    assert parsed_accs[0].session.uaa_token == "bearer-1" and parsed_accs[0].remark == "主号"
    assert parsed_accs[1].session.uaa_refresh_token == "ref-2" and parsed_accs[1].session.uaa_device_id == "dev-2"
    assert parsed_accs[2].session.uaa_token == "bearer-3" and parsed_accs[2].remark == "备用"
    assert parsed_accs[3].session.uaa_token == "bearer-4"

    # 5. State store rotation hydration & env hot-override + daily comment deduplication
    with tempfile.TemporaryDirectory() as td:
        st_path = Path(td) / ".state.json"
        store = QLStateStore(st_path)
        acc = _parse_single_account("bearer-init#ref-init#dev-1#主号", 1, "LYNKCO_ACCOUNTS")
        assert acc is not None
        acc.session.uaa_token = "bearer-rotated"
        acc.session.account_id = "10001"
        store.update_account(acc, "ok")
        store.mark_commented_today("10001", "acc:10001", "2026-12-15")
        store.save()

        # Reload with unchanged env -> should restore rotated token
        store2 = QLStateStore(st_path)
        acc_same = _parse_single_account("bearer-init#ref-init#dev-1#主号", 1, "LYNKCO_ACCOUNTS")
        assert acc_same is not None
        assert store2.hydrate(acc_same) is True
        assert acc_same.session.uaa_token == "bearer-rotated"
        assert store2.has_commented_today("10001", "acc:10001", "2026-12-15") is True

        # Reload with user-updated env -> must NOT overwrite new token with old cache
        acc_new = _parse_single_account("bearer-brandnew#ref-brandnew#dev-1#主号", 1, "LYNKCO_ACCOUNTS")
        assert acc_new is not None
        assert store2.hydrate(acc_new) is False
        assert acc_new.session.uaa_token == "bearer-brandnew"

    # 6. Free coupon guard & comment pool & explore article filter
    free_item = {
        "couponGetType": 1,
        "integralNumber": 0,
        "couponStatusModel": {"flagOfAlreadyGet": False, "flagOfGet": True, "countOfGet": 5},
        "couponDisplayModel": {"buttonType": 1, "buttonEnabled": True},
        "realReceFlag": True,
    }
    paid_item = dict(free_item, couponGetType=2, integralNumber=200)
    assert LynkCoQLClient.is_free_claimable_coupon(free_item) is True
    assert LynkCoQLClient.is_free_claimable_coupon(paid_item) is False

    b64_pool = base64.b64encode("第一句\n第二句".encode("utf-8")).decode("ascii")
    assert LynkCoQLClient.resolve_comment_pool("第三句||第四句", b64_pool) == ["第一句", "第二句", "第三句", "第四句"]

    valid_arts = LynkCoQLClient.filter_valid_explore_articles([
        {"id": "111", "title": "A"},
        {"id": None, "ugcId": "999"},
        {"id": "null", "title": "B"},
        {"id": "222", "title": "C"},
    ])
    assert [a["id"] for a in valid_arts] == ["111", "222"]

    # 7. lynkauto-1.0.6 对齐新增纯函数（token 形态 / 分享码 / 奖励解析 / 评分维度 / 文章元数据 / 门店）
    assert normalize_token("bearer8ccd-1234") == "8ccd-1234"
    assert normalize_token("bearer-1") == "bearer-1"
    assert normalize_token("55caa637-uuid") == "55caa637-uuid"
    assert bearer_token("bearer8ccd-1234") == "bearer8ccd-1234"
    assert bearer_token("55caa637-uuid") == "bearer55caa637-uuid"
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

    print(
        "SELFTEST PASS: Pure-Python AES-128-CBC + GRIC v2.1 + UAA H5/Native(203760416) + KeyVault SIGN_IN "
        "+ 多账号解析 + 本地状态保活热更新 + 免费券护栏 + 评论去重 "
        "+ lynkauto 对齐（token形态/分享码/签到奖励/评分维度/文章元数据）全部通过。"
    )
    return 0


# ======================== Main Execution Pipeline ========================
def run_account(
    acc: AccountConfig,
    state_store: QLStateStore,
    enable_sign: bool,
    enable_share: bool,
    enable_comment: bool,
    enable_partner: bool,
    enable_coupons: bool,
    enable_vehicle: bool,
    comment_pool: list[str],
    comment_once_daily: bool,
    comment_target_id: str,
    partner_content: str,
    partner_id: str,
    low_fuel_pct: float,
    low_batt_v: float,
    dry_run: bool,
    debug: bool,
    share_content_id: str = "",
    partner_star: int = 5,
) -> dict[str, Any]:
    hydrated = state_store.hydrate(acc)
    client = LynkCoQLClient(acc.session, debug=debug)
    today_str = _today_bj_str()
    label = acc.remark or f"账号#{acc.index}"

    try:
        user_probe = client.ensure_uaa_token()
    except SessionExpiredError as exc:
        state_store.update_account(acc, "expired")
        return {
            "index": acc.index,
            "label": label,
            "display_name": label,
            "expired": True,
            "hard_fail": True,
            "changed": True,
            "mutated": False,
            "hydrated": hydrated,
            "error": str(exc),
            "tasks": [],
            "assets": {},
            "status": {},
            "benefit": {},
            "vehicles": [],
            "alerts": [f"登录态已失效: {exc}"],
        }

    udata = user_probe.get("data") if isinstance(user_probe.get("data"), dict) else {}
    masked_name = _mask_text(str(udata.get("displayName") or udata.get("id") or label))
    display_label = f"{label} ({masked_name})" if acc.remark else masked_name
    slot_key = f"acc:{acc.session.account_id}" if acc.session.account_id else f"slot:{acc.index}"

    tasks: list[tuple[str, dict[str, Any]]] = []
    if enable_sign:
        tasks.append(("每日安全签到", client.run_daily_sign(dry_run=dry_run)))

    task_map = client.get_task_status_map() if (enable_share or enable_comment or enable_partner) else {}

    if enable_share:
        tasks.append(
            ("分享热爱任务", client.run_auto_share(task_map, dry_run=dry_run, fallback_content_id=share_content_id))
        )

    if enable_comment:
        already_cmt = comment_once_daily and state_store.has_commented_today(acc.session.account_id, slot_key, today_str)
        cmt_res = client.run_auto_comment(
            task_map=task_map,
            comment_pool=comment_pool,
            target_article_id=comment_target_id,
            already_commented_today=already_cmt,
            dry_run=dry_run,
        )
        if cmt_res.get("status") == "ok":
            state_store.mark_commented_today(acc.session.account_id, slot_key, today_str)
        tasks.append(("随机文章评论", cmt_res))

    if enable_partner:
        tasks.append(
            (
                "领地伙伴打卡",
                client.run_partner_clockin(task_map, partner_content, partner_id, dry_run=dry_run, star=partner_star),
            )
        )

    if enable_coupons:
        tasks.append(("免费优惠券", client.run_pull_free_coupons(dry_run=dry_run)))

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
    vehicles: list[str] = []
    alerts: list[str] = []
    if enable_vehicle:
        try:
            vehicles, alerts = client.get_vehicle_summaries(low_fuel_pct=low_fuel_pct, low_batt_v=low_batt_v)
        except Exception as exc:
            alerts.append(f"车况查询异常: {exc}")

    hard_fail = any(r.get("status") == "failed" for _, r in tasks)
    changed = any(r.get("status") in ("ok", "failed") for _, r in tasks) or bool(alerts)
    state_store.update_account(acc, "failed" if hard_fail else "ok")

    return {
        "index": acc.index,
        "label": label,
        "display_name": display_label,
        "expired": False,
        "hard_fail": hard_fail,
        "changed": changed,
        "mutated": client.session_mutated,
        "hydrated": hydrated,
        "error": "",
        "tasks": tasks,
        "assets": assets,
        "status": status_snap,
        "benefit": benefit,
        "vehicles": vehicles,
        "alerts": alerts,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="领克 APP 青龙面板多账号每日自动化脚本")
    parser.add_argument("--accounts-file", type=Path, default=None, help="本地测试用账号/会话文件路径")
    parser.add_argument("--state-file", type=Path, default=None, help="本地会话状态持久化文件路径")
    parser.add_argument("--no-jitter", action="store_true", help="跳过启动随机等待延迟")
    parser.add_argument("--dry-run", action="store_true", help="只检查登录态和待执行项，不执行写操作")
    parser.add_argument("--debug", action="store_true", help="打印详细网关请求日志")
    parser.add_argument("--selftest", action="store_true", help="离线自检全部签名、加密与青龙解析逻辑")
    parser.add_argument("--query", action="store_true", help="只读查询：状态/任务/权益（不执行任何写操作）")
    parser.add_argument("--version", action="store_true", help="显示脚本版本")
    args = parser.parse_args()

    if args.version:
        print(f"lynkco_ql.py v{SCRIPT_VERSION}")
        return 0
    if args.selftest:
        return run_selftest()

    debug = args.debug or _env_bool("LYNKCO_DEBUG", False) or _env_bool("DEBUG", False)
    dry_run = args.dry_run or _env_bool("LYNKCO_DRY_RUN", False)

    max_jitter = _env_int("LYNKCO_MAX_JITTER", _env_int("MAX_JITTER_SECONDS", 60))
    if not args.no_jitter and not _env_bool("LYNKCO_SKIP_JITTER", False) and not _env_bool("SKIP_JITTER", False) and max_jitter > 0:
        delay = random.randint(0, max_jitter)
        print(f"[JITTER] 随机等待 {delay} 秒防整点风控...")
        time.sleep(delay)

    accounts, source_env = load_accounts(args.accounts_file)
    if not accounts:
        msg = (
            "未检测到领克账号配置。请在青龙面板「环境变量」中添加 LYNKCO_ACCOUNTS"
            "（支持粘贴 App 导出的 Session JSON 或 token#refresh_token#device_id#备注）。"
        )
        print(f"[ERROR] {msg}")
        if _env_str("LYNKCO_NOTIFY_MODE", "always").lower() != "never":
            send_notifications("领克青龙任务失败（未配置账号）", msg, msg)
        return 1

    if args.query:
        print(f"========== 状态/权益只读查询 {_now_bj_str()} ==========")
        for acc in accounts:
            client = LynkCoQLClient(acc.session, debug=debug)
            print(f"\n--- 账号#{acc.index} {acc.remark or ''} ---")
            try:
                client.ensure_uaa_token()
                snap = client.get_status_snapshot()
                benefit = client.get_benefit_summary()
                print(json.dumps({"status": snap, "benefit": benefit}, ensure_ascii=False, indent=2))
            except Exception as exc:
                print(f"查询失败: {exc}")
        return 0

    default_state = Path(_env_str("LYNKCO_STATE_FILE", str(Path(__file__).resolve().parent / ".lynkco_ql_state.json")))
    state_path = args.state_file or default_state
    state_store = QLStateStore(state_path)

    enable_sign = _env_bool("LYNKCO_ENABLE_SIGN", _env_bool("ENABLE_SIGN", True))
    enable_share = _env_bool("LYNKCO_ENABLE_SHARE", _env_bool("ENABLE_SHARE", True))
    enable_comment = _env_bool("LYNKCO_ENABLE_COMMENT", _env_bool("ENABLE_COMMENT", False))
    enable_partner = _env_bool("LYNKCO_ENABLE_PARTNER_CLOCKIN", _env_bool("ENABLE_PARTNER_CLOCKIN", True))
    enable_coupons = _env_bool("LYNKCO_ENABLE_COUPONS", _env_bool("ENABLE_COUPONS", True))
    enable_vehicle = _env_bool("LYNKCO_ENABLE_VEHICLE", False)
    comment_once_daily = _env_bool("LYNKCO_COMMENT_ONCE_DAILY", True)
    comment_pool = LynkCoQLClient.resolve_comment_pool(
        _env_str("LYNKCO_COMMENT_CONTENT", _env_str("COMMENT_CONTENT")),
        _env_str("LYNKCO_COMMENT_CONTENT_B64", _env_str("COMMENT_CONTENT_B64")),
    )
    comment_target_id = _env_str("LYNKCO_COMMENT_TARGET_ID")
    partner_content = _env_str("LYNKCO_PARTNER_CONTENT", _env_str("PARTNER_CLOCKIN_CONTENT", "环境不错，领克车主到店打卡体验很好！"))
    partner_id = _env_str("LYNKCO_PARTNER_ID")
    partner_star = max(1, min(5, _env_int("LYNKCO_PARTNER_STAR", 5)))
    share_content_id = _env_str("LYNKCO_SHARE_CONTENT_ID")
    account_delay = max(0, _env_int("LYNKCO_ACCOUNT_DELAY", 5))
    low_fuel_pct = _env_float("LYNKCO_LOW_FUEL_ALERT", 15.0)
    low_batt_v = _env_float("LYNKCO_LOW_BATTERY_ALERT", 11.8)

    print(f"========== 领克 APP 青龙自动化 v{SCRIPT_VERSION} ==========")
    print(f"执行时间: {_now_bj_str()} | 来源: {source_env} | 账号数: {len(accounts)} | 模式: {'DRY-RUN' if dry_run else '正常执行'}")

    reports: list[dict[str, Any]] = []
    mutated_indices: set[int] = set()
    for i, acc in enumerate(accounts):
        if i > 0 and account_delay > 0:
            gap = random.uniform(account_delay, account_delay * 1.8)
            print(f"[WAIT] 多账号间隔 {gap:.1f}s ...")
            time.sleep(gap)
        print(f"\n--- 开始处理 [{acc.index}/{len(accounts)}] {acc.remark or f'账号#{acc.index}'} ---")
        try:
            rep = run_account(
                acc=acc,
                state_store=state_store,
                enable_sign=enable_sign,
                enable_share=enable_share,
                enable_comment=enable_comment,
                enable_partner=enable_partner,
                enable_coupons=enable_coupons,
                enable_vehicle=enable_vehicle,
                comment_pool=comment_pool,
                comment_once_daily=comment_once_daily,
                comment_target_id=comment_target_id,
                partner_content=partner_content,
                partner_id=partner_id,
                low_fuel_pct=low_fuel_pct,
                low_batt_v=low_batt_v,
                dry_run=dry_run,
                debug=debug,
                share_content_id=share_content_id,
                partner_star=partner_star,
            )
        except Exception as exc:
            rep = {
                "index": acc.index,
                "label": acc.remark or f"账号#{acc.index}",
                "display_name": acc.remark or f"账号#{acc.index}",
                "expired": False,
                "hard_fail": True,
                "changed": True,
                "mutated": False,
                "hydrated": False,
                "error": f"运行异常: {exc}",
                "tasks": [],
                "assets": {},
                "status": {},
                "benefit": {},
                "vehicles": [],
                "alerts": [f"运行异常: {exc}"],
            }
        if rep["mutated"]:
            mutated_indices.add(acc.index)
        reports.append(rep)

    # Persist local state file
    state_note = f"状态文件已更新: {state_path.name}"
    try:
        state_store.save()
    except Exception as exc:
        state_note = f"状态文件保存失败: {exc}"

    ql_wb_note = writeback_qinglong_envs(accounts, source_env, mutated_indices)

    # Render summary (plain text for QL notify.py + Markdown for rich channels)
    icon_map = {"ok": "✅", "skipped": "⏭️", "warn": "⚠️", "failed": "❌"}
    plain_lines: list[str] = [f"执行时间: {_now_bj_str()}"]
    md_lines: list[str] = [f"### 领克每日自动任务报告", f"- **执行时间**：{_now_bj_str()}"]

    any_expired = any(r["expired"] for r in reports)
    any_hard_fail = any(r["hard_fail"] for r in reports)
    any_changed = any(r["changed"] for r in reports)

    for r in reports:
        plain_lines.append(f"\n【{r['display_name']}】")
        md_lines.append(f"\n#### {r['display_name']}")
        if r["expired"]:
            plain_lines.append(f"  ❌ 登录态失效: {r['error']}")
            plain_lines.append("  → 请重新登录并在青龙面板更新 LYNKCO_ACCOUNTS")
            md_lines.append(f"- ❌ **登录态失效**：`{r['error']}`（请在青龙面板更新环境变量）")
            continue
        if r["error"]:
            plain_lines.append(f"  ❌ {r['error']}")
            md_lines.append(f"- ❌ `{r['error']}`")
            continue
        assets = r["assets"]
        asset_line = (
            f"Co积分 {assets.get('co_points')} | 能量体/成长值 {assets.get('growth')} | "
            f"券 {assets.get('coupon_count')} | "
            f"连签 {assets.get('continue_days')}天(补签卡 {assets.get('sign_cards')})"
        )
        plain_lines.append(f"  资产: {asset_line}")
        md_lines.append(f"- **资产**：{asset_line}")
        status_snap = r.get("status") or {}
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
            status_line = " | ".join(status_parts)
            plain_lines.append(f"  状态: {status_line}")
            md_lines.append(f"- **状态**：{status_line}")
        for tname, tres in r["tasks"]:
            st = str(tres.get("status") or "unknown")
            icon = icon_map.get(st, "•")
            plain_lines.append(f"  {icon} {tname}: {tres.get('message', '')}")
            md_lines.append(f"- {icon} **{tname}**：{tres.get('message', '')}")
            if tres.get("link"):
                plain_lines.append(f"  🔗 分享链接: {tres.get('link')}")
                md_lines.append(f"- 🔗 **分享链接**：{tres.get('link')}")
        for vline in r["vehicles"]:
            plain_lines.append(f"  🚗 {vline}")
            md_lines.append(f"- 🚗 {vline}")
        for alert in r["alerts"]:
            plain_lines.append(f"  🚨 提醒: {alert}")
            md_lines.append(f"- 🚨 **提醒**：{alert}")
        if r["mutated"]:
            plain_lines.append("  🔄 本次已自动续期 Token 并持久化保活")
            md_lines.append("- 🔄 本次已自动续期 Token 并持久化保活")

    plain_lines.append(f"\n保活: {state_note}" + (f" | {ql_wb_note}" if ql_wb_note else ""))
    md_lines.append(f"\n> {state_note}" + (f" | {ql_wb_note}" if ql_wb_note else ""))

    plain_report = "\n".join(plain_lines)
    md_report = "\n".join(md_lines)
    print("\n" + plain_report)

    if any_expired:
        notif_title = "领克任务告警：账号登录态已失效"
    elif any_hard_fail:
        notif_title = "领克每日任务部分失败"
    else:
        notif_title = f"领克每日任务完成（{len(accounts)}个账号）"

    notify_mode = _env_str("LYNKCO_NOTIFY_MODE", "always").lower()
    should_notify = (
        notify_mode == "always"
        or (notify_mode == "on_change" and (any_changed or any_expired or any_hard_fail))
        or (notify_mode == "on_error" and (any_expired or any_hard_fail))
    )
    if should_notify:
        sent = send_notifications(notif_title, plain_report, md_report)
        if sent:
            print(f"\n[NOTIFY] {', '.join(sent)}")
    else:
        print(f"\n[NOTIFY] 按策略 LYNKCO_NOTIFY_MODE={notify_mode} 本次静默跳过推送。")

    if any_expired:
        return 2
    return 1 if any_hard_fail else 0


if __name__ == "__main__":
    sys.exit(main())
