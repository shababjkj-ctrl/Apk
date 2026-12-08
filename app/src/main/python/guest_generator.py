# -*- coding: utf-8 -*-
"""
╔══════════════════════════════════════════════════════════════════╗
║         FTC BR RANK GLORY — Guest Account Generator v2.1         ║
║         Merged Logic: Full Active/Non-Active Flow                ║
║         Working Garena/Datadome Flow Integrated from fix(1).py   ║
╚══════════════════════════════════════════════════════════════════╝
"""

import hmac
import hashlib
import re
import requests
import string
import random
import json
import time
import os
import sys
import uuid
import struct
import gzip
import codecs
import threading
import subprocess
import shutil
import urllib.parse
from datetime import datetime, timezone
from concurrent.futures import ThreadPoolExecutor, as_completed
from typing import Dict, Optional, List, Any, Tuple
import socket

# =============================================================================
# DEPENDENCY INSTALLER
# =============================================================================
def install_deps():
    deps = [('requests', 'requests'), ('Crypto', 'pycryptodome'), ('urllib3', 'urllib3')]
    for mod, pip_name in deps:
        try:
            __import__(mod.replace('-', '_'))
        except ImportError:
            try:
                print(f"[*] Installing {pip_name}...")
                subprocess.run([sys.executable, '-m', 'pip', 'install', pip_name, '-q'],
                               stdout=subprocess.PIPE)
            except Exception:
                pass

install_deps()

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

import urllib3
from Crypto.Cipher import AES
from Crypto.Util.Padding import pad, unpad

urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)
try:
    import urllib3.util.connection as _u3_conn
    _u3_conn.allowed_gai_family = lambda: socket.AF_INET
except Exception:
    pass

# =============================================================================
# AESTHETIC VISUAL
# =============================================================================
class C:
    RESET = "\033[0m"; BOLD = "\033[1m"
    RED   = "\033[38;2;255;50;50m"
    GOLD  = "\033[38;2;255;215;0m"
    TEXT  = "\033[38;2;240;240;240m"
    DIM   = "\033[38;2;120;120;120m"

BOX_TOP = "╭═━─⌁─« ☸ »──────────༺ 𝙵𝚃𝙲 𝙶𝚄𝙴𝚂𝚃 ༻──────────« ☸ »─⌁─━═╮"
BOX_DIV = "├═━─────────────────────────⌁ ❖ ⌁─────────────────────────━═┤"
BOX_BOT = "╰═━─⌁───────────────────────────────────────────────⌁─━═╯"

def _strip_len(s):
    return len(re.sub(r'\x1b\[[0-9;]*m', '', s))

def center_text(text):
    term_width = shutil.get_terminal_size().columns
    clean_len = _strip_len(text)
    if clean_len >= term_width:
        return text
    p = (term_width - clean_len) // 2
    return " " * p + text

def print_centered(text):
    print(center_text(text))

def show_banner():
    os.system('cls' if os.name == 'nt' else 'clear')
    lines = [
        " ███████╗████████╗ ██████╗    ██████╗ ██████╗      ██████╗ ██╗      ██████╗ ██████╗ ██╗   ██╗",
        " ██╔════╝╚══██╔══╝██╔════╝    ██╔══██╗██╔══██╗    ██╔════╝ ██║     ██╔═══██╗██╔══██╗╚██╗ ██╔╝",
        " █████╗     ██║   ██║         ██████╔╝██████╔╝    ██║  ███╗██║     ██║   ██║██████╔╝ ╚████╔╝ ",
        " ██╔══╝     ██║   ██║         ██╔══██╗██╔══██╗    ██║   ██║██║     ██║   ██║██╔══██╗  ╚██╔╝  ",
        " ██║        ██║   ╚██████╗    ██████╔╝██║  ██║    ╚██████╔╝███████╗╚██████╔╝██║  ██║   ██║   ",
        " ╚═╝        ╚═╝    ╚═════╝    ╚═════╝ ╚═╝  ╚═╝     ╚═════╝ ╚══════╝ ╚═════╝ ╚═╝  ╚═╝   ╚═╝  ",
    ]
    print()
    for line in lines:
        print_centered(f"{C.RED}{C.BOLD}{line}{C.RESET}")
        time.sleep(0.04)
    print_centered(f"{C.GOLD}{'─' * 70}{C.RESET}")
    print_centered(f"{C.RED}{C.BOLD}✦ FTC BR RANK GLORY — GUEST GENERATOR v2.1 ✦{C.RESET}")
    print_centered(f"{C.GOLD}Full Active/Non-Active Flow | Working Datadome/Garena Engine{C.RESET}")
    print_centered(f"{C.GOLD}{'─' * 70}{C.RESET}\n")

def log_info(msg):  print_centered(f"{C.RED}◈ {C.TEXT}{msg}{C.RESET}")
def log_step(msg):  print_centered(f"{C.GOLD}⬡ {C.TEXT}{msg}{C.RESET}")
def log_ok(msg):    print_centered(f"{C.RED}✔ {C.TEXT}{msg}{C.RESET}")
def log_err(msg):   print_centered(f"{C.GOLD}✖ {C.TEXT}{msg}{C.RESET}")
def log_warn(msg):  print_centered(f"{C.RED}⚠ {C.TEXT}{msg}{C.RESET}")

# =============================================================================
# SMART PROXY MANAGER
# =============================================================================
class ProxyManager:
    def __init__(self, auto_start: bool = False):
        self.alive_proxies: List[str] = []
        self.current_index = 0
        self.lock = threading.Lock()
        self._fetch_thread: Optional[threading.Thread] = None
        if auto_start:
            self.refresh_async()

    def _fetch_and_check(self):
        log_info("Fetching fresh proxies from internet...")
        sources = [
            "https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/http.txt",
            "https://api.proxyscrape.com/v2/?request=displayproxies&protocol=http&timeout=5000&country=all&ssl=all&anonymity=all",
            "https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/http.txt",
        ]
        raw: List[str] = []
        for url in sources:
            try:
                res = requests.get(url, timeout=5)
                if res.status_code == 200:
                    for line in res.text.strip().split('\n'):
                        ip_port = line.strip()
                        if ":" in ip_port:
                            raw.append(f"http://{ip_port}")
            except Exception:
                pass

        raw = list(dict.fromkeys(raw))
        random.shuffle(raw)
        test_pool = raw[:150]
        log_info(f"Testing {len(test_pool)} proxies for aliveness...")

        def _check(proxy_url: str):
            try:
                requests.get("http://httpbin.org/ip",
                             proxies={"http": proxy_url, "https": proxy_url},
                             timeout=3)
                return proxy_url
            except Exception:
                return None

        alive: List[str] = []
        with ThreadPoolExecutor(max_workers=50) as ex:
            for result in ex.map(_check, test_pool):
                if result:
                    alive.append(result)

        with self.lock:
            self.alive_proxies = alive
            self.current_index = 0

        if alive:
            log_ok(f"Loaded {len(alive)} ALIVE proxies!")
        else:
            log_warn("No alive proxies — will use direct IP.")

    def get_proxy(self) -> Optional[Dict[str, str]]:
        with self.lock:
            if not self.alive_proxies:
                return None
            p = self.alive_proxies[self.current_index]
            self.current_index = (self.current_index + 1) % len(self.alive_proxies)
            return {"http": p, "https": p}

    def refresh_async(self):
        if self._fetch_thread and self._fetch_thread.is_alive():
            return
        self._fetch_thread = threading.Thread(target=self._fetch_and_check, daemon=True)
        self._fetch_thread.start()


# =============================================================================
# CONFIG
# =============================================================================
CURRENT_DIR   = os.path.dirname(os.path.abspath(__file__))
DATA_DIR      = os.environ.get("FTC_DATA_DIR") or CURRENT_DIR
ACCOUNTS_FILE = os.path.join(DATA_DIR, "accounts.json")
DEVICES_FILE  = os.path.join(DATA_DIR, "devices.json")

