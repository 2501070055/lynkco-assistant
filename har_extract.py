#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
从 mitmproxy / Charles / Fiddler 导出的 HAR 中提取领克完整会话凭据
（同时识别 UAA 社区/签到会话与 GRIC 车联网 JWT，自动忽略 Aliyun SLS 日志 token）。

提取目标：
  1. UAA 网关（app-services.lynkco.com.cn / app-api-gw-toc.lynkco.com / h5-api.lynkco.com）：
     - 请求头 `token`（形如 bearer<uuid>）
     - 登录/刷新响应体 `data.centerTokenDto`（token / refreshToken / expireAt / refreshExpireAt）与 `centerUserInfoDto.id`
     - Query 参数中的 `refreshToken` / `deviceId`
  2. GRIC 车联网网关（gric-api.geely.com / gric-hf-api.geely.com）：
     - 请求头 `authorization` 或响应体中的三段式 RS256 JWT（Access Bearer / Refresh）
     - 请求头 `x-device-id` 及 JWT 载荷中的 `userId` / `deviceId` / `exp`

常用用法：
    python har_extract.py capture.har                       # 预览提取结果与域名分布
    python har_extract.py capture.har --save-session        # 直接生成标准 .lynkco_session.json
    python har_extract.py capture.har --export-ql           # 输出可直接粘贴到青龙面板 LYNKCO_ACCOUNTS 的 JSON
    python har_extract.py capture.har --export-ql --ql-format hash --remark 主号
    python har_extract.py --selftest                        # 离线自检提取逻辑
