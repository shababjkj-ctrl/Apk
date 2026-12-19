#!/usr/bin/env python3
"""
FTC GLORY V5 — Standalone UID & Password -> MajorLogin & GetLoginData
Extracted from br_engine.py & thunderFF_pb2.py schema.

Dependencies:
    pip install requests pycryptodome

Usage:
    python3 uid_major_getlogin.py <uid> <password> [region] [--save output.json]
"""
import argparse
import json
import random
import sys
import time
import uuid
from datetime import datetime
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import urlparse

import requests
from Crypto.Cipher import AES
from Crypto.Util.Padding import pad

try:
    import urllib3
    urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)
except Exception:
    pass

# ==================== CONSTANTS ====================
HEX_KEY = "2ee44819e9b4598845141067b281621874d0d5d7af9d8f7e00c1e54715b7d1e3"
AES_KEY = b"4>!?DMF*4U+:T$.4"
AES_IV = b"tru1*eN!tIC.b}j~"
DEFAULT_VERCFG_SIGN = "1.d730388340c30660"

BASE_HEADERS = {
    "User-Agent": "UnityPlayer/2018.4.12f1 (UnityWebRequest/1.0, libcurl/8.5.0-DEV)",
    "Accept": "*/*",
    "Accept-Encoding": "deflate, gzip",
    "Content-Type": "application/x-www-form-urlencoded",
    "X-Unity-Version": "2018.4.12f1",
    "X-GA-SV": "1791861029",
    "X-GA": "v1 1",
    "ReleaseVersion": "OB56",
}

REGION_LANG: Dict[str, str] = {
    "ME": "ar", "IND": "hi", "ID": "id", "VN": "vi", "TH": "th",
    "BD": "bn", "PK": "ur", "TW": "zh", "RU": "ru", "CIS": "ru",
    "SAC": "es", "BR": "pt", "NA": "es", "SG": "en", "US": "es",
    "EU": "de", "EUROPE": "de", "LK": "en",
}

REGIONAL_IPS: Dict[str, List[str]] = {
    "BD": ["103.145.210.140", "103.191.178.178", "103.191.179.228", "103.205.180.12"],
    "IND": ["103.212.144.10", "49.36.128.45", "106.51.72.18", "117.211.89.20"],
    "ME": ["178.130.120.15", "82.167.12.33", "212.100.220.14"],
    "SG": ["103.252.112.5", "118.189.15.22", "165.225.112.44"],
    "ID": ["103.10.66.12", "180.252.88.19", "114.124.200.55"],
    "PK": ["110.37.224.15", "182.185.120.25", "39.42.110.18"],
    "VN": ["113.161.72.18", "14.161.24.55", "171.244.18.90"],
    "TH": ["110.168.42.19", "171.96.178.44", "58.11.45.80"],
    "TW": ["114.32.45.18", "61.220.112.40"],
    "LK": ["112.134.88.15", "124.43.12.77"],
    "BR": ["177.67.80.12", "187.115.44.90", "200.147.67.142"],
    "NA": ["172.56.21.44", "104.192.80.15", "74.125.140.22"],
    "US": ["172.56.21.44", "104.192.80.15", "74.125.140.22"],
    "SAC": ["181.46.120.15", "190.192.88.40", "200.75.112.18"],
    "EUROPE": ["185.60.112.15", "88.198.24.110", "195.82.146.22"],
    "CIS": ["95.165.40.18", "178.176.72.44"],
    "RU": ["95.165.40.18", "178.176.72.44"],
}