class Config:
    ACCOUNTS_FILE  = ACCOUNTS_FILE
    API_SECRET_KEY = "2ee44819e9b4598845141067b281621874d0d5d7af9d8f7e00c1e54715b7d1e3"

    AES_KEY = bytes([89, 103, 38, 116, 99, 37, 68, 69, 117, 104, 54, 37, 90, 99, 94, 56])
    AES_IV  = bytes([54, 111, 121, 90, 68, 114, 50, 50, 69, 51, 121, 99, 104, 106, 77, 37])

    APP_ID            = 100067
    RELEASE_VER       = "OB55"
    GAME_VERSION      = "1.132.6"
    GAME_VERSION_CODE = "2019121229"
    GA_SV             = "1794926872"
    UNITY_VERSION     = "2022.3.47f1"
    GARENA_USER_AGENT = "GarenaMSDK/4.0.41(SM-S908E ;Android 9;en;US;app 1.123.1 2019120270;)"

    # Working OB55 FIELD_22 from fix (1).py
    FIELD_22_HEX = (
        "474752450101010067020000a6a42db7bc5516876af3d1ba4adc337bac558af092eb3757d59d65c9323bba42"
        "c6593a48b74f33b2b5b3dc45cbd7ac02040db58f394045be4835213e12c35e5566445a5224f39d205fcf9"
        "1c0e6bec797e7b3968ac00e90d7500b5865828a9d6f2091c3070f5319a130748e407ed57e6638974670ac"
        "045631b3d08c310cf1256cebcf1aed2d97d177534603d1c95d9c5d698340e797e72aa7ecc67a33122e48"
        "b0dfda050a1649586aca5e979be1fd9d99f48cd8cf59630e0ff60f67d4ed2ec4e5e7475970449a6c0632"
        "9009ee0ce2567892587675781a31e4bb2774403b2f78e9811df2cb397fa602572266747704c625807791"
        "0902eb7420bcb4ab743d1610cddba9019e7867aaad3aa7ba9b04968064a409b66733f9f78c566a25ff4"
        "78cba37a2ffe23203d4b05bceef826f174b0be7912d19432cc759325251fa094d70693fb672d6f9e7992"
        "84081b3adb541dd8f27ef80dcf1e7f0ff30f2fd976659457ce41e175a2d6301b777981ccc16b9a8247a"
        "baab8de0867836c27de0146fe4d0e1fd39b86ba51f0b58601cfcbd7f6f3451fe4184b26ed44ac2f6f7bb"
        "4ce5d9a80f88c2cbfe7553e5ab97c8b028ae16b4f70f037753b8c229a6e5e9038fcbb9b4c2abb954894f"
        "8f2faf177bfdaab3b0ed537156633621d16b62d58ba4ebe518997c33e2304976ba6af9df7e7e34302c79"
        "10ae559c7e3d20a30d71c14f85c0e86f26291bbf18c2d9dfe9a908592eea4523e6c1e5d9bb5abfbebfccd"
        "5c4e136f9be777723e932b06c029df5125191000c90fde62a8e5f8fceb28648f0c69ec3037d09302b2a"
        "de908a20dbd42761ca449b2743fc362649e16235769d9fbd7f87cd64972b58d69c0441abb5d22ddc6ed05"
        "9f7ac1bdbfaef8c60e64631809c5e08c7cb4074c8ce6170d94b411604986be4ae163a"
    )

    REGION_LANG = {
        "BD": "bn", "IND": "hi", "PK": "ur", "SG": "en", "ID": "id",
        "ME": "ar", "CIS": "ru", "TH": "th", "EU": "en", "US": "en",
        "SAC": "es", "LK": "en", "VN": "vi", "BR": "pt", "NA": "en",
    }

    # Working endpoints from fix (1).py
    URL_GUEST_REGISTER = "https://100067.connect.garena.com/api/v2/oauth/guest:register"
    URL_TOKEN_GRANT    = "https://100067.connect.garena.com/api/v2/oauth/guest/token:grant"
    URL_MAJOR_LOGIN    = "https://loginbp.ppmainecoonghj.com/MajorLogin"
    URL_MAJOR_REGISTER = "https://loginbp.ppmainecoonghj.com/MajorRegister"

    REGION_LOGIN_URL = {
        "BD":  "https://loginbp.ppmainecoonghj.com",
        "IND": "https://loginbp.ggblueshark.com",
        "PK":  "https://loginbp.ggpolarbear.com",
        "SG":  "https://loginbp.ggblueshark.com",
        "ID":  "https://loginbp.ggpolarbear.com",
        "ME":  "https://loginbp.ggpolarbear.com",
        "CIS": "https://loginbp.ppmainecoonghj.com",
        "TH":  "https://loginbp.ppmainecoonghj.com",
    }

    BRAND           = "FTC"
    PASSWORD_PREFIX = "FTC"
    NICK_PREFIX     = "FTC"


FIELD_22 = bytes.fromhex(Config.FIELD_22_HEX)

KEYSTREAM = bytes([
    0x30, 0x30, 0x30, 0x32, 0x30, 0x31, 0x37, 0x30,
    0x30, 0x30, 0x30, 0x30, 0x32, 0x30, 0x31, 0x37,
    0x30, 0x30, 0x30, 0x30, 0x30, 0x32, 0x30, 0x31,
    0x37, 0x30, 0x30, 0x30, 0x30, 0x30, 0x32, 0x30,
])

REGIONAL_IPS = {
    "BD":  ["103.145.210.140", "103.191.178.178", "103.191.179.228", "103.205.180.12", "103.108.144.50"],
    "IND": ["103.212.144.10",  "49.36.128.45",   "106.51.72.18",   "117.211.89.20"],
    "ME":  ["178.130.120.15",  "82.167.12.33",   "212.100.220.14"],
    "SG":  ["103.252.112.5",   "118.189.15.22",  "165.225.112.44"],
    "ID":  ["103.10.66.12",    "180.252.88.19",  "114.124.200.55"],
    "PK":  ["110.37.224.15",   "182.185.120.25"],
}

REGIONAL_AREAS = {
    "BD":  [("Dhaka","A"), ("Chittagong","B"), ("Rajshahi","C"), ("Sylhet","E"), ("Khulna","D")],
    "IND": [("Mumbai","A"), ("Delhi","B"), ("Bangalore","C"), ("Kolkata","D")],
    "ME":  [("Riyadh","A"), ("Dubai","B"), ("Jeddah","C"), ("Cairo","D")],
    "SG":  [("Singapore","A")],
    "ID":  [("Jakarta","A"), ("Surabaya","B"), ("Bandung","C")],
    "PK":  [("Karachi","A"), ("Lahore","B"), ("Islamabad","C")],
}

DEVICES = [
    ("Asus ASUS_AI2501_B",  "Android OS 12 / API-31 (SP1A.210812.016.C2)", "Adreno (TM) 640", "OpenGL ES 3.2"),
    ("Redmi Note 12 Pro",   "Android OS 13 / API-33 (TP1A.220624.014)",    "Adreno (TM) 618", "OpenGL ES 3.2"),
    ("Samsung SM-M135F",    "Android OS 13 / API-33 (TP1A.220624.014)",    "Mali-G68",         "OpenGL ES 3.2"),
    ("Realme RMX3630",      "Android OS 12 / API-31 (SP1A.210812.016)",    "Adreno (TM) 610", "OpenGL ES 3.2"),
    ("Vivo V2149",          "Android OS 13 / API-33 (TP1A.220624.014)",    "Adreno (TM) 642L","OpenGL ES 3.2"),
    ("OnePlus CPH2411",     "Android OS 13 / API-33 (TP1A.220624.014)",    "Adreno (TM) 730", "OpenGL ES 3.2"),
    ("Poco M4 Pro 5G",      "Android OS 12 / API-31 (SP1A.210812.016)",    "Mali-G57 MC2",    "OpenGL ES 3.2"),
]

# =============================================================================
# DATADOME ENGINE  (from fix (1).py)
# =============================================================================
DATADOME_COOKIE = (
    "datadome=0TgYVopr1q2I7rZ~GdyOVhuiXeqIUgHZP_d4AJMgJReKDbPgb~"
    "sqqu8DJ21FLoV6dGaH5DzXfEwE9nlqa_q4SmJEVwVNPx0sp~yeNRlTyJYTbYow87bBfqxn3e~Qf1mF"
)
_DD_LOCK = threading.Lock()
_DD_INITIALIZED = False
_DD_REQ_COUNT = 0
DD_REFRESH_INTERVAL = 25


