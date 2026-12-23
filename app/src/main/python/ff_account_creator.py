#!/usr/bin/env python3
"""Free Fire OB56 — Super-Fast Auto Guest Account Creator & Nickname Manager (Standalone)

Built directly from verified OB56 / 1.135.3 Garena v2 & LoginBP endpoints:
  1. POST https://ffmconnect.live.gop.garenanow.com/api/v2/oauth/guest:register (HMAC-SHA256)
  2. POST https://ffmconnect.live.gop.garenanow.com/api/v2/oauth/guest/token:grant
  3. POST /GenerateNickname      (AES-128-CBC protobuf -> suggested clean nickname)
  4. POST /MajorRegister         (AES-128-CBC protobuf + dynamic XOR open_id -> FF account)
  5. POST /ChooseNewbieChoice    (AES-128-CBC protobuf -> newbie preset setup)
  6. POST /MajorLogin            (OB56 profile verification + /ChooseRegion -> account_id + region)
  7. POST /CheckDirtyWords & /MajorModifyNickname (check/rename existing account)

Features high-concurrency ThreadPoolExecutor workers, HTTP keep-alive session pooling,
one-time OB version sync, automatic retry/backoff on transient 429/5xx errors, and
atomic batch JSON + optional uid:password TXT export.
"""

from __future__ import annotations

import argparse
import concurrent.futures
import getpass
import gzip
import hashlib
import hmac
import http.client
import json
import os
import random
import secrets
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
import zlib
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Tuple, Union

AES_KEY = b"4>!?DMF*4U+:T$.4"
AES_IV = b"tru1*eN!tIC.b}j~"

GARENA_APP_ID = 100067
GARENA_CLIENT_ID = "100067"
GARENA_CLIENT_SECRET = (
    "2ee44819e9b4598845141067b281621874d0d5d7af9d8f7e00c1e54715b7d1e3"
)
GARENA_GUEST_REGISTER_URLS = [
    "https://ffmconnect.live.gop.garenanow.com/api/v2/oauth/guest:register",
    "https://100067.connect.garena.com/api/v2/oauth/guest:register",
]
GARENA_GUEST_GRANT_V2_URLS = [
    "https://ffmconnect.live.gop.garenanow.com/api/v2/oauth/guest/token:grant",
    "https://100067.connect.garena.com/api/v2/oauth/guest/token:grant",
]
GARENA_GUEST_GRANT_V1_URL = "https://100067.connect.garena.com/oauth/guest/token/grant"

LOGIN_BASE_URLS = [
    "https://loginbp.ppmainecoonghj.com",
    "https://loginbp.ggblueshark.com",
]
VERSION_CHECK_URL_TEMPLATE = (
    "https://version.ggwhitehawk.com/live/ver.php?version={version}&lang=en&device=android"
)

RELEASE_VERSION = "OB56"
CLIENT_VERSION = "1.135.3"
CLIENT_VERSION_CODE = "2019121489"
LIVE_VERCFG_SIGN = "1.d730388340c30660"
SIGNATURE_MD5 = "7428b253defc164018c604a1ebbfebdf"
DEVICE_MODEL = "Xiaomi 25028RN03A"
OS_INFO = "Android OS 15 / API-35 (AP3A.240905.015.A2/A15.0.33.0.VGWMIXM)"
CARRIER = "Robi"
NETWORK_TYPE = "WIFI"
COUNTRY_CODE = "BD"

# Dynamic open_id XOR mask verified against /MajorRegister field 14
OPENID_XOR_KEY = [
    0, 0, 0, 2, 0, 1, 7, 0,
    0, 0, 0, 0, 2, 0, 1, 7,
    0, 0, 0, 0, 0, 2, 0, 1,
    7, 0, 0, 0, 0, 0, 2, 0,
]

OB56_102_HEX = "4a521717585a5f0848530e170e58110d173a5d0508545c730914076a1507525b436b5a0162"
OB56_108_HEX = (
    "474752450101010074020000a1c032da9739fca9d42675b36ae2d8bb1eb62363db9e9aacf5e31b69bba429f196af2a8d"
    "07fc613241718f7b614109fa3ad737f74ed07d8102719606abe4a08b9535b4edebc820f32a71b5ec6c13691b95ff26dc"
    "3fc04c7b56961743ba398580cc82fe653005f417a05814f4d9a724a4b0c88954c141c765de7ee4833cf72db56cb65b04"
    "1440fbc85cb901eb6a8c391989645e18233d40eb488411d71cda9af027b9746d05a8d4eafa737db9dd4a876eee8ccb5a"
    "7d76ae9ac3c786a2e601bc0ebd50696a34b3b0e0e6ba74b4608cd73b3a513acda9eddc05d23dad74b4840d99e1c7abb7"
    "d880c1519806124ba63aeda42a5658e45b7311d5a7d0e1d1e17c95bb83c9f23c6d5ffa32ef2aa1314084727fff95704f"
    "5194e2f79cd02c5dd5407a31fade65f53246d7f1f2672ebad8ecbd5cef2f55358f20307b80642f2b694bb34bb51a3eeb"
    "f615f9e0dc8157f15adea4fb1187daeaf11141c5f4299bdfebf5da802ffcaa2d2c1dcda0ecba2af2fb95a03a93a60189"
    "508f1d55a3e8759fc12f1589a40be776f941250127a3a4c50cfb3c5272201181c615a479ff73b269f4d0ad427ec9579fe"
    "c714ce46821db1285f3aa6c4ac08c18d209dd1db665c497f24926fb63ffc299236bc12b8b0a8eec7b02fa1bd2a0d163b"
    "52520706a96aeda5b715144ad6f43760ac1b8e64d5513c4eb0a7beb8f1fc45acc92a8f7cee77fee3e3411a94fb81921a"
    "b347a61284d2031899677a0efe11a4fa40a46e53ff3d9e1e333de215eeaab16d8f16885c45f1a11cf28d4fe3d08f58d3"
    "4a0a326bb9bc4374fc5ebf3f8df781630b04d106791397c26a37f891aeb1722b72c3c21789f0753d63d508b2705d62a4b"
    "5671aefae8e902c041dea04bdbf71523a85bbbb3798e162133017d4751665cd1f6f3959dd5d48d7873541b8c0ade5731"
    "e94b8177f6b089"
)