REGIONAL_AREAS: Dict[str, List[Tuple[str, str]]] = {
    "BD": [("Dhaka", "A"), ("Chittagong", "B"), ("Rajshahi", "C"), ("Sylhet", "E"), ("Khulna", "D")],
    "IND": [("Mumbai", "A"), ("Delhi", "B"), ("Bangalore", "C"), ("Kolkata", "D")],
    "ME": [("Riyadh", "A"), ("Dubai", "B"), ("Jeddah", "C"), ("Cairo", "D")],
    "SG": [("Singapore", "A")],
    "ID": [("Jakarta", "A"), ("Surabaya", "B"), ("Bandung", "C")],
    "PK": [("Karachi", "A"), ("Lahore", "B"), ("Islamabad", "C")],
    "VN": [("Hanoi", "A"), ("Ho Chi Minh", "B")],
    "TH": [("Bangkok", "A"), ("Chiang Mai", "B")],
    "TW": [("Taipei", "A")],
    "LK": [("Colombo", "A")],
    "BR": [("Sao Paulo", "SP"), ("Rio de Janeiro", "RJ")],
    "NA": [("New York", "NY"), ("Dallas", "TX")],
    "US": [("New York", "NY"), ("Dallas", "TX")],
    "SAC": [("Buenos Aires", "BA"), ("Santiago", "RM")],
    "EUROPE": [("Frankfurt", "HE"), ("Amsterdam", "NH")],
    "CIS": [("Moscow", "MOW")],
    "RU": [("Moscow", "MOW")],
}