def fetch_datadome_cookie(force: bool = True) -> bool:
    """Fetch fresh DataDome SDK cookie (from fix (1).py)."""
    global DATADOME_COOKIE, _DD_INITIALIZED
    with _DD_LOCK:
        if not force and _DD_INITIALIZED:
            return True
        payload = {
            "cid": "r8MklXjdM4iDrouWrzdvCr0RxpuiQxl37cfUiRoLiwaJqQPjmalf7wgnzkYLbHA~nLtUJB4PwauRizIztlyqNJJfQ6BGdKlvqKDslrgFxPF3_MVkx659U5vdRR~TPgJK",
            "ddv": "1.13.9", "ddvc": "4.0.41",
            "ddk": "AE3F04AD3F0D3A462481A337485081",
            "request": "https://100067.connect.garena.com/api/v2/oauth/guest:register",
            "os": "Android", "osr": "9", "osn": "P", "osv": "28",
            "ua": "GarenaMSDK/4.0.41(SM-S908E ;Android 9;fr;FR;app 1.123.1 2019120270;)",
            "screen_x": "1600", "screen_y": "900", "screen_d": "240",
            "events": '[{"id":1,"message":"response validation","source":"sdk","date":1781377315862}]',
            "camera": '{"auth":"false","info":"{}"}',
            "mdl": "SM-S908E", "prd": "b0qxxx", "mnf": "samsung",
            "dev": "b0q", "hrd": "qcom",
            "fgp": "samsung/b0qxxx/b0q:9/TP1A.220624.014/S908EXXS2BWA2:user/release-keys",
            "tgs": "release-keys",
        }
        try:
            r = requests.post(
                "https://api-sdk.datadome.co/sdk/",
                data=payload,
                headers={
                    "Content-Type": "application/x-www-form-urlencoded",
                    "Accept-Encoding": "gzip",
                    "User-Agent": "okhttp/4.12.0",
                },
                timeout=3,
                verify=False,
            )
            if r.status_code == 200:
                j = r.json()
                cookie = j.get("cookie") or j.get("datadome") or j.get("dd_cookie")
                if cookie:
                    if not cookie.startswith("datadome="):
                        cookie = "datadome=" + cookie
                    DATADOME_COOKIE = cookie
                    _DD_INITIALIZED = True
                    return True
        except Exception:
            pass
        _DD_INITIALIZED = True
        return False


def _maybe_refresh_dd():
    global _DD_REQ_COUNT
    _DD_REQ_COUNT += 1
    if not _DD_INITIALIZED:
        fetch_datadome_cookie(force=False)
    elif _DD_REQ_COUNT % DD_REFRESH_INTERVAL == 0:
        fetch_datadome_cookie(force=True)


# =============================================================================
# RARITY & COUPLE LOGIC
# =============================================================================
ACCOUNT_RARITY_PATTERNS = {
    "REPEATED_DIGITS_4":        [r"(\d)\1{3,}", 3],
    "SEQUENTIAL_5":             [r"(1234567|23456789)", 4],
    "PALINDROME_6":             [r"^(\d)(\d)(\d)\3\2\1$", 5],
    "PALINDROME_4":             [r"^(\d)(\d)\2\1$", 3],
    "SPECIAL_HIGH":             [r"(69696969|0000007)", 4],
    "SPECIAL_MED":              [r"(100000|200000|666666|777777|888888|999999)", 2],
    "QUADRUPLE":                [r"(111111|222222|333333|444444|555555|666666|777777|888888|999999|000000)", 4],
    "MIRROR_HIGH":              [r"^(\d{2,3})\1$", 3],
}

def check_account_rarity(account_id: str):
    account_id = str(account_id)
    if not account_id or account_id == "N/A":
        return False, 0, []
    score = 0
    patterns = []
    for rtype, pdata in ACCOUNT_RARITY_PATTERNS.items():
        if re.search(pdata[0], account_id):
            score += pdata[1]
            patterns.append(rtype)
    digits = [int(d) for d in account_id if d.isdigit()]
    if len(digits) >= 4:
        if len(set(digits)) == 1:
            score += 5; patterns.append("UNIFORM_DIGITS")
        diffs = [digits[i+1] - digits[i] for i in range(len(digits)-1)]
        if len(set(diffs)) == 1:
            score += 4; patterns.append("ARITHMETIC_SEQ")
    if len(account_id) <= 8 and account_id.isdigit() and int(account_id) < 1_000_000:
        score += 3; patterns.append("LOW_ACCOUNT_ID")
    return (score >= 3), score, patterns

class CoupleTracker:
    def __init__(self):
        self._prefix1: Dict[str, List] = {}

    def check(self, acc: Dict) -> List:
        aid = str(acc.get("account_id", ""))
        if not aid:
            return []
        p1 = aid[:-1]
        found = []
        if p1 in self._prefix1:
            for old in self._prefix1[p1]:
                if old.get("account_id") != aid:
                    found.append({"type": "1-Digit Match", "account_1": old, "account_2": acc})
        self._prefix1.setdefault(p1, []).append(acc)
        return found


# =============================================================================
# PROTO HELPERS
# =============================================================================
def now_str() -> str:
    return datetime.now().strftime("%Y-%m-%d %H:%M:%S")

def _normalize_ftc_prefix(prefix: Optional[str]) -> str:
    clean = (prefix or "FTC").strip().rstrip("_")
    if not clean or clean.upper() == "JXE":
        return "FTC"
    return clean

def encode_varint(n: int) -> bytes:
    if n < 0:
        return b""
    res = bytearray()
    while True:
        towrite = n & 0x7F
        n >>= 7
        if n:
            res.append(towrite | 0x80)
        else:
            res.append(towrite)
            break
    return bytes(res)

def decode_varint(data: bytes, offset: int) -> Tuple[Optional[int], int]:
    result = 0; shift = 0
    while offset < len(data):
        b = data[offset]; offset += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            return result, offset
        shift += 7
        if shift > 64:
            return None, offset
    return None, offset

def decode_protobuf_dict(data: bytes) -> dict:
    result: Dict[str, Any] = {}
    offset = 0
    length_total = len(data)
    while offset < length_total:
        tag, offset = decode_varint(data, offset)
        if tag is None:
            break
        wire_type = tag & 0x07
        field_num = str(tag >> 3)
        if wire_type == 0:
            val, offset = decode_varint(data, offset)
            result[field_num] = {"type": "int", "data": val}
        elif wire_type == 2:
            length, offset = decode_varint(data, offset)
            if length is None or offset + length > length_total:
                break
            val_bytes = data[offset:offset + length]; offset += length
            try:
                result[field_num] = {"type": "str", "data": val_bytes.decode("utf-8")}
            except Exception:
                result[field_num] = {"type": "bytes", "data": val_bytes}
        elif wire_type == 1:
            if offset + 8 > length_total:
                break
            val = struct.unpack_from("<Q", data, offset)[0]
            offset += 8
            result[field_num] = {"type": "int", "data": val}
        elif wire_type == 5:
            if offset + 4 > length_total:
                break
            val = struct.unpack_from("<I", data, offset)[0]
            offset += 4
            result[field_num] = {"type": "int", "data": val}
        else:
            break
    return result

def create_proto(fields: Dict[Any, Any]) -> bytes:
    buf = bytearray()
    for fn in sorted(int(k) for k in fields.keys()):
        value = fields.get(fn, fields.get(str(fn)))
        if value is None:
            continue
        if isinstance(value, bool):
            buf.extend(encode_varint((fn << 3) | 0))
            buf.extend(encode_varint(int(value)))
        elif isinstance(value, int):
            buf.extend(encode_varint((fn << 3) | 0))
            buf.extend(encode_varint(value))
        elif isinstance(value, str):
            enc = value.encode("utf-8")
            buf.extend(encode_varint((fn << 3) | 2))
            buf.extend(encode_varint(len(enc)))
            buf.extend(enc)
        elif isinstance(value, (bytes, bytearray)):
            buf.extend(encode_varint((fn << 3) | 2))
            buf.extend(encode_varint(len(value)))
            buf.extend(value)
        elif isinstance(value, dict):
            sub = create_proto(value)
            buf.extend(encode_varint((fn << 3) | 2))
            buf.extend(encode_varint(len(sub)))
            buf.extend(sub)
    return bytes(buf)

def encode_open_id(open_id: str) -> bytes:
    encoded = "".join(chr(ord(c) ^ KEYSTREAM[i % len(KEYSTREAM)]) for i, c in enumerate(open_id))
    esc = "".join(c if 32 <= ord(c) <= 126 else f"\\u{ord(c):04x}" for c in encoded)
    return codecs.decode(esc, "unicode_escape").encode("latin1")

_FIELD_102_BYTES = create_proto({8: 3602980918476556118})

_FILE_LOCK = threading.Lock()

def _save_device_entry(uid_key: str, device_id: str, client_ip: str,
                        dev_tuple: Optional[Tuple] = None) -> None:
    model, sys_sw, gpu_r, gpu_v = dev_tuple or random.choice(DEVICES)
    brand = model.split()[0] if model else "Xiaomi"
    with _FILE_LOCK:
        try:
            devs = {}
            if os.path.exists(DEVICES_FILE):
                with open(DEVICES_FILE, "r", encoding="utf-8") as f:
                    d = json.load(f)
                    if isinstance(d, dict):
                        devs = d
            devs[str(uid_key)] = {
                "unique_device_id": device_id,
                "client_ip":        client_ip,
                "brand":            brand,
                "model":            model,
                "gpu_renderer":     gpu_r,
                "gpu_version":      gpu_v,
                "system_software":  sys_sw,
            }
            tmp = DEVICES_FILE + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(devs, f, indent=2)
            os.replace(tmp, DEVICES_FILE)
        except Exception:
            pass