"""

from __future__ import annotations

import argparse
import base64
import datetime as dt
import json
import os
import re
import sys
import urllib.parse
import uuid
from pathlib import Path
from typing import Any

BASE_DIR = Path(__file__).resolve().parent
TOKEN_FILE = str(BASE_DIR / ".lynkco_token")
SESSION_FILE = BASE_DIR / ".lynkco_session.json"

UAA_HOSTS = (
    "app-services.lynkco.com.cn",
    "app-api-gw-toc.lynkco.com",
    "h5-api.lynkco.com",
)
GRIC_HOST_MARKERS = ("gric-api.geely.com", "gric-hf-api.geely.com", "gric")
BEARER_RE = re.compile(r"^bearer[0-9a-fA-F-]{16,}$")


def decode_jwt(tok: str) -> dict[str, Any]:
    def _seg(s: str) -> Any:
        s += "=" * (-len(s) % 4)
        return json.loads(base64.urlsafe_b64decode(s))

    parts = tok.split(".")
    out: dict[str, Any] = {}
    if len(parts) >= 2:
        try:
            out["header"] = _seg(parts[0])
            out["payload"] = _seg(parts[1])
        except Exception as exc:
            out["error"] = str(exc)
    return out


def _try_parse_json(text: str) -> Any:
    if not text or not text.strip():
        return None
    try:
        return json.loads(text)
    except Exception:
        return None


def extract_from_dict(d: dict[str, Any]) -> dict[str, Any]:
    entries = d.get("log", {}).get("entries", [])

    uaa_token = ""
    uaa_refresh_token = ""
    uaa_expire_at = 0
    uaa_refresh_expire_at = 0
    uaa_device_id = ""
    account_id = ""

    gric_access_token = ""
    gric_refresh_token = ""
    gric_expire_at = 0
    gric_device_id = ""
    gric_user_id = ""

    other_jwt = ""
    ctx: dict[str, str] = {}
    hosts: dict[str, int] = {}

    for e in entries:
        req = e.get("request") or {}
        resp = e.get("response") or {}
        url = str(req.get("url") or "")
        parsed = urllib.parse.urlsplit(url)
        host = parsed.netloc or "?"
        hosts[host] = hosts.get(host, 0) + 1
        is_uaa_host = any(h in host for h in UAA_HOSTS)
        is_gric_host = any(h in host for h in GRIC_HOST_MARKERS)

        # 1. Inspect Query parameters (e.g. /auth/login/refresh or /auth/login/mobileCodeLogin)
        if parsed.query and is_uaa_host:
            qs = urllib.parse.parse_qs(parsed.query)
            if qs.get("refreshToken") and qs["refreshToken"][0].strip():
                uaa_refresh_token = qs["refreshToken"][0].strip()
            if qs.get("deviceId") and qs["deviceId"][0].strip():
                uaa_device_id = qs["deviceId"][0].strip()

        # 2. Inspect Request Headers
        for h in req.get("headers") or []:
            n = str(h.get("name") or "").lower()
            v = str(h.get("value") or "").strip()
            if not v or v.startswith("LOG STS."):
                continue

            if n == "token" and (is_uaa_host or BEARER_RE.match(v)):
                uaa_token = v
            elif n == "authorization":
                if v.startswith("eyJ") and v.count(".") == 2:
                    pl = (decode_jwt(v).get("payload") or {})
                    typ = str(pl.get("typ") or "")
                    if is_gric_host or "gric" in str(pl.get("iss") or "") or pl.get("aud") == "auth_client_lynkco_phone":
                        if typ == "Refresh":
                            gric_refresh_token = v
                        else:
                            gric_access_token = v
                            if pl.get("exp"):
                                gric_expire_at = int(pl["exp"]) * 1000
                            if pl.get("deviceId"):
                                gric_device_id = str(pl["deviceId"])
                            if pl.get("userId"):
                                gric_user_id = str(pl["userId"])
                    else:
                        other_jwt = v
                elif BEARER_RE.match(v) and is_uaa_host:
                    uaa_token = v

            if n == "x-device-id" and is_gric_host and v:
                gric_device_id = v
            if n.startswith("x-") or n in ("authorization", "token"):
                ctx.setdefault(n, v)

        # 3. Inspect Response Body JSON (login / refresh / user info / gric auth)
        content = resp.get("content") or {}
        text = str(content.get("text") or "")
        if content.get("encoding") == "base64" and text:
            try:
                text = base64.b64decode(text).decode("utf-8", errors="replace")
            except Exception:
                text = ""
        body_obj = _try_parse_json(text)
        if not isinstance(body_obj, dict):
            continue
        data = body_obj.get("data")
        if not isinstance(data, dict):
            continue

        # UAA login/refresh response
        if is_uaa_host:
            dto = data.get("centerTokenDto")
            if isinstance(dto, dict):
                if dto.get("token"):
                    uaa_token = str(dto["token"]).strip()
                if dto.get("refreshToken"):
                    uaa_refresh_token = str(dto["refreshToken"]).strip()
                if dto.get("expireAt"):
                    uaa_expire_at = int(dto["expireAt"])
                if dto.get("refreshExpireAt"):
                    uaa_refresh_expire_at = int(dto["refreshExpireAt"])
            uinfo = data.get("centerUserInfoDto")
            if isinstance(uinfo, dict):
                if uinfo.get("id"):
                    account_id = str(uinfo["id"])
                if uinfo.get("deviceId"):
                    uaa_device_id = str(uinfo["deviceId"])
            # /auth/user/info response
            if "/auth/user/info" in parsed.path:
                if data.get("id"):
                    account_id = str(data["id"])
                if data.get("deviceId"):
                    uaa_device_id = str(data["deviceId"])

        # GRIC get/refresh token response
        if is_gric_host and data.get("accessToken") and str(data["accessToken"]).startswith("eyJ"):
            gric_access_token = str(data["accessToken"]).strip()
            if data.get("refreshToken"):
                gric_refresh_token = str(data["refreshToken"]).strip()
            if data.get("accessExpiresTimestamp"):
                gric_expire_at = int(data["accessExpiresTimestamp"])
            pl = decode_jwt(gric_access_token).get("payload") or {}
            if pl.get("deviceId"):
                gric_device_id = str(pl["deviceId"])
            if pl.get("userId"):
                gric_user_id = str(pl["userId"])

    session = {
        "uaa_token": uaa_token,
        "uaa_refresh_token": uaa_refresh_token,
        "uaa_expire_at": uaa_expire_at,
        "uaa_refresh_expire_at": uaa_refresh_expire_at,
        "uaa_device_id": uaa_device_id or uuid.uuid4().hex,
        "account_id": account_id,
        "gric_access_token": gric_access_token,
        "gric_refresh_token": gric_refresh_token,
        "gric_expire_at": gric_expire_at,
        "gric_device_id": gric_device_id or str(uuid.uuid4()),
        "gric_user_id": gric_user_id,
    }
    return {
        "session": session,
        "jwt": gric_access_token or other_jwt or None,
        "other_jwt": other_jwt,
        "ctx": ctx,
        "hosts": hosts,
        "entry_count": len(entries),
    }


def extract(har_path: str) -> dict[str, Any]:
    with open(har_path, encoding="utf-8", errors="replace") as f:
        d = json.load(f)
    return extract_from_dict(d)


def format_ql_export(session: dict[str, Any], fmt: str = "json", remark: str = "") -> str:
    if fmt == "hash":
        parts = [
            str(session.get("uaa_token") or ""),
            str(session.get("uaa_refresh_token") or ""),
            str(session.get("uaa_device_id") or ""),
        ]
        if remark:
            parts.append(remark)
        return "#".join(parts)
    out = dict(session)
    if remark:
        out["remark"] = remark
    return json.dumps(out, ensure_ascii=False, separators=(",", ":"))


def selftest() -> int:
    hdr_b64 = base64.urlsafe_b64encode(json.dumps({"alg": "RS256", "kid": "k1"}).encode()).decode().rstrip("=")
    pl_b64 = base64.urlsafe_b64encode(
        json.dumps({"iss": "gric-mid-inner.geely.com", "aud": "auth_client_lynkco_phone", "typ": "Bearer", "userId": "u9", "deviceId": "d9", "exp": 1900000000}).encode()
    ).decode().rstrip("=")
    fake_jwt = f"{hdr_b64}.{pl_b64}.sig"

    sample_har = {
        "log": {
            "entries": [
                {
                    "request": {
                        "url": "https://app-services.lynkco.com.cn/auth/login/refresh?refreshToken=bearer11111111-1111-4111-8111-111111111111&deviceId=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                        "headers": [{"name": "Authorization", "value": "LOG STS.ignored"}],
                    },
                    "response": {
                        "content": {
                            "text": json.dumps({
                                "code": "success",
                                "data": {
                                    "centerTokenDto": {
                                        "token": "bearer22222222-2222-4222-8222-222222222222",
                                        "refreshToken": "bearer33333333-3333-4333-8333-333333333333",
                                        "expireAt": 1800000000000,
                                    },
                                    "centerUserInfoDto": {"id": "777888"},
                                },
                            })
                        }
                    },
                },
                {
                    "request": {
                        "url": "https://gric-hf-api.geely.com/ms-vehicle-status/api/v2.0/vehicle/status/latest",
                        "headers": [
                            {"name": "AUTHORIZATION", "value": fake_jwt},
                            {"name": "X-DEVICE-ID", "value": "d9"},
                        ],
                    },
                    "response": {"content": {"text": "{}"}},
                },
            ]
        }
    }
    res = extract_from_dict(sample_har)
    s = res["session"]
    assert s["uaa_token"] == "bearer22222222-2222-4222-8222-222222222222"
    assert s["uaa_refresh_token"] == "bearer33333333-3333-4333-8333-333333333333"
    assert s["uaa_device_id"] == "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    assert s["account_id"] == "777888"
    assert s["gric_access_token"] == fake_jwt
    assert s["gric_user_id"] == "u9"
    assert format_ql_export(s, "hash", "测试").startswith("bearer22222222-2222-4222-8222-222222222222#bearer33333333")
    print("SELFTEST PASS: HAR UAA(token/refreshToken/deviceId/accountId) + GRIC JWT 提取与青龙导出全部通过。")
    return 0


def main() -> None:
    ap = argparse.ArgumentParser(description="从 HAR 抓包文件提取领克 UAA + GRIC 完整会话凭据")
    ap.add_argument("har", nargs="?", help="HAR 文件路径")
    ap.add_argument("--save", action="store_true", help="将提取的 UAA token 写入旧版 .lynkco_token")
    ap.add_argument("--save-session", nargs="?", const=str(SESSION_FILE), default="", help="写入标准 .lynkco_session.json（可选自定义路径）")
    ap.add_argument("--export-ql", action="store_true", help="输出可直接粘贴到青龙面板 LYNKCO_ACCOUNTS 的变量值")
    ap.add_argument("--ql-format", choices=("json", "hash"), default="json", help="青龙导出格式（默认 json）")
    ap.add_argument("--remark", default="", help="青龙导出账号备注名")
    ap.add_argument("--show", action="store_true", help="明文打印提取到的完整凭据")
    ap.add_argument("--selftest", action="store_true", help="离线自检 HAR 提取逻辑")
    args = ap.parse_args()

    if args.selftest:
        sys.exit(selftest())
    if not args.har:
        ap.print_help()
        sys.exit(2)

    r = extract(args.har)
    sess = r["session"]

    if args.export_ql:
        if not sess["uaa_token"] and not sess["uaa_refresh_token"]:
            print("HAR 中未提取到 UAA token（请确保抓包包含 app-services.lynkco.com.cn 或 app-api-gw-toc.lynkco.com 的已解密 HTTPS 流量）。", file=sys.stderr)
            sys.exit(1)
        print(format_ql_export(sess, fmt=args.ql_format, remark=args.remark))
        return

    print("=" * 56)
    print(f"HAR 条目数：{r['entry_count']}")
    print("=" * 56)

    print("\n域名分布（Top 15）：")
    for h, n in sorted(r["hosts"].items(), key=lambda x: -x[1])[:15]:
        print(f"  {n:4}  {h}")

    has_uaa = bool(sess["uaa_token"] or sess["uaa_refresh_token"])
    has_gric = bool(sess["gric_access_token"])

    print("\n" + "=" * 56)
    print("提取摘要")
    print("=" * 56)
    print(f"UAA Token        : {'已提取 (' + sess['uaa_token'][:22] + '...)' if sess['uaa_token'] else '未找到'}")
    print(f"UAA RefreshToken : {'已提取 (' + sess['uaa_refresh_token'][:22] + '...)' if sess['uaa_refresh_token'] else '未找到'}")
    print(f"UAA DeviceId     : {sess['uaa_device_id']}")
    print(f"Account ID       : {sess['account_id'] or '未知'}")
    print(f"GRIC Access JWT  : {'已提取 (长度 ' + str(len(sess['gric_access_token'])) + ')' if has_gric else '未找到'}")
    if has_gric:
        pl = decode_jwt(sess["gric_access_token"]).get("payload") or {}
        exp_ts = pl.get("exp")
        exp_str = dt.datetime.fromtimestamp(exp_ts).isoformat() if exp_ts else "未知"
        print(f"GRIC User / Exp  : userId={sess['gric_user_id']} | exp={exp_str}")

    if args.show:
        print("\n完整会话 JSON：")
        print(json.dumps(sess, ensure_ascii=False, indent=2))

    if not has_uaa and not has_gric:
        print("\n未在 HAR 中找到 UAA Token 或 GRIC JWT。")
        print("请检查代理是否已开启 HTTPS MITM 解密，且在抓包期间打开了领克 APP。")
        sys.exit(1)

    if args.save_session:
        out_path = Path(args.save_session)
        out_path.write_text(json.dumps(sess, ensure_ascii=False, indent=2), encoding="utf-8")
        try:
            os.chmod(out_path, 0o600)
        except Exception:
            pass
        print(f"\n已写入标准会话文件：{out_path}")
        if has_uaa:
            print("现在可以直接运行：")
            print("  python lynkco_sign.py")
            print("  python lynkco_collect.py --daily")
            print("  python har_extract.py <har> --export-ql")

    if args.save:
        if not sess["uaa_token"]:
            print("\n未提取到 UAA token（仅抓到车机 GRIC JWT 时无法单独用于社区签到），未写入 .lynkco_token。")
            sys.exit(3)
        with open(TOKEN_FILE, "w", encoding="utf-8") as f:
            json.dump(
                {"token": sess["uaa_token"], "refreshToken": sess["uaa_refresh_token"], "deviceId": sess["uaa_device_id"], "source": "har"},
                f,
                ensure_ascii=False,
                indent=2,
            )
        try:
            os.chmod(TOKEN_FILE, 0o600)
        except Exception:
            pass
        print(f"\n已写入旧版凭据文件：{TOKEN_FILE}")


if __name__ == "__main__":
    main()