MAJOR_LOGIN_PROFILES = [
    {
        "name": "ob56_capture_real",
        "f8": "Android OS 14 / API-34 (UP1A.231005.007/E135FXXSEEZE2)",
        "f12": 1672,
        "f13": 750,
        "f14": "338",
        "f15": "ARMv7 VFPv3 NEON | 2002 | 8",
        "f16": 3702,
        "f17": "Mali-G52",
        "f18": "OpenGL ES 3.2 v1.r38p1-01bet0-mbs2v41_0.6d20ec041e51b2f2d25dfc265586ebe8",
        "f25": "samsung SM-E135F",
        "f60": 52037,
        "f61": 5355,
        "f62": 3723,
        "f63": 3,
        "f64": 5483,
        "f65": 52037,
        "f66": 5483,
        "f67": 52037,
        "f73": 1,
        "f74": "/data/app/com.dts.freefireth-luEmAzOfnaLrcevaINXDzw==/lib/arm64",
        "f77": "2005116b63d621a3d42d55a46afff998|/data/app/com.dts.freefireth-luEmAzOfnaLrcevaINXDzw==/base.apk",
        "f90": "Khulna",
        "f91": "D",
        "f92": 10524,
        "f94": "KqsHT3Yeqo3RLRl8efNiL3aL/1SHwlSrtK0DwNAqdkNBQz70TeVy+icaIwuR3UK4b65Uf3IG5xBFEv0uu+jQZI+rOYCmNCsXjJT4QcZaYgoaaUGG",
        "f95": 111107,
        "f96": '{"cur_rate":null,"support_etc2":false}',
        "f102": OB56_102_HEX,
        "f103": 1,
        "f104": 53792,
        "f106": "https://dl-bs.ggpolarbear.com/live/ABHotUpdates/|https://core-bs.ggpolarbear.com/live/ABHotUpdates/|6a424c8e961f5b2ca2bb70259b5a2685",
        "f107": "",
        "f108": OB56_108_HEX,
        "include_env": True,
    },
    {
        "name": "ob56_clean_minimal",
        "include_env": False,
    },
]

_LOCAL_NICK_PREFIXES = (
    "Nova", "Vex", "Kairo", "Zyn", "Rift", "Apex", "Blaze", "Frost",
    "Shadow", "Ghost", "Nyx", "Draco", "Titan", "Storm", "Echo", "Rogue",
    "Sniper", "Venom", "Astra", "Cyber", "Pulse", "Razor", "Falcon", "Viper",
)

try:
    import requests as _requests
    from requests.adapters import HTTPAdapter as _HTTPAdapter  # type: ignore
except ImportError:
    _requests = None
    _HTTPAdapter = None

try:
    from Crypto.Cipher import AES as _PyCryptoAES  # type: ignore
except ImportError:
    _PyCryptoAES = None

try:
    from cryptography.hazmat.primitives.ciphers import (  # type: ignore
        Cipher as _CryptoCipher,
        algorithms as _CryptoAlg,
        modes as _CryptoModes,
    )
except ImportError:
    _CryptoCipher = None
    _CryptoAlg = None
    _CryptoModes = None

_THREAD_LOCAL = threading.local()
_VER_SYNC_LOCK = threading.Lock()
_VER_SYNCED = False
_VER_SYNC_DATA: Dict[str, Any] = {}
_PRINT_LOCK = threading.Lock()
_FILE_LOCK = threading.Lock()


def _get_requests_session():
    if _requests is None:
        return None
    sess = getattr(_THREAD_LOCAL, "session", None)
    if sess is None:
        sess = _requests.Session()
        if _HTTPAdapter is not None:
            adapter = _HTTPAdapter(pool_connections=16, pool_maxsize=16)
            sess.mount("https://", adapter)
            sess.mount("http://", adapter)
        _THREAD_LOCAL.session = sess
    return sess


def _pkcs7_pad(data: bytes, block_size: int = 16) -> bytes:
    pad_len = block_size - (len(data) % block_size)
    return data + bytes([pad_len] * pad_len)


def aes_encrypt_cbc(raw: bytes, key: Optional[bytes] = None, iv: Optional[bytes] = None) -> bytes:
    k = AES_KEY if key is None else key
    v = AES_IV if iv is None else iv
    if _PyCryptoAES is not None:
        return _PyCryptoAES.new(k, _PyCryptoAES.MODE_CBC, v).encrypt(_pkcs7_pad(raw, 16))
    if _CryptoCipher is not None:
        enc = _CryptoCipher(_CryptoAlg.AES(k), _CryptoModes.CBC(v)).encryptor()
        return enc.update(_pkcs7_pad(raw, 16)) + enc.finalize()
    proc = subprocess.run(
        ["openssl", "enc", "-e", "-aes-128-cbc", "-K", k.hex(), "-iv", v.hex()],
        input=raw,
        capture_output=True,
    )
    if proc.returncode != 0:
        raise RuntimeError(
            "AES missing (`pip install pycryptodome` or `openssl`): "
            + proc.stderr.decode(errors="ignore")
        )
    return proc.stdout


def encode_varint(n: int) -> bytes:
    out = bytearray()
    n = int(n)
    if n < 0:
        n &= (1 << 64) - 1
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out.append(b | 0x80)
        else:
            out.append(b)
            break
    return bytes(out)


def pb_varint(field_num: int, val: int) -> bytes:
    return encode_varint((field_num << 3) | 0) + encode_varint(val)