def generate_random_name(prefix: str = "FTC") -> str:
    clean_pfx = _normalize_ftc_prefix(prefix)
    suffix = "".join(random.choices(string.ascii_uppercase + string.digits, k=5))
    return f"{clean_pfx}_{suffix}"

def generate_password() -> str:
    return os.urandom(32).hex().upper()

# version cache
_VERSION_CONFIG_CACHE: Dict[str, Tuple[str, str, str, str, str]] = {}
_VERCFG_SIGN_CACHE:   Dict[str, str] = {}
DEFAULT_VERCFG_SIGN = "1.ca0297f5195a4bdf"

def fetch_version_config(region: str = "BD",
                          session: Optional[requests.Session] = None) -> Tuple[str, str, str, str, str]:
    reg = region.upper()
    if reg in _VERSION_CONFIG_CACHE:
        return _VERSION_CONFIG_CACHE[reg]
    app_version = "1.134.1"
    s = session or requests.Session()
    try:
        ps = s.get(
            "https://play.google.com/store/apps/details?id=com.dts.freefireth&hl=en&gl=US",
            headers={"User-Agent": "Mozilla/5.0"}, timeout=5, verify=False
        )
        if ps.status_code == 200:
            matches = re.findall(r'\[\[\["(\d+\.\d+\.\d+)"\]\]', ps.text)
            if matches:
                best = max(matches, key=lambda v: tuple(int(x) for x in v.split(".")))
                if tuple(int(x) for x in best.split(".")) >= (1, 134, 1):
                    app_version = best
    except Exception:
        pass
    lang = Config.REGION_LANG.get(reg, "en")
    url = (
        f"https://version.ggwhitehawk.com/live/ver.php?version={app_version}"
        f"&lang={lang}&device=android&channel=android&appstore=googleplay"
        f"&region={reg}&whitelist_version=1.3.0&whitelist_sp_version=1.0.0"
    )
    res = (Config.RELEASE_VER, Config.GAME_VERSION,
           Config.REGION_LOGIN_URL.get(reg, "https://loginbp.ppmainecoonghj.com"),
           "https://ffmconnect.ppmainecoonghj.com", app_version)
    try:
        r = s.get(url, timeout=5, verify=False)
        if r.status_code == 200:
            j = r.json()
            server_url     = j.get("server_url") or res[2]
            remote_version = j.get("remote_version") or Config.GAME_VERSION
            latest_release = j.get("latest_release_version") or Config.RELEASE_VER
            gops = [u.strip() for u in j.get("gop_url", "").split(";") if u.strip()]
            gop_1 = gops[0] if gops else "https://ffmconnect.ppmainecoonghj.com"
            if j.get("vercfg_sign"):
                _VERCFG_SIGN_CACHE[reg] = str(j["vercfg_sign"])
            res = (latest_release, remote_version, server_url, gop_1, app_version)
    except Exception:
        pass
    _VERSION_CONFIG_CACHE[reg] = res
    return res

# real client profile for MajorLogin payload
_REAL_CLIENT_PROFILE = {
    8:  "Android OS 10 / API-29 (QQ3A.200805.001/135998ea76)",
    9:  "Handheld",
    12: 1666,
    13: 750,
    14: "400",
    15: "ARM64 FP ASIMD AES | 2304 | 8",
    16: 5602,
    17: "Adreno (TM) 618",
    18: "OpenGL ES 3.2 V@415.0 (GIT@29668c6, I386ada412e, 1599643163) (Date:09/09/20)",
    24: "Handheld",
    25: "Xiaomi POCO X3",
    57: "7428b253defc164018c604a1ebbfebdf",
    60: 107339,
    61: 98183,
    62: 2477,
    63: 673,
    64: 98311,
    65: 107339,
    66: 98311,
    67: 107339,
    74: "/data/app/com.dts.freefireth-cXks8_q21Wm61sLpm1Mwkw==/lib/arm64",
    77: "b8e0cd5e295eee42f5860d3c86e483dd|/data/app/com.dts.freefireth-cXks8_q21Wm61sLpm1Mwkw==/base.apk",
    90: "Mymensingh",
    91: "H",
    94: "KqsHTwUcsotzm7T5wpHoa7zprR/0nb96MPMDflVhet3xaqMVtM9nR8cyff0bn0DL/AqN+M57YFwW+60+kUocBgoAwICMqslgRX9NHghmHqoVcF9O",
    96: '{"cur_rate":[50,30,60,90,120],"support_etc2":false}',
    104: 25589,
    105: 1,
    106: "https://dl-bs.ggpolarbear.com/live/ABHotUpdates/|https://core-bs.ggpolarbear.com/live/ABHotUpdates/|a4332cb1c1a84e51dd77441e4856ed5a",
    107: DEFAULT_VERCFG_SIGN,
}

def build_login_and_data_payloads(
    access_token: str, open_id: str, platform: Any, game_version: str,
    lang_code: str = "en", region: str = "BD",
    client_ip: Optional[str] = None, device_id: Optional[str] = None,
    device_profile: Optional[Dict[str, Any]] = None
) -> Tuple[bytes, bytes]:
    device_id = device_id or f"Google|{uuid.uuid4()}"
    plat_str = str(platform)
    plat_int = int(platform) if str(platform).isdigit() else 4
    now_str_val = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M:%S")
    reg_upper = region.upper()

    if not client_ip or client_ip == "direct":
        ip_pool = REGIONAL_IPS.get(reg_upper, REGIONAL_IPS["BD"])
        client_ip = random.choice(ip_pool)

    major_login = dict(_REAL_CLIENT_PROFILE)
    area_city, area_state = random.choice(REGIONAL_AREAS.get(reg_upper, REGIONAL_AREAS["BD"]))
    major_login[90] = area_city
    major_login[91] = area_state
    major_login[107] = _VERCFG_SIGN_CACHE.get(reg_upper, DEFAULT_VERCFG_SIGN)

    if isinstance(device_profile, dict):
        if device_profile.get("system_software"): major_login[8]  = str(device_profile["system_software"])
        if device_profile.get("gpu_renderer"):    major_login[17] = str(device_profile["gpu_renderer"])
        if device_profile.get("gpu_version"):     major_login[18] = str(device_profile["gpu_version"])
        if device_profile.get("model"):           major_login[25] = str(device_profile["model"])

    major_login.update({
        3:   now_str_val,
        4:   "free fire",
        5:   1 if plat_str in ("1", "4") else plat_int,
        7:   str(game_version),
        11:  "WIFI",
        19:  device_id,
        20:  client_ip,
        21:  lang_code,
        22:  str(open_id),
        23:  plat_str,
        26:  reg_upper,
        29:  str(access_token),
        30:  1,
        42:  "WIFI",
        73:  2,
        76:  1,
        78:  3,
        79:  2,
        81:  "64",
        83:  "2019121229",
        85:  3,
        86:  "OpenGLES2",
        87:  4095,
        88:  plat_int,
        92:  random.randint(5000, 9000),
        93:  "android",
        95:  111207,
        97:  1,
        98:  1,
        99:  plat_str,
        100: plat_str,
        102: _FIELD_102_BYTES,
    })

    get_login_data = dict(major_login)
    get_login_data[99]  = "0"
    get_login_data[103] = 1

    cipher1 = AES.new(Config.AES_KEY, AES.MODE_CBC, Config.AES_IV)
    enc_ml  = cipher1.encrypt(pad(create_proto(major_login), AES.block_size))

    cipher2 = AES.new(Config.AES_KEY, AES.MODE_CBC, Config.AES_IV)
    enc_ld  = cipher2.encrypt(pad(create_proto(get_login_data), AES.block_size))

    return enc_ml, enc_ld