OB56_102 = bytes.fromhex("4a521717585a5f0848530e170e58110d173a5d0508545c730914076a1507525b436b5a0162")
OB56_108 = bytes.fromhex(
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

REAL_CLIENT_PROFILE: Dict[int, Any] = {
    8: "Android OS 14 / API-34 (UP1A.231005.007/E135FXXSEEZE2)",
    9: "Handheld",
    12: 1672,
    13: 750,
    14: "338",
    15: "ARMv7 VFPv3 NEON | 2002 | 8",
    16: 3702,
    17: "Mali-G52",
    18: "OpenGL ES 3.2 v1.r38p1-01bet0-mbs2v41_0.6d20ec041e51b2f2d25dfc265586ebe8",
    24: "Handheld",
    25: "samsung SM-E135F",
    57: "7428b253defc164018c604a1ebbfebdf",
    60: 52037,
    61: 5355,
    62: 3723,
    63: 3,
    64: 5483,
    65: 52037,
    66: 5483,
    67: 52037,
    74: "/data/app/~~yACsV8QOk9OexgajWQP30A==/com.dts.freefireth-Bi_wPVrrhYM2nYncc29q7Q==/lib/arm",
    77: "7428b253defc164018c604a1ebbfebdf|/data/app/~~yACsV8QOk9OexgajWQP30A==/com.dts.freefireth-Bi_wPVrrhYM2nYncc29q7Q==/base.apk",
    90: "Khulna",
    91: "D",
    94: "KqsHT3Yeqo3RLRl8efNiL3aL/1SHwlSrtK0DwNAqdkNBQz70TeVy+icaIwuR3UK4b65Uf3IG5xBFEv0uu+jQZI+rOYCmNCsXjJT4QcZaYgoaaUGG",
    96: '{"cur_rate":null,"support_etc2":false}',
    104: 53792,
    105: 1,
    106: "https://dl-bs.ggpolarbear.com/live/ABHotUpdates/|https://core-bs.ggpolarbear.com/live/ABHotUpdates/|6b2078db9d22dd98f8e9386a39af8462",
    107: DEFAULT_VERCFG_SIGN,
}


# ==================== PROTOBUF & CRYPTO HELPERS ====================
def encode_varint(n: int) -> bytes:
    if n < 0:
        return b""
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            b |= 0x80
        out.append(b)
        if not n:
            break
    return bytes(out)


def pb_encode_ordered(fields: Dict[int, Any]) -> bytes:
    buf = bytearray()
    for num in sorted(int(k) for k in fields.keys()):
        val = fields[num] if num in fields else fields.get(str(num))
        if val is None:
            continue
        if isinstance(val, bool):
            val = int(val)
        if isinstance(val, int):
            buf.extend(encode_varint((num << 3) | 0))
            buf.extend(encode_varint(val))
        elif isinstance(val, (bytes, bytearray)):
            raw = bytes(val)
            buf.extend(encode_varint((num << 3) | 2))
            buf.extend(encode_varint(len(raw)))
            buf.extend(raw)
        else:
            enc = str(val).encode("utf-8")
            buf.extend(encode_varint((num << 3) | 2))
            buf.extend(encode_varint(len(enc)))
            buf.extend(enc)
    return bytes(buf)


def decode_raw_proto_fields(data: bytes) -> Dict[int, List[Tuple[int, Any]]]:
    """Low-level wire parser preserving raw bytes & varints cleanly without .proto files."""
    out: Dict[int, List[Tuple[int, Any]]] = {}
    off = 0
    n = len(data)
    while off < n:
        header = 0
        shift = 0
        while off < n:
            b = data[off]
            off += 1
            header |= (b & 0x7F) << shift
            if not (b & 0x80):
                break
            shift += 7
            if shift > 28:
                return out
        if header == 0:
            break
        fn = header >> 3
        wt = header & 7
        if fn == 0:
            break
        if wt == 0:
            v = 0
            shift = 0
            while off < n:
                b = data[off]
                off += 1
                v |= (b & 0x7F) << shift
                if not (b & 0x80):
                    break
                shift += 7
                if shift > 63:
                    return out
            out.setdefault(fn, []).append((wt, v))
        elif wt == 2:
            length = 0
            shift = 0
            while off < n:
                b = data[off]
                off += 1
                length |= (b & 0x7F) << shift
                if not (b & 0x80):
                    break
                shift += 7
                if shift > 28:
                    return out
            if length < 0 or length > n - off:
                break
            val = data[off : off + length]
            off += length
            out.setdefault(fn, []).append((wt, val))
        elif wt == 5:
            if off + 4 > n:
                break
            off += 4
        elif wt == 1:
            if off + 8 > n:
                break
            off += 8
        else:
            break
    return out


def encrypt_api_bytes(plain_bytes: bytes) -> bytes:
    return AES.new(AES_KEY, AES.MODE_CBC, AES_IV).encrypt(pad(plain_bytes, AES.block_size))


def canonical_region(region: Optional[str]) -> str:
    r = str(region or "BD").strip().upper()
    return "EUROPE" if r == "EU" else (r or "BD")


def normalize_server_url(url: str, region: str = "BD") -> str:
    r = canonical_region(region)
    u = str(url or "").strip().rstrip("/")
    if r == "IND":
        if not u or "client.ind.freefiremobile.com" in u or "ppmainecoonghj.com" in u:
            return "https://clientbp.freefireind.in"
    elif r in ("BR", "US", "NA", "SAC"):
        if not u or "ppmainecoonghj.com" in u:
            return "https://client.us.freefiremobile.com"
    if u:
        return u
    if r == "IND":
        return "https://clientbp.freefireind.in"
    if r in ("BR", "US", "NA", "SAC"):
        return "https://client.us.freefiremobile.com"
    return "https://clientbp.ppmainecoonghj.com"


# ==================== STEP 1: UID + PASSWORD -> ACCESS TOKEN ====================
def get_access_token(uid: str, password: str, timeout: int = 15) -> Dict[str, Any]:
    url = "https://100067.connect.garena.com/oauth/guest/token/grant"
    hdrs = {
        "Host": "100067.connect.garena.com",
        "User-Agent": "Dalvik/2.1.0 (Linux; U; Android 12; SM-G998B Build/SP1A.210812.016)",
        "Content-Type": "application/x-www-form-urlencoded",
        "Accept-Encoding": "gzip, deflate, br",
        "Connection": "close",
    }
    data = {
        "uid": str(uid).strip(),
        "password": str(password).strip(),
        "response_type": "token",
        "client_type": "2",
        "client_secret": HEX_KEY,
        "client_id": "100067",
    }
    ban_codes = {1013, 1014, 1015, 10013, 10014, 10015, 4026531857}
    for attempt in range(4):
        resp = requests.post(url, headers=hdrs, data=data, timeout=timeout, verify=False)
        if resp.status_code == 403:
            raise RuntimeError(f"UID {uid} returned HTTP 403 (banned/blocked)")
        if resp.status_code == 200:
            j = resp.json()
            if j.get("open_id") and j.get("access_token"):
                return {
                    "open_id": str(j["open_id"]),
                    "access_token": str(j["access_token"]),
                    "platform": str(j.get("platform", 4)),
                    "raw": j,
                }
            ec = j.get("error_code") or j.get("code") or j.get("errno")
            em = str(j.get("error_message") or j.get("msg") or j.get("error") or "")
            if ec in ban_codes or any(w in em.lower() for w in ("ban", "suspend", "frozen")):
                raise RuntimeError(f"Account banned/suspended: {j}")
            raise RuntimeError(f"Token grant failed: {j}")
        if resp.status_code == 429:
            time.sleep(1.5 * (attempt + 1))
            continue
        time.sleep(0.4)
    raise RuntimeError(f"Token grant HTTP {resp.status_code}: {resp.text[:200]}")


# ==================== STEP 2: VERSION CONFIG & PAYLOAD BUILDER ====================
def fetch_version_config(region: str = "BD", timeout: int = 10) -> Dict[str, str]:
    reg = canonical_region(region)
    lang = REGION_LANG.get(reg, "en")
    app_ver = "1.135.1"
    url = (
        f"https://version.ggwhitehawk.com/live/ver.php"
        f"?version={app_ver}&lang={lang}&device=android&channel=android"
        f"&appstore=googleplay&region={reg}&whitelist_version=1.3.0&whitelist_sp_version=1.0.0"
    )
    try:
        r = requests.get(url, timeout=timeout, verify=False)
        r.raise_for_status()
        d = r.json()
        return {
            "release_version": d.get("latest_release_version") or "OB56",
            "remote_version": d.get("remote_version") or "1.135.4",
            "login_url": d.get("server_url") or "https://loginbp.ppmainecoonghj.com/",
        }
    except Exception:
        return {
            "release_version": "OB56",
            "remote_version": "1.135.4",
            "login_url": "https://loginbp.ppmainecoonghj.com/",
        }


def build_login_payloads(
    access_token: str,
    open_id: str,
    platform: str = "4",
    region: str = "BD",
    client_version: str = "1.135.3",
    client_version_code: str = "2019121489",
) -> Tuple[bytes, bytes]:
    reg = canonical_region(region)
    lang_code = REGION_LANG.get(reg, "en")
    plat_str = str(platform)
    plat_int = int(plat_str) if plat_str.isdigit() else 4
    dev_id = f"Google|{uuid.uuid4()}"
    area_pool = REGIONAL_AREAS.get(reg, REGIONAL_AREAS["BD"])
    city_name, state_code = area_pool[abs(hash(dev_id)) % len(area_pool)]
    ip_addr = random.choice(REGIONAL_IPS.get(reg, REGIONAL_IPS["BD"]))

    fields = dict(REAL_CLIENT_PROFILE)
    fields.update({
        3: str(datetime.now())[:-7],
        4: "free fire",
        5: 1 if plat_str in ("1", "4") else plat_int,
        7: client_version,
        11: "CarrierDataNetwork",
        19: dev_id,
        20: ip_addr,
        21: lang_code,
        22: str(open_id),
        23: plat_str,
        26: reg,
        29: str(access_token),
        30: 1,
        42: "Cellular",
        73: 1,
        74: "/data/app/com.dts.freefireth-luEmAzOfnaLrcevaINXDzw==/lib/arm64",
        76: 1,
        77: "2005116b63d621a3d42d55a46afff998|/data/app/com.dts.freefireth-luEmAzOfnaLrcevaINXDzw==/base.apk",
        78: 3,
        79: 2,
        81: "64",
        83: client_version_code,
        85: 3,
        86: "OpenGLES2",
        87: 8191,
        88: plat_int,
        90: city_name,
        91: state_code,
        92: random.randint(8000, 18000),
        93: "android",
        95: 111107,
        97: 1,
        98: 1,
        99: plat_str,
        100: plat_str,
        102: OB56_102,
        103: 1,
        106: "https://dl-bs.ggpolarbear.com/live/ABHotUpdates/|https://core-bs.ggpolarbear.com/live/ABHotUpdates/|6a424c8e961f5b2ca2bb70259b5a2685",
        107: DEFAULT_VERCFG_SIGN,
        108: OB56_108,
    })
    if reg == "IND":
        fields.update({
            57: "dd9d4c174e0472d34b7fd34bd5924bc9",
            73: 3,
            74: "/data/app/~~OlJmIW-Yzl-44x2WnJP4Nw==/com.garena.game.ffi-_eDk_pQQMiFk1YUeqwJBvQ==/lib/arm64",
            76: 3,
            77: "dd9d4c174e0472d34b7fd34bd5924bc9|/data/app/~~OlJmIW-Yzl-44x2WnJP4Nw==/com.garena.game.ffi-_eDk_pQQMiFk1YUeqwJBvQ==/base.apk",
            106: "https://dl-tata.freefireind.in/live/ABHotUpdates/|https://core-tata.freefireind.in/live/ABHotUpdates/|dff941d41e6e3a9e76f05ed71fdc8d87",
        })

    gl_fields = dict(fields)
    gl_fields[99] = "0"
    gl_fields[103] = 1

    enc_major_login = encrypt_api_bytes(pb_encode_ordered(fields))
    enc_get_login = encrypt_api_bytes(pb_encode_ordered(gl_fields))
    return enc_major_login, enc_get_login


# ==================== STEP 3: MAJOR LOGIN ====================
def _parse_major_login_res(raw: bytes) -> Optional[Dict[str, Any]]:
    f = decode_raw_proto_fields(raw)
    if 1 not in f or 8 not in f:
        return None
    try:
        token = f[8][0][1].decode("utf-8")
        region = f[2][0][1].decode("utf-8") if 2 in f else ""
        url = f[10][0][1].decode("utf-8") if 10 in f else ""
    except UnicodeDecodeError:
        return None
    if not token or not region:
        return None
    aes_ak = f[22][0][1] if 22 in f else b""
    iv_i = f[23][0][1] if 23 in f else b""
    return {
        "account_id": int(f[1][0][1]),
        "region": region,
        "token": token,
        "url": url,
        "server_time": int(f[21][0][1]) if 21 in f else int(time.time()),
        "aes_ak_hex": aes_ak.hex() if isinstance(aes_ak, bytes) else "",
        "iv_i_hex": iv_i.hex() if isinstance(iv_i, bytes) else "",
    }


def send_major_login(
    enc_major_payload: bytes,
    login_url: str = "https://loginbp.ppmainecoonghj.com/",
    release_version: str = "OB56",
    timeout: int = 15,
) -> Dict[str, Any]:
    url = f"{login_url.rstrip('/')}/MajorLogin"
    host = urlparse(url).hostname or "loginbp.ppmainecoonghj.com"
    hdrs = dict(BASE_HEADERS)
    hdrs.update({
        "Host": host,
        "ReleaseVersion": release_version,
        "X-GA-SV": str(int(time.time())),
    })
    resp = requests.post(url, headers=hdrs, data=enc_major_payload, timeout=timeout, verify=False)
    if resp.status_code != 200:
        raise RuntimeError(f"MajorLogin HTTP {resp.status_code}: {resp.text[:200]}")

    raw = resp.content
    low = raw.decode("latin1", errors="ignore").lower()
    if any(w in low for w in ("protection bypass", "suspended", "account banned", "frozen")):
        raise RuntimeError("MajorLogin response indicates account is banned/suspended")

    for off in [0, 64] + list(range(128)):
        if off >= len(raw):
            continue
        parsed = _parse_major_login_res(raw[off:])
        if parsed:
            parsed["offset"] = off
            parsed["raw_hex"] = raw.hex()
            return parsed

    raise RuntimeError(f"Could not decode MajorLoginRes (len={len(raw)})")


# ==================== STEP 4: GET LOGIN DATA ====================
def _parse_get_login_data_res(raw: bytes) -> Optional[Dict[str, Any]]:
    f = decode_raw_proto_fields(raw)
    if len(f) < 3:
        return None
    def _str(fid: int, default: str = "") -> str:
        if fid in f and f[fid][0][0] == 2:
            try:
                return f[fid][0][1].decode("utf-8", errors="ignore")
            except Exception:
                return default
        return default

    def _int(fid: int, default: int = 0) -> int:
        if fid in f and f[fid][0][0] == 0:
            return int(f[fid][0][1])
        return default

    func_addrs = _str(14)
    info_addrs = _str(32)
    nick = _str(4)
    if not (func_addrs or info_addrs or nick):
        return None

    readable_fields: Dict[str, Any] = {}
    for fid, entries in f.items():
        wt, val = entries[0]
        if wt == 0:
            readable_fields[str(fid)] = val
        elif wt == 2:
            try:
                readable_fields[str(fid)] = val.decode("utf-8")
            except UnicodeDecodeError:
                readable_fields[str(fid)] = val.hex()

    return {
        "nickname": nick,
        "region": _str(3),
        "level": _int(6, 1),
        "exp": _int(7, 0),
        "likes": _int(8, 0),
        "functional_addrs": func_addrs,
        "informational_addrs": info_addrs,
        "fields": readable_fields,
    }


def send_get_login_data(
    enc_getlogin_payload: bytes,
    server_url: str,
    jwt_token: str,
    release_version: str = "OB56",
    timeout: int = 15,
) -> Dict[str, Any]:
    url = f"{server_url.rstrip('/')}/GetLoginData"
    host = urlparse(url).hostname or "clientbp.ppmainecoonghj.com"
    hdrs = dict(BASE_HEADERS)
    hdrs.update({
        "Host": host,
        "ReleaseVersion": release_version,
        "X-GA-SV": str(int(time.time())),
        "Authorization": f"Bearer {jwt_token}",
    })
    resp = requests.post(url, headers=hdrs, data=enc_getlogin_payload, timeout=timeout, verify=False)
    if resp.status_code != 200:
        raise RuntimeError(f"GetLoginData HTTP {resp.status_code}: {resp.text[:200]}")

    raw = resp.content
    for off in [0, 64, 48, 32, 80, 16, 128, 8, 96] + list(range(128)):
        if off >= len(raw):
            continue
        parsed = _parse_get_login_data_res(raw[off:])
        if parsed:
            parsed["offset"] = off
            parsed["raw_hex"] = raw.hex()
            return parsed

    raise RuntimeError(f"Could not decode GetLoginDataRes (len={len(raw)})")


# ==================== COMBINED FLOW: UID + PASS -> MAJORLOGIN + GETLOGINDATA ====================
def uid_password_to_major_and_getlogin(uid: str, password: str, region: str = "BD") -> Dict[str, Any]:
    reg = canonical_region(region)
    ver = fetch_version_config(reg)
    rel = ver["release_version"] or "OB56"

    oauth = get_access_token(uid, password)
    enc_ml, enc_gl = build_login_payloads(
        access_token=oauth["access_token"],
        open_id=oauth["open_id"],
        platform=oauth["platform"],
        region=reg,
    )

    major = send_major_login(enc_ml, login_url=ver["login_url"], release_version=rel)
    eff_region = major.get("region") or reg
    eff_server_url = normalize_server_url(major.get("url", ""), eff_region)

    get_login = send_get_login_data(
        enc_getlogin_payload=enc_gl,
        server_url=eff_server_url,
        jwt_token=major["token"],
        release_version=rel,
    )

    return {
        "ok": True,
        "uid": str(uid),
        "password": str(password),
        "open_id": oauth["open_id"],
        "access_token": oauth["access_token"],
        "platform": oauth["platform"],
        "major_login_payload_hex": enc_ml.hex(),
        "get_login_payload_hex": enc_gl.hex(),
        "major_login": major,
        "get_login": get_login,
    }


def main():
    parser = argparse.ArgumentParser(
        description="FTC Standalone UID/Password -> MajorLogin & GetLoginData"
    )
    parser.add_argument("uid", nargs="?", help="Guest Account UID")
    parser.add_argument("password", nargs="?", help="Guest Account Password")
    parser.add_argument("region", nargs="?", default="BD", help="Region (BD, IND, ID, SG, BR, etc.)")
    parser.add_argument("--save", help="Optional JSON file path to save output")
    args = parser.parse_args()

    uid = args.uid or input("Enter UID: ").strip()
    password = args.password or input("Enter Password: ").strip()
    region = args.region or "BD"

    result = uid_password_to_major_and_getlogin(uid, password, region=region)
    output = json.dumps(result, indent=2, ensure_ascii=False)
    print(output)

    if args.save:
        with open(args.save, "w", encoding="utf-8") as f:
            f.write(output + "\n")
        print(f"\n[SAVED] Output written to {args.save}")


if __name__ == "__main__":
    main()