def pb_bytes(field_num: int, val: bytes) -> bytes:
    return encode_varint((field_num << 3) | 2) + encode_varint(len(val)) + val


def pb_str(field_num: int, val: str) -> bytes:
    return pb_bytes(field_num, val.encode("utf-8"))


def read_varint(buf: bytes, idx: int) -> Tuple[int, int]:
    res, shift = 0, 0
    while True:
        b = buf[idx]
        idx += 1
        res |= (b & 0x7F) << shift
        if not (b & 0x80):
            return res, idx
        shift += 7


def decode_pb(buf: bytes) -> Dict[int, Union[int, bytes]]:
    idx, length = 0, len(buf)
    out: Dict[int, Union[int, bytes]] = {}
    while idx < length:
        tag, idx = read_varint(buf, idx)
        field_num, wire_type = tag >> 3, tag & 7
        if field_num == 0:
            break
        if wire_type == 0:
            val, idx = read_varint(buf, idx)
            out[field_num] = val
        elif wire_type == 1:
            out[field_num] = buf[idx : idx + 8]
            idx += 8
        elif wire_type == 2:
            ln, idx = read_varint(buf, idx)
            out[field_num] = buf[idx : idx + ln]
            idx += ln
        elif wire_type == 5:
            out[field_num] = buf[idx : idx + 4]
            idx += 4
        else:
            break
    return out


def _pb_str(d: Dict[int, Union[int, bytes]], fn: int, default: str = "") -> str:
    val = d.get(fn)
    if isinstance(val, (bytes, bytearray)):
        return bytes(val).decode("utf-8", "replace")
    return default


def _pb_int(d: Dict[int, Union[int, bytes]], fn: int, default: int = 0) -> int:
    val = d.get(fn)
    return val if isinstance(val, int) else default


def _xor_encrypt_open_id(open_id: str) -> bytes:
    raw = open_id.encode("utf-8")
    return bytes(b ^ OPENID_XOR_KEY[i % len(OPENID_XOR_KEY)] ^ 48 for i, b in enumerate(raw))


def _garena_signature(raw_json_bytes: bytes) -> str:
    return hmac.new(
        GARENA_CLIENT_SECRET.encode("utf-8"),
        raw_json_bytes,
        hashlib.sha256,
    ).hexdigest()


def _decompress_body(content: bytes, enc: str = "") -> bytes:
    if not content:
        return content
    enc_l = (enc or "").lower()
    if enc_l == "deflate":
        try:
            return zlib.decompress(content)
        except zlib.error:
            try:
                return zlib.decompress(content, -zlib.MAX_WBITS)
            except zlib.error:
                return content
    if content.startswith(b"\x1f\x8b"):
        try:
            return gzip.decompress(content)
        except Exception:
            return content
    return content