# =============================================================================
# GARENA CLIENT  (Integrated with working flow from fix (1).py)
# =============================================================================
class GarenaClient:
    def __init__(self, session: Optional[requests.Session] = None,
                 proxy: Optional[Dict] = None):
        self.session = session or requests.Session()
        self.proxy   = proxy
        self.last_reg_account_id: Optional[int] = None

    def _post(self, url: str, **kwargs) -> Optional[requests.Response]:
        """Try with proxy (if provided), fallback to direct if proxy fails or returns error."""
        routes = [self.proxy, None] if self.proxy else [None]
        last_resp = None
        for prx in routes:
            try:
                r = self.session.post(url, proxies=prx, **kwargs)
                last_resp = r
                if r.status_code == 200 and r.content:
                    return r
                if prx is None:
                    return r
            except Exception:
                continue
        return last_resp

    # -- Step 1: Guest Register (fix (1).py logic) --
    def register_account(self, password: str, retries: int = 3) -> Optional[int]:
        _maybe_refresh_dd()
        body = json.dumps(
            {"password": password, "client_type": 2, "source": 2, "app_id": Config.APP_ID},
            separators=(",", ":")
        )
        sig = hmac.new(Config.API_SECRET_KEY.encode("utf-8"), body.encode("utf-8"), hashlib.sha256).hexdigest()

        for _ in range(retries):
            headers = {
                "User-Agent":      Config.GARENA_USER_AGENT,
                "Authorization":   f"Signature {sig}",
                "Accept":          "application/json",
                "Content-Type":    "application/json; charset=utf-8",
                "Connection":      "close",
                "Accept-Encoding": "gzip",
                "Cookie":          DATADOME_COOKIE,
            }
            try:
                resp = self._post(
                    Config.URL_GUEST_REGISTER,
                    headers=headers,
                    data=body,
                    verify=False,
                    timeout=12 if self.proxy else 6,
                )
                if not resp:
                    continue
                try:
                    rj = resp.json()
                except Exception:
                    rj = None
                if not isinstance(rj, dict):
                    continue
                if ("url" in rj and "captcha-delivery.com" in str(rj.get("url", ""))) or \
                   rj.get("error") == "error_too_many_requests":
                    fetch_datadome_cookie(force=True)
                    time.sleep(0.2)
                    continue
                uid = rj.get("data", {}).get("uid") or rj.get("uid")
                if uid:
                    return int(uid)
            except Exception:
                time.sleep(0.1)
        return None

    # -- Step 2: Token Grant (fix (1).py working JSON endpoint) --
    def grant_token(self, uid: int, password: str, retries: int = 3) -> Optional[Dict[str, Any]]:
        body = json.dumps(
            {
                "uid":           uid,
                "password":      password,
                "response_type": "token",
                "client_type":   "2",
                "client_secret": Config.API_SECRET_KEY,
                "client_id":     str(Config.APP_ID),
            },
            separators=(",", ":")
        )
        headers = {
            "User-Agent":      Config.GARENA_USER_AGENT,
            "Accept":          "application/json",
            "Content-Type":    "application/json; charset=utf-8",
            "Host":            "100067.connect.garena.com",
            "Connection":      "close",
            "Accept-Encoding": "gzip",
        }
        for _ in range(retries):
            try:
                resp = self._post(
                    Config.URL_TOKEN_GRANT,
                    headers=headers,
                    data=body,
                    verify=False,
                    timeout=12 if self.proxy else 6,
                )
                if not resp:
                    continue
                try:
                    rj = resp.json()
                except Exception:
                    rj = None
                if not isinstance(rj, dict):
                    continue
                if "url" in rj and "captcha-delivery.com" in str(rj.get("url", "")):
                    fetch_datadome_cookie(force=True)
                    time.sleep(0.2)
                    continue
                db = rj.get("data", rj)
                if not isinstance(db, dict):
                    db = rj
                at = db.get("access_token") or rj.get("access_token")
                oi = db.get("open_id") or rj.get("open_id")
                if at and oi:
                    return {
                        "access_token": at,
                        "open_id":      oi,
                        "platform":     db.get("platform", rj.get("platform", 4)),
                    }
            except Exception:
                time.sleep(0.1)
        return None

    # -- Step 3: MajorRegister (fix (1).py working OB55 payload & headers) --
    def major_register(self, release_v: str, access_token: str, open_id: str,
                        name: str, game_version: str, login_url: str,
                        lang: str = "en") -> bool:
        self.last_reg_account_id = None
        url = f"{login_url.rstrip('/')}/MajorRegister"
        field14 = encode_open_id(open_id)
        fields = {
            1:  name,
            2:  access_token,
            3:  open_id,
            5:  102000007,
            6:  4,
            7:  1,
            13: 1,
            14: field14,
            15: lang,
            16: 1,
            20: game_version,
            21: 1,
            22: FIELD_22,
        }
        cipher  = AES.new(Config.AES_KEY, AES.MODE_CBC, Config.AES_IV)
        payload = cipher.encrypt(pad(create_proto(fields), AES.block_size))
        hdrs = {
            "Accept-Encoding": "gzip",
            "Authorization":   "Bearer",
            "Connection":      "close",
            "Content-Type":    "application/x-www-form-urlencoded",
            "ReleaseVersion":  str(release_v),
            "User-Agent":      f"UnityPlayer/{Config.UNITY_VERSION} (UnityWebRequest/1.0, libcurl/8.5.0-DEV)",
            "X-GA":            "v1 1",
            "X-Unity-Version": Config.UNITY_VERSION,
        }
        for _ in range(2):
            try:
                resp = self._post(
                    url,
                    headers=hdrs,
                    data=payload,
                    verify=False,
                    timeout=12 if self.proxy else 8,
                )
                if resp and resp.status_code == 200:
                    try:
                        parsed = decode_protobuf_dict(resp.content)
                        for fn in ("3", "1"):
                            v = parsed.get(fn, {}).get("data")
                            if v is not None and str(v).isdigit() and int(v) > 0:
                                self.last_reg_account_id = int(v)
                                break
                    except Exception:
                        pass
                    return True
            except Exception:
                time.sleep(0.1)
        return False

    # -- Step 4: MajorLogin --
    def major_login(self, payload: bytes, login_url: str,
                    release_version: str, retries: int = 3) -> Optional[Dict[str, Any]]:
        base = login_url.rstrip("/")
        url  = f"{base}/MajorLogin"
        host = base.replace("https://", "").replace("http://", "").split("/")[0]
        hdrs = {
            "Host":             host,
            "Accept":           "*/*",
            "Accept-Encoding":  "deflate, gzip",
            "Authorization":    "Bearer ",
            "Content-Type":     "application/x-www-form-urlencoded",
            "ReleaseVersion":   release_version,
            "User-Agent":       f"UnityPlayer/{Config.UNITY_VERSION} (UnityWebRequest/1.0, libcurl/8.5.0-DEV)",
            "X-GA":             "v1 1",
            "X-GA-SV":          str(int(time.time())),
            "X-Unity-Version":  Config.UNITY_VERSION,
        }
        for _ in range(retries):
            try:
                resp = self._post(url, headers=hdrs, data=payload, verify=False, timeout=8)
                if not resp or resp.status_code != 200 or len(resp.content) < 40:
                    continue
                if b"Protection Bypass" in resp.content:
                    return None
                best = None; best_score = -1; best_off = 0
                for offset in [0, 64, 48, 32, 80, 16, 128, 8, 96, 60, 56, 40, 24, 20, 12, 4]:
                    if offset >= len(resp.content):
                        continue
                    cand = decode_protobuf_dict(resp.content[offset:])
                    if not cand:
                        continue
                    keys = set(cand.keys())
                    has_jwt = ("8" in keys)
                    has_url = ("10" in keys)
                    score = len(cand) + (100 if has_jwt else 0) + (50 if has_url else 0)
                    if score > best_score:
                        best = cand; best_score = score; best_off = offset
                    if has_jwt and has_url:
                        break
                if best and "8" in best:
                    best["__RAW_HEX__"] = resp.content.hex()
                    best["__OFFSET__"]  = best_off
                    return best
            except Exception:
                time.sleep(0.05)
        return None

    # -- Step 5: ChooseRegion --
    def choose_region(self, region: str, jwt_token: str,
                       login_url: str, release_version: str) -> bool:
        url     = f"{login_url.rstrip('/')}/ChooseRegion"
        cipher  = AES.new(Config.AES_KEY, AES.MODE_CBC, Config.AES_IV)
        payload = cipher.encrypt(pad(create_proto({1: region.upper()}), AES.block_size))
        hdrs = {
            "Accept-Encoding":  "gzip",
            "Authorization":    f"Bearer {jwt_token}",
            "Connection":       "Keep-Alive",
            "Content-Type":     "application/x-www-form-urlencoded",
            "ReleaseVersion":   release_version,
            "User-Agent":       f"UnityPlayer/{Config.UNITY_VERSION} (UnityWebRequest/1.0, libcurl/8.5.0-DEV)",
            "X-GA":             "v1 1",
            "X-GA-SV":          str(int(time.time())),
            "X-Unity-Version":  Config.UNITY_VERSION,
        }
        try:
            r = self._post(url, data=payload, headers=hdrs, verify=False, timeout=6)
            return r is not None and r.status_code == 200
        except Exception:
            return False

    # -- Step 6: ChooseNewbieChoice --
    def choose_newbie_choice(self, access_token: str, jwt_token: str,
                              login_url: str, release_version: str) -> bool:
        auth    = jwt_token or access_token
        cipher  = AES.new(Config.AES_KEY, AES.MODE_CBC, Config.AES_IV)
        payload = cipher.encrypt(pad(create_proto({1: 1, 2: 1, 3: 1}), AES.block_size))
        url  = f"{login_url.rstrip('/')}/ChooseNewbieChoice"
        hdrs = {
            "User-Agent":       f"UnityPlayer/{Config.UNITY_VERSION} (UnityWebRequest/1.0, libcurl/8.5.0-DEV)",
            "Accept":           "*/*",
            "Accept-Encoding":  "deflate, gzip",
            "Authorization":    f"Bearer {auth}",
            "X-GA":             "v1 1",
            "X-GA-SV":          str(int(time.time())),
            "ReleaseVersion":   str(release_version),
            "Content-Type":     "application/x-www-form-urlencoded",
            "X-Unity-Version":  Config.UNITY_VERSION,
        }
        try:
            r = self._post(url, headers=hdrs, data=payload, verify=False, timeout=6)
            return r is not None and r.status_code == 200
        except Exception:
            return False

    # -- Step 7: GetLoginData --
    def get_login_data(self, payload: bytes, jwt_token: str,
                        server_url: str, release_version: str) -> Optional[Dict[str, Any]]:
        base = server_url.rstrip("/")
        url  = f"{base}/GetLoginData"
        host = base.replace("https://", "").replace("http://", "").split("/")[0]
        hdrs = {
            "Accept":           "*/*",
            "Accept-Encoding":  "deflate, gzip",
            "Authorization":    f"Bearer {jwt_token}",
            "Content-Type":     "application/x-www-form-urlencoded",
            "Host":             host,
            "ReleaseVersion":   str(release_version),
            "User-Agent":       f"UnityPlayer/{Config.UNITY_VERSION} (UnityWebRequest/1.0, libcurl/8.5.0-DEV)",
            "X-GA":             "v1 1",
            "X-GA-SV":          str(int(time.time())),
            "X-Unity-Version":  Config.UNITY_VERSION,
            "X-EP-Counter":     "1",
        }
        try:
            resp = self._post(url, headers=hdrs, data=payload, verify=False, timeout=10)
            if not resp or resp.status_code != 200 or len(resp.content) < 50:
                return None
            for off in [0, 64, 48, 32, 16, 8, 4]:
                if off >= len(resp.content):
                    continue
                cand = decode_protobuf_dict(resp.content[off:])
                if cand and ("6" in cand or "7" in cand):
                    return cand
            return None
        except Exception:
            return None


# =============================================================================
# FILE I/O
# =============================================================================
def _save_account_record(data: Dict[str, Any],
                          output_filename: Optional[str] = None) -> None:
    filename = output_filename or Config.ACCOUNTS_FILE
    with _FILE_LOCK:
        existing: List[Dict] = []
        if os.path.exists(filename):
            try:
                with open(filename, "r", encoding="utf-8") as f:
                    content = json.load(f)
                    if isinstance(content, list):
                        existing = content
            except Exception:
                existing = []
        for acc in existing:
            if str(acc.get("uid")) == str(data.get("uid")):
                return
        existing.append(data)
        try:
            tmp = filename + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(existing, f, indent=2, ensure_ascii=False)
            os.replace(tmp, filename)
        except Exception:
            pass


# =============================================================================
# PREMIUM BOX UI
# =============================================================================
def print_premium_box(data: Dict):
    inner = 60

    def box_row(label, value, color):
        raw = f"▸ {label:<10}: {value}"
        p   = max(0, inner - len(raw))
        lp  = " " * (p // 2); rp = " " * (p - len(lp))
        return (f"{C.GOLD}│{C.RESET}{lp}{C.DIM}▸ {label:<10}{C.RESET}: "
                f"{color}{value}{C.RESET}{rp}{C.GOLD}│{C.RESET}")

    print_centered(f"{C.GOLD}{BOX_TOP}{C.RESET}")
    hdr = f"{C.BOLD}{C.RED}✦ ACCOUNT GENERATED ✦{C.RESET}"
    h_p = inner - _strip_len(hdr)
    print_centered(f"{C.GOLD}│{C.RESET}{' '*(h_p//2)}{hdr}{' '*(h_p - h_p//2)}{C.GOLD}│{C.RESET}")
    print_centered(f"{C.GOLD}{BOX_DIV}{C.RESET}")
    print_centered(box_row("Name",    data.get("name",       "—"),  C.GOLD))
    print_centered(box_row("UID",     data.get("uid",        "—"),  C.RED))
    print_centered(box_row("Acc ID",  data.get("account_id", "—"),  C.RED))
    print_centered(box_row("Region",  data.get("region",     "—"),  C.GOLD))
    print_centered(box_row("Status",  data.get("status",     "—"),  C.TEXT))
    print_centered(box_row("Level",   str(data.get("level",  "—")), C.TEXT))
    print_centered(f"{C.GOLD}{BOX_BOT}{C.RESET}\n")


# =============================================================================
# ACCOUNT GENERATOR
# =============================================================================
class AccountGenerator:
    @classmethod
    def create_one(
        cls,
        region: str = "BD",
        prefix: str = "FTC",
        session: Optional[requests.Session] = None,
        custom_password: Optional[str] = None,
        output_filename: Optional[str] = None,
        active_mode: bool = True,
        proxy: Optional[Dict] = None,
    ) -> Optional[Dict[str, Any]]:
        """
        Creates one Free Fire Guest account.
        active_mode=True  → full flow: MajorLogin + GetLoginData + NewbieChoice
        active_mode=False → fast flow: register + token + MajorRegister only
        """
        api = GarenaClient(session, proxy)
        effective_prefix = _normalize_ftc_prefix(prefix)

        def _gd(rj, k):
            if not rj:
                return None
            v = rj.get(str(k))
            if isinstance(v, dict) and "data" in v:
                return v["data"]
            if str(k) in rj and not isinstance(rj[str(k)], dict):
                return rj[str(k)]
            if isinstance(v, dict):
                return v.get("data")
            return None

        reg_upper = region.upper()
        lang = Config.REGION_LANG.get(reg_upper, "en")

        if active_mode:
            release_v, game_version, login_url, gop_url, app_version = \
                fetch_version_config(region, api.session)
            if login_url == "https://loginbp.ppmainecoonghj.com" and reg_upper in Config.REGION_LOGIN_URL:
                login_url = Config.REGION_LOGIN_URL[reg_upper]
        else:
            release_v    = Config.RELEASE_VER
            game_version = Config.GAME_VERSION
            login_url    = Config.REGION_LOGIN_URL.get(reg_upper, "https://loginbp.ppmainecoonghj.com")

        for _attempt in range(3):
            try:
                password = custom_password or generate_password()

                # 1. Guest Register
                uid = api.register_account(password)
                if not uid:
                    continue

                # 2. Token Grant
                tok = api.grant_token(uid, password)
                if not tok:
                    continue

                open_id      = tok["open_id"]
                access_token = tok["access_token"]
                platform     = tok.get("platform", 4)

                client_ip = random.choice(REGIONAL_IPS.get(reg_upper, REGIONAL_IPS["BD"]))
                device_id = f"Google|{uuid.uuid4()}"
                dev_tuple = random.choice(DEVICES)
                dev_prof  = {
                    "model":           dev_tuple[0],
                    "system_software": dev_tuple[1],
                    "gpu_renderer":    dev_tuple[2],
                    "gpu_version":     dev_tuple[3],
                }
                _save_device_entry(str(uid),     device_id, client_ip, dev_tuple=dev_tuple)
                _save_device_entry(str(open_id), device_id, client_ip, dev_tuple=dev_tuple)

                # 3. MajorRegister (using working OB55 / 1.132.6 values from fix (1).py)
                nick = generate_random_name(effective_prefix)
                mreg_ok = api.major_register(
                    Config.RELEASE_VER,
                    access_token,
                    open_id,
                    nick,
                    Config.GAME_VERSION,
                    Config.REGION_LOGIN_URL.get(reg_upper, login_url),
                    "en",
                )
                if not mreg_ok:
                    continue

                reg_acc_id = api.last_reg_account_id

                # ── NON-ACTIVE MODE: stop here ──────────────────────────────
                if not active_mode:
                    record = {
                        "uid":                str(uid),
                        "password":           password,
                        "account_id":         str(reg_acc_id or uid),
                        "name":               nick,
                        "region":             reg_upper,
                        "date_created":       now_str(),
                        "access_token":       access_token,
                        "open_id":            open_id,
                        "jwt_token":          "",
                        "server_url":         "",
                        "functional_addrs":   "202.81.106.94:39699",
                        "informational_addrs":"202.81.106.13:39801",
                        "server_time":        int(time.time()),
                        "aes_ak":             "",
                        "iv_i":               "",
                        "activation":         False,
                        "activated":          False,
                        "status":             "NON-ACTIVE",
                        "password_source":    "custom" if custom_password else "generated",
                        "level":              1,
                        "exp":                0,
                        "bio":                None,
                        "bio_status":         False,
                    }
                    _save_account_record(record, output_filename)
                    return record

                # ── ACTIVE MODE: full flow ──────────────────────────────────
                # 4. MajorLogin
                res_json = None
                major_payload = login_payload = b""
                for _login_att in range(3):
                    mp, lp = build_login_and_data_payloads(
                        access_token, open_id, platform, game_version,
                        lang, region, client_ip, device_id, dev_prof
                    )
                    r = api.major_login(mp, login_url, release_v)
                    if r and "8" in r:
                        res_json = r
                        major_payload = mp
                        login_payload = lp
                        break
                    time.sleep(0.01)

                if not res_json:
                    continue

                jwt_token      = _gd(res_json, 8)
                server_url_raw = _gd(res_json, 10)
                account_id     = _gd(res_json, 1) or reg_acc_id

                if not jwt_token:
                    continue

                # 5. ChooseRegion if server_url missing
                if not server_url_raw:
                    api.choose_region(region, jwt_token, login_url, release_v)
                    for _att2 in range(3):
                        mp2, lp2 = build_login_and_data_payloads(
                            access_token, open_id, platform, game_version,
                            lang, region, client_ip, device_id, dev_prof
                        )
                        r2 = api.major_login(mp2, login_url, release_v)
                        if r2 and "10" in r2:
                            res_json = r2
                            login_payload = lp2
                            break
                        time.sleep(0.01)
                    jwt_token      = _gd(res_json, 8) or jwt_token
                    server_url_raw = _gd(res_json, 10)
                    account_id     = _gd(res_json, 1) or account_id

                if not server_url_raw:
                    continue

                if reg_upper == "IND" and "ppmainecoonghj.com" in str(server_url_raw):
                    server_url_raw = "https://clientbp.freefireind.in"

                server_time = _gd(res_json, 21)
                aes_ak      = _gd(res_json, 22)
                iv_i        = _gd(res_json, 23)

                # raw byte extraction for aes_ak / iv_i
                if "__RAW_HEX__" in res_json and "__OFFSET__" in res_json:
                    try:
                        _raw = bytes.fromhex(res_json["__RAW_HEX__"])[int(res_json["__OFFSET__"]):]
                        _off = 0; _rf: Dict[int, bytes] = {}
                        while _off < len(_raw):
                            _tag, _off = decode_varint(_raw, _off)
                            if _tag is None: break
                            _fn, _wt = _tag >> 3, _tag & 7
                            if _wt == 0:   _, _off = decode_varint(_raw, _off)
                            elif _wt == 2:
                                _ln, _off = decode_varint(_raw, _off)
                                if _ln is None or _off + _ln > len(_raw): break
                                _rf[_fn] = _raw[_off:_off + _ln]; _off += _ln
                            elif _wt == 1: _off += 8
                            elif _wt == 5: _off += 4
                            else: break
                        if isinstance(_rf.get(22), (bytes, bytearray)) and len(_rf[22]) == 16:
                            aes_ak = _rf[22]
                        if isinstance(_rf.get(23), (bytes, bytearray)) and len(_rf[23]) == 16:
                            iv_i = _rf[23]
                    except Exception:
                        pass

                def _to_hex(v):
                    if isinstance(v, (bytes, bytearray)):
                        return v.hex()
                    if isinstance(v, str) and len(v) == 16:
                        return v.encode("latin1").hex()
                    return str(v) if v else ""

                ak_hex = _to_hex(aes_ak)
                iv_hex = _to_hex(iv_i)
                st_val = int(server_time) if (server_time and str(server_time).isdigit()) else int(time.time())

                level = 1; exp = 0
                func_addrs = "202.81.106.94:39699"
                info_addrs = "202.81.106.13:39801"

                # 6. GetLoginData
                try:
                    ld_data = api.get_login_data(login_payload, jwt_token, server_url_raw, release_v)
                    if ld_data:
                        def _gf(f, d=None):
                            v = ld_data.get(str(f), {})
                            return v.get("data", d) if isinstance(v, dict) else d
                        level      = int(_gf(6, 2)  or 2)
                        exp        = int(_gf(7, 48) or 48)
                        ld_nick    = _gf(4, nick) or nick
                        if str(ld_nick).upper().startswith("JXE_"):
                            ld_nick = "FTC_" + str(ld_nick)[4:]
                        nick       = ld_nick
                        func_addrs = _gf(14, func_addrs) or func_addrs
                        info_addrs = _gf(32, info_addrs) or info_addrs
                        acc_id_ld  = _gf(1)
                        if acc_id_ld:
                            account_id = acc_id_ld
                    else:
                        level = 2; exp = 48
                except Exception:
                    level = 2; exp = 48

                # 7. NewbieChoice
                try:
                    api.choose_newbie_choice(access_token, jwt_token, login_url, release_v)
                except Exception:
                    pass

                record = {
                    "uid":                str(uid),
                    "password":           password,
                    "account_id":         str(account_id or reg_acc_id or ""),
                    "name":               nick,
                    "region":             reg_upper,
                    "date_created":       now_str(),
                    "jwt_token":          jwt_token,
                    "server_url":         server_url_raw,
                    "functional_addrs":   func_addrs,
                    "informational_addrs":info_addrs,
                    "access_token":       access_token,
                    "open_id":            open_id,
                    "server_time":        st_val,
                    "aes_ak":             ak_hex,
                    "iv_i":               iv_hex,
                    "activation":         True,
                    "activated":          True,
                    "status":             "ACTIVE",
                    "password_source":    "custom" if custom_password else "generated",
                    "level":              level,
                    "exp":                exp,
                    "bio":                None,
                    "bio_status":         False,
                }
                _save_account_record(record, output_filename)
                return record

            except Exception:
                time.sleep(0.1)

        return None

    @classmethod
    def generate_batch(
        cls,
        count: int = 4,
        region: str = "BD",
        prefix: str = "FTC",
        active_mode: bool = True,
        callback=None,
        proxy_manager: Optional[ProxyManager] = None,
    ) -> List[Dict[str, Any]]:
        results:  List[Dict[str, Any]] = []
        cb_lock   = threading.Lock()
        effective_prefix = _normalize_ftc_prefix(prefix)
        rare_json = os.path.join(DATA_DIR, "rare_accounts.json")
        couple_json = os.path.join(DATA_DIR, "couple_accounts.json")
        couple_tracker = CoupleTracker()

        fetch_datadome_cookie(force=False)

        def _emit(msg: str):
            if callback:
                with cb_lock:
                    callback(msg)

        mode_label = "Active" if active_mode else "Non-Active"
        _emit(f"FTC {mode_label} Generation — {count} accounts | Region: {region}")

        def _worker(idx: int) -> Optional[Dict[str, Any]]:
            prx = proxy_manager.get_proxy() if proxy_manager else None
            _emit(f"[{idx}/{count}] Generating ({effective_prefix}_)...")
            acc = cls.create_one(region=region, prefix=effective_prefix,
                                  active_mode=active_mode, proxy=prx)
            if acc:
                _emit(f"[OK] [{idx}/{count}] {acc.get('name')} | UID: {acc.get('uid')} | {acc.get('status')}")
                return acc
            prx2 = proxy_manager.get_proxy() if proxy_manager else None
            acc2 = cls.create_one(region=region, prefix=effective_prefix,
                                   active_mode=active_mode, proxy=prx2)
            if acc2:
                _emit(f"[OK] [{idx}/{count}] Retry OK — {acc2.get('name')} | UID: {acc2.get('uid')}")
                return acc2
            _emit(f"[WARN] [{idx}/{count}] Failed after retry.")
            return None

        max_workers = min(max(1, count), 6)
        with ThreadPoolExecutor(max_workers=max_workers) as pool:
            futures = [pool.submit(_worker, idx) for idx in range(1, count + 1)]
            for fut in as_completed(futures):
                try:
                    acc = fut.result()
                    if not acc:
                        continue
                    results.append(acc)

                    # rarity check
                    is_rare, score, patterns = check_account_rarity(acc.get("account_id", ""))
                    if is_rare:
                        rare_data = {**acc, "rarity_score": score, "detected_patterns": patterns}
                        _save_account_record(rare_data, rare_json)
                        _emit(f"💎 RARE! Score:{score} | {', '.join(patterns)}")

                    # couple check
                    couples = couple_tracker.check(acc)
                    for c in couples:
                        _save_account_record(c, couple_json)
                        _emit(f"💞 COUPLE! {c['account_1']['account_id']} ↔ {c['account_2']['account_id']}")

                except Exception:
                    pass

        _emit(f"Done — {len(results)}/{count} generated.")
        return results


# =============================================================================
# INTERACTIVE MAIN
# =============================================================================
def main():
    show_banner()

    global proxy_mgr
    term_width = shutil.get_terminal_size().columns
    prompt_pad = " " * max(0, (term_width - 55) // 2)

    # network selector
    print_centered(f"{C.GOLD}╔═════════════════════════════════════════════════════════╗{C.RESET}")
    print_centered(f"{C.GOLD}║{C.RESET}  {C.RED}◈ NETWORK ROUTING:{C.RESET}                                    {C.GOLD}║{C.RESET}")
    print_centered(f"{C.GOLD}║{C.RESET}  {C.GOLD}[1]{C.RESET} {'Direct Connection (Recommended) [DEFAULT]':<46}{C.GOLD}║{C.RESET}")
    print_centered(f"{C.GOLD}║{C.RESET}  {C.GOLD}[2]{C.RESET} {'Auto-Fetch Free Proxies (Slow)':<46}{C.GOLD}║{C.RESET}")
    print_centered(f"{C.GOLD}╚═════════════════════════════════════════════════════════╝{C.RESET}")
    sys.stdout.write(prompt_pad + f"{C.RED}❯ {C.TEXT}Network [Default=1]: {C.RESET}")
    net_inp   = input().strip() or "1"
    use_proxy = (net_inp == "2")

    if use_proxy:
        proxy_mgr.refresh_async()
        if proxy_mgr._fetch_thread and proxy_mgr._fetch_thread.is_alive():
            log_info("Waiting for proxy checker to finish...")
            proxy_mgr._fetch_thread.join(timeout=30)
    else:
        log_ok("Direct Network Active!")

    # region selector
    print()
    print_centered(f"{C.GOLD}╔═════════════════════════════════════════════════════════╗{C.RESET}")
    print_centered(f"{C.GOLD}║{C.RESET}  {C.RED}◈ SELECT REGION:{C.RESET}                                       {C.GOLD}║{C.RESET}")
    regions_display = [
        ("1", "BD  (Bangladesh) [DEFAULT]"),
        ("2", "IND (India)"),
        ("3", "PK  (Pakistan)"),
        ("4", "SG  (Singapore)"),
        ("5", "ID  (Indonesia)"),
        ("6", "ME  (Middle East)"),
    ]
    for k, label in regions_display:
        print_centered(f"{C.GOLD}║{C.RESET}  {C.GOLD}[{k}]{C.RESET} {label:<46}{C.GOLD}║{C.RESET}")
    print_centered(f"{C.GOLD}╚═════════════════════════════════════════════════════════╝{C.RESET}")

    region_map = {
        "1": "BD", "2": "IND", "3": "PK",
        "4": "SG", "5": "ID",  "6": "ME",
    }
    sys.stdout.write(prompt_pad + f"{C.RED}❯ {C.TEXT}Choice [Default=1]: {C.RESET}")
    region_key = input().strip() or "1"
    region = region_map.get(region_key, "BD")

    # mode selector
    print()
    print_centered(f"{C.GOLD}╔═══════════════════════════╗{C.RESET}")
    print_centered(f"{C.GOLD}║{C.RESET}  {C.RED}MODE:{C.RESET}                      {C.GOLD}║{C.RESET}")
    print_centered(f"{C.GOLD}║{C.RESET}  {C.GOLD}[1]{C.RESET} ACTIVE (Full Flow)    {C.GOLD}║{C.RESET}")
    print_centered(f"{C.GOLD}║{C.RESET}  {C.GOLD}[2]{C.RESET} NON-ACTIVE (Fast)     {C.GOLD}║{C.RESET}")
    print_centered(f"{C.GOLD}╚═══════════════════════════╝{C.RESET}")
    sys.stdout.write(prompt_pad + f"{C.RED}❯ {C.TEXT}Mode [Default=1]: {C.RESET}")
    mode_inp    = input().strip() or "1"
    active_mode = (mode_inp != "2")

    print()
    sys.stdout.write(prompt_pad + f"{C.RED}❯ {C.TEXT}Name Prefix {C.DIM}[Default: FTC]{C.RESET}: ")
    prefix_inp = input().strip()
    prefix = prefix_inp if prefix_inp else "FTC"

    try:
        sys.stdout.write(prompt_pad + f"{C.RED}❯ {C.TEXT}Target Accounts {C.DIM}[Default: 4]{C.RESET}: ")
        cnt_inp = input().strip()
        count   = int(cnt_inp) if cnt_inp else 4
    except Exception:
        count = 4

    print()
    log_step("Connecting to Datadome Cloud...")
    if fetch_datadome_cookie(force=True):
        log_ok("Fresh Datadome cookie acquired!")
    else:
        log_warn("Cookie refresh failed — using fallback cookie.")

    log_info(f"Region  : {region}")
    log_info(f"Mode    : {'ACTIVE (Full Flow)' if active_mode else 'NON-ACTIVE (Fast)'}")
    log_info(f"Prefix  : {prefix}")
    log_info(f"Target  : {count}")
    log_info(f"Network : {'PROXY (' + str(len(proxy_mgr.alive_proxies)) + ' alive)' if use_proxy else 'DIRECT'}")
    print_centered(f"{C.GOLD}{'─' * 62}{C.RESET}")

    generated = 0
    rare_count = 0
    couple_count = 0
    couple_tracker = CoupleTracker()
    rare_json   = os.path.join(DATA_DIR, "rare_accounts.json")
    couple_json = os.path.join(DATA_DIR, "couple_accounts.json")

    while generated < count:
        bar_len  = 20
        filled   = int(bar_len * generated / count)
        prog_bar = f"{C.RED}█{C.RESET}" * filled + f"{C.DIM}░{C.RESET}" * (bar_len - filled)
        print_centered(f"\n{C.GOLD}{C.BOLD}⚡ PROGRESS {generated+1}/{count}{C.RESET} {C.GOLD}│{C.RESET} {prog_bar}\n")

        prx = proxy_mgr.get_proxy() if use_proxy else None
        acc = AccountGenerator.create_one(
            region=region, prefix=prefix,
            active_mode=active_mode, proxy=prx
        )

        if acc:
            generated += 1

            is_rare, score, patterns = check_account_rarity(acc.get("account_id", ""))
            if is_rare:
                rare_count += 1
                rare_data = {**acc, "rarity_score": score, "detected_patterns": patterns}
                _save_account_record(rare_data, rare_json)
                print_centered(f"{C.GOLD}💎 RARE! Score:{score} | {', '.join(patterns)}{C.RESET}")

            couples = couple_tracker.check(acc)
            for c in couples:
                couple_count += 1
                _save_account_record(c, couple_json)
                print_centered(
                    f"{C.RED}💞 COUPLE! "
                    f"{c['account_1']['account_id']} ↔ {c['account_2']['account_id']}"
                    f"{C.RESET}"
                )

            print_premium_box(acc)

        else:
            log_warn("Server busy / IP blocked. Refreshing Datadome & retrying in 3s...")
            fetch_datadome_cookie(force=True)
            time.sleep(3)
            if use_proxy:
                proxy_mgr.refresh_async()

    # summary
    print("\n")
    print_centered(f"{C.GOLD}{BOX_TOP}{C.RESET}")
    title = f"{C.BOLD}{C.RED}🏁 FINAL SUMMARY{C.RESET}"
    h_p   = 60 - _strip_len(title)
    print_centered(f"{C.GOLD}│{C.RESET}{' '*(h_p//2)}{title}{' '*(h_p - h_p//2)}{C.GOLD}│{C.RESET}")
    print_centered(f"{C.GOLD}{BOX_DIV}{C.RESET}")
    for label, val, color in [
        ("Server",        region,        C.TEXT),
        ("Mode",          "ACTIVE" if active_mode else "NON-ACTIVE", C.TEXT),
        ("Target",        str(count),    C.TEXT),
        ("Generated",     str(generated),C.GOLD),
        ("Rare",          str(rare_count),C.RED),
        ("Couples",       str(couple_count), C.GOLD),
    ]:
        print_centered(
            f"{C.GOLD}│{C.RESET} {C.DIM}▸ {label:<12}:{C.RESET} "
            f"{color}{val:<30}{C.RESET} {C.GOLD}│{C.RESET}"
        )
    print_centered(f"{C.GOLD}{BOX_BOT}{C.RESET}\n")


# =============================================================================
# ENTRY POINT
# =============================================================================
proxy_mgr = ProxyManager(auto_start=False)

if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        print()
        print_centered(f"{C.RED}✖ Stopped by user.{C.RESET}")
        print()