def _http_post_once(url: str, body: bytes, headers: Dict[str, str], timeout: float = 12.0) -> Tuple[int, bytes]:
    sess = _get_requests_session()
    if sess is not None:
        resp = sess.post(url, data=body, headers=headers, timeout=timeout)
        return resp.status_code, _decompress_body(resp.content)
    req = urllib.request.Request(url, data=body, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            enc = resp.headers.get("Content-Encoding") or ""
            return resp.status, _decompress_body(resp.read(), enc)
    except urllib.error.HTTPError as exc:
        try:
            err_body = exc.read()
        except Exception:
            err_body = b""
        return exc.code, err_body


def _http_post(
    url: str,
    body: bytes,
    headers: Dict[str, str],
    timeout: float = 12.0,
    retries: int = 2,
) -> Tuple[int, bytes]:
    """HTTP POST with keep-alive pooling and smart backoff on 429/5xx/network glitches."""
    last_exc: Optional[Exception] = None
    last_resp: Tuple[int, bytes] = (0, b"")
    for attempt in range(retries + 1):
        try:
            st, raw = _http_post_once(url, body, headers, timeout=timeout)
            last_resp = (st, raw)
            if st not in (429, 500, 502, 503, 504):
                return st, raw
        except (
            urllib.error.URLError,
            http.client.HTTPException,
            TimeoutError,
            OSError,
        ) as exc:
            last_exc = exc
        except Exception as exc:
            if _requests is not None and isinstance(exc, _requests.RequestException):
                last_exc = exc
            else:
                raise
        if attempt < retries:
            delay = min(1.5, 0.14 * (2 ** attempt) + random.uniform(0.03, 0.12))
            if last_resp[0] == 429:
                delay += 0.35
            time.sleep(delay)
    if last_resp[0] != 0:
        return last_resp
    if last_exc is not None:
        raise last_exc
    return 0, b""


def unity_headers(jwt_token: str = "") -> Dict[str, str]:
    auth = f"Bearer {jwt_token}" if jwt_token else "Bearer "
    return {
        "User-Agent": "UnityPlayer/2018.4.12f1 (UnityWebRequest/1.0, libcurl/8.5.0-DEV)",
        "Accept": "*/*",
        "Accept-Encoding": "deflate, gzip",
        "X-GA-SV": str(int(time.time())),
        "Authorization": auth,
        "X-GA": "v1 1",
        "ReleaseVersion": RELEASE_VERSION,
        "Content-Type": "application/x-www-form-urlencoded",
        "X-Unity-Version": "2018.4.12f1",
    }


def garena_form_headers() -> Dict[str, str]:
    return {
        "Content-Type": "application/x-www-form-urlencoded",
        "User-Agent": f"GarenaMSDK/4.0.19P10(I2404 ;Android 15;en;{COUNTRY_CODE};)",
        "Accept-Encoding": "gzip",
    }


def garena_json_headers(signature: str = "") -> Dict[str, str]:
    hdrs = {
        "Content-Type": "application/json; charset=utf-8",
        "Accept": "application/json",
        "Accept-Encoding": "gzip",
        "User-Agent": f"GarenaMSDK/4.0.19P10(I2404 ;Android 15;en;{COUNTRY_CODE};)",
    }
    if signature:
        hdrs["Authorization"] = f"Signature {signature}"
    return hdrs


def _fast_local_nick() -> str:
    prefix = random.choice(_LOCAL_NICK_PREFIXES)
    return f"{prefix}{secrets.token_hex(3).upper()}"


def register_garena_guest(password: Optional[str] = None) -> Tuple[str, str]:
    raw_pw = password or f"FF_OB56_{secrets.token_hex(6)}"
    pw_hash = hashlib.sha256(raw_pw.encode("utf-8")).hexdigest().upper()
    payload = {
        "app_id": GARENA_APP_ID,
        "client_type": 2,
        "source": 2,
        "password": pw_hash,
    }
    body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
    hdrs = garena_json_headers(_garena_signature(body))

    last_status, last_raw = 0, b""
    last_err = ""
    for url in GARENA_GUEST_REGISTER_URLS:
        try:
            status, raw = _http_post(url, body, hdrs, timeout=10.0, retries=2)
            last_status, last_raw = status, raw
            if status == 200 and raw:
                data = json.loads(raw.decode("utf-8"))
                uid_val = (data.get("data") or {}).get("uid") or data.get("uid")
                if uid_val:
                    return str(uid_val), pw_hash
        except Exception as exc:
            last_err = str(exc)
    raise RuntimeError(
        f"Garena guest register HTTP {last_status}: {last_raw[:200]!r} {last_err}".strip()
    )


def guest_oauth_grant(uid: str, password: str) -> Dict[str, Any]:
    try:
        uid_val: Any = int(uid) if str(uid).isdigit() else str(uid)
    except Exception:
        uid_val = str(uid)
    v2_body = json.dumps(
        {
            "client_id": GARENA_APP_ID,
            "client_secret": GARENA_CLIENT_SECRET,
            "client_type": 2,
            "password": password,
            "response_type": "token",
            "uid": uid_val,
        },
        separators=(",", ":"),
    ).encode("utf-8")
    v2_hdrs = garena_json_headers()
    last_err = ""
    for url in GARENA_GUEST_GRANT_V2_URLS:
        try:
            status, raw = _http_post(url, v2_body, v2_hdrs, timeout=10.0, retries=2)
            if status == 200 and raw:
                parsed = json.loads(raw.decode("utf-8"))
                inner = parsed.get("data") if isinstance(parsed.get("data"), dict) else parsed
                if isinstance(inner, dict) and inner.get("access_token") and inner.get("open_id"):
                    return inner
                last_err = f"{url} -> {parsed}"
            else:
                last_err = f"{url} HTTP {status}: {raw[:160]!r}"
        except Exception as exc:
            last_err = f"{url} err: {exc}"

    form = urllib.parse.urlencode(
        {
            "uid": uid,
            "password": password,
            "response_type": "token",
            "client_type": "2",
            "client_id": GARENA_CLIENT_ID,
            "client_secret": GARENA_CLIENT_SECRET,
        }
    ).encode("utf-8")
    status, raw = _http_post(GARENA_GUEST_GRANT_V1_URL, form, garena_form_headers(), timeout=12.0, retries=2)
    if status != 200:
        raise RuntimeError(f"Guest OAuth HTTP {status}: {raw[:300]!r} ({last_err})")
    data = json.loads(raw.decode("utf-8"))
    if "access_token" not in data:
        raise RuntimeError(f"Guest OAuth failed: {data}")
    return data


def _post_loginbp(path: str, pb_payload: bytes, jwt_token: str = "") -> Tuple[int, bytes]:
    enc = aes_encrypt_cbc(pb_payload)
    hdrs = unity_headers(jwt_token)
    last = (0, b"")
    for base in list(LOGIN_BASE_URLS):
        try:
            st, raw = _http_post(f"{base}{path}", enc, hdrs, timeout=12.0, retries=1)
            last = (st, raw)
            if st == 200 and raw:
                return st, raw
        except Exception as exc:
            last = (0, str(exc).encode("utf-8", "ignore"))
    return last


def generate_nickname(open_id: str, lang: str = "en") -> str:
    pb = pb_str(1, lang) + pb_str(2, open_id)
    st, raw = _post_loginbp("/GenerateNickname", pb)
    if st != 200 or not raw:
        return _fast_local_nick()
    return _pb_str(decode_pb(raw), 1) or _fast_local_nick()


def major_register(
    nickname: str,
    access_token: str,
    open_id: str,
    character_id: int = 102000007,
) -> int:
    f14_enc = _xor_encrypt_open_id(open_id)
    pb = b"".join([
        pb_str(1, nickname),
        pb_str(2, access_token),
        pb_str(3, open_id),
        pb_varint(5, character_id),
        pb_varint(6, 4),
        pb_varint(7, 1),
        pb_varint(13, 1),
        pb_bytes(14, f14_enc),
        pb_str(15, "en"),
        pb_varint(16, 1),
        pb_str(20, CLIENT_VERSION),
        pb_varint(21, 1),
        pb_bytes(22, bytes.fromhex(OB56_108_HEX)),
    ])
    st, raw = _post_loginbp("/MajorRegister", pb)
    if st != 200 or not raw:
        raise RuntimeError(f"/MajorRegister HTTP {st}: {raw[:200]!r}")
    resp = decode_pb(raw)
    account_id = _pb_int(resp, 3)
    if not account_id:
        raise RuntimeError(f"/MajorRegister did not return account_id: {resp}")
    return account_id


def choose_newbie_choice(account_id: int, choice: int = 1) -> bool:
    pb = pb_varint(1, account_id) + pb_varint(2, choice) + pb_varint(3, 3)
    st, _ = _post_loginbp("/ChooseNewbieChoice", pb)
    return st == 200


REGIONAL_IPS: Dict[str, List[str]] = {
    "BD": ["103.145.210.140", "103.191.178.178", "103.191.179.228", "103.205.180.12"],
    "IND": ["103.212.144.10", "49.36.128.45", "106.51.72.18"],
    "ME": ["178.130.120.15", "82.167.12.33"],
    "SG": ["103.252.112.5", "118.189.15.22"],
    "ID": ["103.10.66.12", "180.252.88.19"],
    "PK": ["110.37.224.15", "182.185.120.25"],
    "VN": ["113.161.72.18", "14.161.24.55"],
    "TH": ["110.168.42.19", "171.96.178.44"],
    "TW": ["114.32.45.18", "61.220.112.40"],
    "BR": ["177.67.80.12", "187.115.44.90"],
    "US": ["172.56.21.44", "104.192.80.15"],
    "SAC": ["181.46.120.15", "190.192.88.40"],
    "EUROPE": ["185.60.112.15", "88.198.24.110"],
    "RU": ["95.165.40.18", "178.176.72.44"],
}


def _detect_public_ip(default_ip: str = "103.145.210.140") -> str:
    pool = REGIONAL_IPS.get(COUNTRY_CODE.upper())
    if pool:
        return random.choice(pool)
    return default_ip


def sync_live_ob_version(timeout: float = 2.0, force: bool = False) -> Dict[str, Any]:
    """Query Garena live version check endpoint once (thread-safe) for ReleaseVersion and server URL."""
    global RELEASE_VERSION, _VER_SYNCED, _VER_SYNC_DATA
    if _VER_SYNCED and not force:
        return _VER_SYNC_DATA
    with _VER_SYNC_LOCK:
        if _VER_SYNCED and not force:
            return _VER_SYNC_DATA
        _VER_SYNCED = True
        url = VERSION_CHECK_URL_TEMPLATE.format(version=urllib.parse.quote(CLIENT_VERSION))
        try:
            req = urllib.request.Request(
                url,
                headers={"User-Agent": "UnityPlayer/2018.4.12f1", "Accept": "application/json"},
                method="GET",
            )
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read().decode("utf-8", "ignore")
                data = json.loads(raw)
            if not isinstance(data, dict):
                return {}
            rel = str(data.get("latest_release_version") or "").strip()
            surl = str(data.get("server_url") or "").strip().rstrip("/")
            if rel:
                RELEASE_VERSION = rel
            if surl and surl not in LOGIN_BASE_URLS:
                LOGIN_BASE_URLS.insert(0, surl)
            _VER_SYNC_DATA = data
            return data
        except Exception:
            return {}


def build_major_login_pb(
    access_token: str,
    open_id: str,
    client_ts: Optional[int] = None,
    profile: Optional[Dict[str, Any]] = None,
    client_ip: str = "103.145.210.140",
) -> bytes:
    ts = int(client_ts if client_ts is not None else time.time())
    now_str = datetime.fromtimestamp(ts, tz=timezone.utc).strftime("%Y-%m-%d %H:%M:%S")
    prof = profile or MAJOR_LOGIN_PROFILES[0]
    parts = [
        pb_str(3, now_str),
        pb_str(4, "free fire"),
        pb_varint(5, 1),
        pb_str(7, CLIENT_VERSION),
        pb_str(8, str(prof.get("f8") or OS_INFO)),
        pb_str(9, "Handheld"),
        pb_str(10, CARRIER),
        pb_str(11, NETWORK_TYPE),
        pb_varint(12, int(prof.get("f12", 1672))),
        pb_varint(13, int(prof.get("f13", 750))),
        pb_str(14, str(prof.get("f14") or "338")),
        pb_str(15, str(prof.get("f15") or "ARMv7 VFPv3 NEON | 2002 | 8")),
        pb_varint(16, int(prof.get("f16", 3702))),
        pb_str(17, str(prof.get("f17") or "Mali-G52")),
        pb_str(18, str(prof.get("f18") or "OpenGL ES 3.2 v1.r38p1-01bet0-mbs2v41_0.6d20ec041e51b2f2d25dfc265586ebe8")),
        pb_str(19, f"Google|{uuid.uuid4()}"),
        pb_str(20, client_ip),
        pb_str(21, "en"),
        pb_str(22, open_id),
        pb_str(23, "4"),
        pb_str(24, "Handheld"),
        pb_str(25, str(prof.get("f25") or DEVICE_MODEL)),
        pb_str(26, COUNTRY_CODE),
        pb_str(29, access_token),
        pb_varint(30, 1),
        pb_str(41, CARRIER),
        pb_str(42, NETWORK_TYPE),
        pb_str(57, SIGNATURE_MD5),
        pb_str(81, "64"),
        pb_str(83, CLIENT_VERSION_CODE),
        pb_str(93, "android"),
    ]
    if prof.get("include_env", True):
        parts.extend(
            [
                pb_varint(60, int(prof.get("f60", 52037))),
                pb_varint(61, int(prof.get("f61", 5355))),
                pb_varint(62, int(prof.get("f62", 3723))),
                pb_varint(63, int(prof.get("f63", 3))),
                pb_varint(64, int(prof.get("f64", 5483))),
                pb_varint(65, int(prof.get("f65", 52037))),
                pb_varint(66, int(prof.get("f66", 5483))),
                pb_varint(67, int(prof.get("f67", 52037))),
                pb_varint(73, int(prof.get("f73", 1))),
                pb_str(74, str(prof.get("f74") or "/data/app/com.dts.freefireth-luEmAzOfnaLrcevaINXDzw==/lib/arm64")),
                pb_varint(76, 1),
                pb_str(77, str(prof.get("f77") or "2005116b63d621a3d42d55a46afff998|/data/app/com.dts.freefireth-luEmAzOfnaLrcevaINXDzw==/base.apk")),
                pb_varint(78, 3),
                pb_varint(79, 2),
                pb_varint(85, 3),
                pb_str(86, "OpenGLES2"),
                pb_varint(87, 8191),
                pb_varint(88, 4),
                pb_str(90, str(prof.get("f90") or "Khulna")),
                pb_str(91, str(prof.get("f91") or "D")),
                pb_varint(92, int(prof.get("f92", 10524))),
                pb_str(94, str(prof["f94"])),
                pb_varint(95, int(prof.get("f95", 111107))),
                pb_str(96, str(prof.get("f96") or '{"cur_rate":null,"support_etc2":false}')),
                pb_varint(97, 1),
                pb_varint(98, 1),
                pb_str(99, "4"),
                pb_str(100, "4"),
                pb_bytes(102, bytes.fromhex(str(prof.get("f102") or OB56_102_HEX))),
                pb_varint(103, int(prof.get("f103", 1))),
                pb_varint(104, int(prof.get("f104", 53792))),
                pb_varint(105, 1),
                pb_str(106, str(prof.get("f106") or "https://dl-bs.ggpolarbear.com/live/ABHotUpdates/|https://core-bs.ggpolarbear.com/live/ABHotUpdates/|6a424c8e961f5b2ca2bb70259b5a2685")),
                pb_str(107, str(prof.get("f107") or LIVE_VERCFG_SIGN)),
                pb_bytes(108, bytes.fromhex(str(prof.get("f108") or OB56_108_HEX))),
            ]
        )
    return b"".join(parts)


def _extract_major_login_error(raw: bytes) -> str:
    if not raw:
        return "empty response"
    pb_data = raw[64:] if len(raw) > 64 else raw
    try:
        f = decode_pb(pb_data)
        if isinstance(f.get(13), (bytes, bytearray)):
            sub13 = decode_pb(bytes(f[13]))
            msg = _pb_str(sub13, 4)
            code = _pb_int(sub13, 2)
            if msg:
                return f"{msg} (code={code})" if code else msg
        for fn in (4, 13, 14):
            s = _pb_str(f, fn)
            if s:
                return s
    except Exception:
        pass
    txt = raw.decode("utf-8", "ignore")
    if "Protection Bypass" in txt:
        return "Protection Bypass"
    return repr(raw[:120])


def major_login(
    access_token: str,
    open_id: str,
    verify_second_login: bool = True,
) -> Dict[str, Any]:
    sync_live_ob_version()
    client_ip = _detect_public_ip()
    last_err = ""
    for p_idx, prof in enumerate(MAJOR_LOGIN_PROFILES):
        pb = build_major_login_pb(
            access_token, open_id, client_ts=int(time.time()), profile=prof, client_ip=client_ip
        )
        enc = aes_encrypt_cbc(pb)
        for base in list(LOGIN_BASE_URLS):
            try:
                st, raw = _http_post(f"{base}/MajorLogin", enc, unity_headers(), timeout=12.0, retries=1)
            except Exception as exc:
                last_err = f"{base} err: {exc}"
                continue
            if st == 200 and raw:
                pb_data = raw[64:] if len(raw) > 64 else raw
                f = decode_pb(pb_data)
                jwt = _pb_str(f, 8)
                if jwt:
                    account_id = _pb_int(f, 1)
                    region = _pb_str(f, 2) or _pb_str(f, 7) or COUNTRY_CODE
                    server_url = _pb_str(f, 10).rstrip("/")
                    if not server_url:
                        cr_pb = pb_str(1, region or COUNTRY_CODE) + pb_varint(2, 1)
                        _http_post(
                            f"{base}/ChooseRegion",
                            aes_encrypt_cbc(cr_pb),
                            unity_headers(jwt),
                            timeout=10.0,
                            retries=1,
                        )
                        if verify_second_login:
                            st2, raw2 = _http_post(
                                f"{base}/MajorLogin",
                                aes_encrypt_cbc(pb),
                                unity_headers(),
                                timeout=12.0,
                                retries=1,
                            )
                            if st2 == 200 and raw2:
                                f2 = decode_pb(raw2[64:] if len(raw2) > 64 else raw2)
                                account_id = _pb_int(f2, 1) or account_id
                                region = _pb_str(f2, 2) or _pb_str(f2, 7) or region
                                jwt = _pb_str(f2, 8) or jwt
                                server_url = _pb_str(f2, 10).rstrip("/")
                    if not server_url:
                        server_url = "https://clientbp.ppmainecoonghj.com"
                    return {
                        "account_id": account_id,
                        "region": region,
                        "jwt_token": jwt,
                        "server_url": server_url,
                    }
                last_err = f"{base} [{prof['name']}]: {_extract_major_login_error(raw)}"
                if "Protection Bypass" in last_err:
                    break
            else:
                last_err = f"{base} HTTP {st}: {raw[:120]!r}"
        if p_idx < len(MAJOR_LOGIN_PROFILES) - 1:
            time.sleep(0.25)
    raise RuntimeError(f"/MajorLogin failed ({last_err})")


def check_dirty_words(server_url: str, jwt_token: str, name: str) -> Tuple[bool, int]:
    pb = pb_str(1, name) + pb_varint(2, 1)
    st, _ = _http_post(f"{server_url}/CheckDirtyWords", aes_encrypt_cbc(pb), unity_headers(jwt_token))
    return st == 200, st


def modify_nickname(server_url: str, jwt_token: str, new_name: str) -> Tuple[bool, int, bytes]:
    pb = pb_str(1, new_name) + pb_varint(2, 1)
    st, raw = _http_post(f"{server_url}/MajorModifyNickname", aes_encrypt_cbc(pb), unity_headers(jwt_token))
    return st == 200, st, raw


def create_new_guest_account(
    custom_nick: str = "",
    *,
    fast: bool = False,
    verbose: bool = True,
    retries: int = 2,
) -> Dict[str, Any]:
    """Create 1 complete region-locked Free Fire OB56 Guest account with automatic retry."""
    sync_live_ob_version()
    last_exc: Optional[Exception] = None

    for attempt in range(retries + 1):
        try:
            if verbose:
                print("[1/5] Registering fresh Garena Guest UID (v2 API) ...")
            uid, pw = register_garena_guest()
            oauth = guest_oauth_grant(uid, pw)
            access_token = oauth["access_token"]
            open_id = oauth["open_id"]

            c_nick = custom_nick.strip()
            if c_nick:
                nick = c_nick
            elif fast:
                nick = _fast_local_nick()
            else:
                nick = generate_nickname(open_id)
            if verbose:
                print(f"[2/5] Selected Nickname: {nick}")

            if verbose:
                print("[3/5] Calling /MajorRegister ...")
            account_id = major_register(nick, access_token, open_id)

            if verbose:
                print("[4/5] Calling /ChooseNewbieChoice ...")
            choose_newbie_choice(account_id, choice=1)

            if verbose:
                print("[5/5] Verifying via /MajorLogin ...")
            login_info: Dict[str, Any] = {
                "account_id": account_id,
                "region": COUNTRY_CODE,
                "server_url": "https://clientbp.ppmainecoonghj.com",
            }
            try:
                login_info = major_login(
                    access_token,
                    open_id,
                    verify_second_login=(not fast),
                )
            except Exception as exc:
                if verbose:
                    print(
                        f"[WARN] Account created (UID={uid}, ID={account_id}), /MajorLogin verify skipped: {exc}"
                    )

            return {
                "uid": uid,
                "password": pw,
                "open_id": open_id,
                "account_id": account_id or login_info["account_id"],
                "nickname": nick,
                "region": login_info.get("region") or COUNTRY_CODE,
                "server_url": login_info.get("server_url") or "",
                "created_at_utc": datetime.now(tz=timezone.utc).strftime("%Y-%m-%d %H:%M:%S UTC"),
            }
        except Exception as exc:
            last_exc = exc
            if attempt < retries:
                time.sleep(0.2 + random.uniform(0.05, 0.25))
    assert last_exc is not None
    raise last_exc


def _load_existing_json(path: str) -> List[Dict[str, Any]]:
    if not path or not os.path.exists(path):
        return []
    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
            return data if isinstance(data, list) else []
    except Exception:
        return []


def _save_accounts_atomic(
    out_json: str,
    records: List[Dict[str, Any]],
    out_txt: str = "",
) -> None:
    tmp_json = f"{out_json}.tmp"
    with open(tmp_json, "w", encoding="utf-8") as f:
        json.dump(records, f, indent=2, ensure_ascii=False)
    os.replace(tmp_json, out_json)
    if out_txt:
        tmp_txt = f"{out_txt}.tmp"
        with open(tmp_txt, "w", encoding="utf-8") as f:
            for r in records:
                f.write(f"{r.get('uid', '')}:{r.get('password', '')}\n")
        os.replace(tmp_txt, out_txt)


def create_accounts_batch(
    count: int,
    *,
    out_json: str = "created_accounts.json",
    out_txt: str = "",
    workers: int = 8,
    custom_nick: str = "",
    fast: bool = False,
    quiet: bool = False,
) -> Tuple[List[Dict[str, Any]], int, float]:
    """Create `count` accounts concurrently and persist atomically."""
    global _VER_SYNCED
    if not _VER_SYNCED:
        sync_live_ob_version()

    existing = _load_existing_json(out_json)
    new_accounts: List[Dict[str, Any]] = []
    failed = 0
    done_count = 0
    t_start = time.monotonic()

    if count == 1:
        acc = create_new_guest_account(
            custom_nick=custom_nick,
            fast=fast,
            verbose=(not quiet),
            retries=2,
        )
        new_accounts.append(acc)
        existing.append(acc)
        _save_accounts_atomic(out_json, existing, out_txt=out_txt)
        elapsed = time.monotonic() - t_start
        if not quiet:
            print(
                f"[CREATED] UID={acc['uid']} | PASS={acc['password']} | "
                f"ID={acc['account_id']} | REGION={acc['region']} | NICK={acc['nickname']} ({elapsed:.2f}s)"
            )
        return new_accounts, 0, elapsed

    worker_count = max(1, min(int(workers), count, 32))
    if not quiet:
        mode_tag = "TURBO" if fast else "STANDARD"
        print(
            f"[BATCH] Creating {count} guest accounts ({mode_tag}, workers={worker_count}, region={COUNTRY_CODE}) ..."
        )

    def _worker(slot_idx: int) -> Tuple[int, Optional[Dict[str, Any]], str, float]:
        t0 = time.monotonic()
        try:
            acc = create_new_guest_account(
                custom_nick="",
                fast=fast,
                verbose=False,
                retries=2,
            )
            return slot_idx, acc, "", time.monotonic() - t0
        except Exception as exc:
            return slot_idx, None, str(exc), time.monotonic() - t0

    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=worker_count) as pool:
            futures = [pool.submit(_worker, i) for i in range(count)]
            for fut in concurrent.futures.as_completed(futures):
                _, acc, err, dur = fut.result()
                done_count += 1
                if acc is not None:
                    with _FILE_LOCK:
                        new_accounts.append(acc)
                        existing.append(acc)
                        if len(new_accounts) % 10 == 0 or done_count == count:
                            _save_accounts_atomic(out_json, existing, out_txt=out_txt)
                    if not quiet:
                        with _PRINT_LOCK:
                            print(
                                f"[{done_count}/{count}] OK   UID={acc['uid']} | PASS={acc['password']} | "
                                f"ID={acc['account_id']} | {acc['region']} | {acc['nickname']} ({dur:.2f}s)"
                            )
                else:
                    failed += 1
                    with _PRINT_LOCK:
                        print(f"[{done_count}/{count}] FAIL {err} ({dur:.2f}s)")
    except KeyboardInterrupt:
        print("\n[INTERRUPTED] Saving all completed accounts ...")
    finally:
        with _FILE_LOCK:
            _save_accounts_atomic(out_json, existing, out_txt=out_txt)

    elapsed = max(0.001, time.monotonic() - t_start)
    rate = len(new_accounts) / elapsed
    if not quiet:
        extra_txt = f" + {out_txt}" if out_txt else ""
        print(
            f"\n[DONE] Created {len(new_accounts)}/{count} (failed={failed}) "
            f"in {elapsed:.2f}s ({rate:.2f} acc/s) -> {out_json}{extra_txt}"
        )
    return new_accounts, failed, elapsed


def main() -> int:
    global COUNTRY_CODE, _VER_SYNCED
    parser = argparse.ArgumentParser(
        description="Free Fire OB56 — Super-Fast Auto Guest Account Creator & Nickname Manager"
    )
    parser.add_argument("--create", type=int, default=0, help="Create N new Guest accounts and save to --out")
    parser.add_argument("--count", type=int, default=0, help="Alias for --create (create N accounts)")
    parser.add_argument("--workers", type=int, default=8, help="Parallel worker threads for batch creation (default: 8)")
    parser.add_argument("--region", default="BD", help="Target region code (default: BD; e.g. BD, IND, SG, ID, PK, BR, EUROPE)")
    parser.add_argument("--fast", action="store_true", help="Turbo mode: instant local nick + single /MajorLogin verify")
    parser.add_argument("--no-version-sync", action="store_true", help="Skip initial live OB version check")
    parser.add_argument("--txt", default="", help="Also export uid:password lines to this .txt file")
    parser.add_argument("--quiet", "-q", action="store_true", help="Minimal output")
    parser.add_argument("--nick", default="", help="Preferred nickname when creating 1 account")
    parser.add_argument("--check-nick", default="", help="Check nickname via /CheckDirtyWords")
    parser.add_argument("--rename", default="", help="Attempt /MajorModifyNickname on --uid/--password")
    parser.add_argument("--uid", default="", help="Existing Guest UID (for --check-nick / --rename)")
    parser.add_argument("--password", default="", help="Existing Guest Password")
    parser.add_argument("--out", default="created_accounts.json", help="Output JSON file for created accounts")
    args = parser.parse_args()

    if args.region:
        COUNTRY_CODE = args.region.strip().upper() or "BD"
    if args.no_version_sync:
        _VER_SYNCED = True

    batch_count = args.create if args.create > 0 else args.count
    if batch_count > 0:
        _, failed, _ = create_accounts_batch(
            batch_count,
            out_json=args.out,
            out_txt=args.txt,
            workers=args.workers,
            custom_nick=args.nick if batch_count == 1 else "",
            fast=args.fast,
            quiet=args.quiet,
        )
        return 0 if failed < batch_count else 1

    if args.check_nick or args.rename:
        uid = (args.uid or input("Guest UID: ")).strip()
        pw = (args.password or getpass.getpass("Guest Password: ")).strip()
        oauth = guest_oauth_grant(uid, pw)
        sess = major_login(oauth["access_token"], oauth["open_id"])
        if args.check_nick:
            ok, st = check_dirty_words(sess["server_url"], sess["jwt_token"], args.check_nick)
            print(f"/CheckDirtyWords '{args.check_nick}': ok={ok} (HTTP {st})")
        if args.rename:
            ok_chk, st_chk = check_dirty_words(sess["server_url"], sess["jwt_token"], args.rename)
            print(f"/CheckDirtyWords: ok={ok_chk} (HTTP {st_chk})")
            ok, st, raw = modify_nickname(sess["server_url"], sess["jwt_token"], args.rename)
            print(f"/MajorModifyNickname '{args.rename}': ok={ok} (HTTP {st}) {raw[:120]!r}")
        return 0

    while True:
        print("\n--- Super-Fast Guest Account Creator & Nickname Menu ---")
        print("  1. Create 1 New Guest Account (+ /MajorRegister)")
        print("  2. Super-Fast Batch Create N Guest Accounts (Parallel Workers)")
        print("  3. Check Nickname (/CheckDirtyWords) or Rename (/MajorModifyNickname)")
        print("  0. Exit")
        ch = input("Select [0-3]: ").strip()
        if ch == "0":
            break
        if ch in ("1", "2"):
            n = 1 if ch == "1" else int(input("How many accounts? [1-500, default 10]: ").strip() or "10")
            custom = input("Custom Nickname (blank = auto /GenerateNickname): ").strip() if n == 1 else ""
            w = 1
            turbo = False
            txt_path = args.txt
            if n > 1:
                w = int(input("Parallel Workers [default 8]: ").strip() or "8")
                reg_in = input(f"Region [{COUNTRY_CODE}]: ").strip().upper()
                if reg_in:
                    COUNTRY_CODE = reg_in
                turbo = input("Turbo mode (--fast)? [Y/n]: ").strip().lower() != "n"
                if not txt_path:
                    txt_path = input("Also save uid:password .txt file? (blank = skip): ").strip()
            create_accounts_batch(
                n,
                out_json=args.out,
                out_txt=txt_path,
                workers=w,
                custom_nick=custom,
                fast=turbo,
                quiet=False,
            )
        elif ch == "3":
            uid = input("Guest UID: ").strip()
            pw = getpass.getpass("Guest Password: ").strip()
            new_nick = input("Nickname to check/apply: ").strip()
            if uid and pw and new_nick:
                oauth = guest_oauth_grant(uid, pw)
                sess = major_login(oauth["access_token"], oauth["open_id"])
                ok_chk, st_chk = check_dirty_words(sess["server_url"], sess["jwt_token"], new_nick)
                print(f"/CheckDirtyWords: ok={ok_chk} (HTTP {st_chk})")
                if input("Apply /MajorModifyNickname now? [y/N]: ").strip().lower() == "y":
                    ok, st, raw = modify_nickname(sess["server_url"], sess["jwt_token"], new_nick)
                    print(f"/MajorModifyNickname: ok={ok} (HTTP {st}) {raw[:120]!r}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
