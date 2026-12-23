#!/usr/bin/env python3
"""Free Fire OB56 — All-in-One Team Creator + JXE MusicBOT (Single-File Telegram Bot)

Features:
  1. OB56 Verified Login (Garena Guest OAuth v2/v1 -> /MajorLogin -> /ChooseRegion -> /GetLoginData)
  2. Creates Squad Lobby (NO auto match start!) and prints/sends TEAM CODE directly to logs & Telegram
  3. Full JXE MusicBOT Audio Pipeline (GRTC Voice Server TCP + UDP Opus streaming via FFmpeg/libopus)
  4. YouTube Search + Inline Button Picker + Download & Play + Playlist Queue (/search, /play, /playlist, /remove, /clear, /stop)
  5. Direct Telegram Audio/Voice File Playback (send any MP3/OGG/M4A/WAV/Voice message to play in squad!)
  6. TTS Voice Speech into Squad (/tts <text> via edge-tts)
  7. Squad & Social Controls (/create, /join <CODE>, /leave, /mic, /chat <msg>, /clan <msg>, /bio <text>, /emote <id>, /friend <uid>, /autoaccept, /reconnect, /status)
  8. Optional Groq AI Reply (/ai <question>, uses GROQ_API_KEY env var — no hardcoded secrets)
  9. Simultaneous In-Game Free Fire Team Chat Commands (/help, /search, 1-5, /play, /remove, /stop, /leave, /status, /emote, /bio, /tts)
  10. Admin-only Telegram Bot Control (TELEGRAM_BOT_TOKEN + TELEGRAM_ADMIN_IDS from env/.env/CLI)

Single-file standalone script for Termux / VPS / Pella / Linux.
Install deps: pip install requests pycryptodome "python-telegram-bot>=21,<23" yt-dlp edge-tts
System binary required for audio streaming: ffmpeg (with libopus)
"""

from __future__ import annotations

import argparse
import asyncio
import dataclasses
import glob
import gzip
import hashlib
import importlib
import json
import os
import platform
import random
import re
import shutil
import site
import socket
import ssl
import struct
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
import zipfile
import zlib
from collections import deque
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Callable, Coroutine, Deque, Dict, List, Optional, Set, Tuple, Union

AES_KEY = b"4>!?DMF*4U+:T$.4"
AES_IV = b"tru1*eN!tIC.b}j~"

STATIC_UDP_AUTH_KEY = bytes.fromhex("1947b974d973f37f4206013842001030")
STATIC_UDP_AUTH_IV = bytes.fromhex("287fca7af967f37a6502011040400030")

GARENA_GUEST_REGISTER_URLS = [
    "https://ffmconnect.live.gop.garenanow.com/api/v2/oauth/guest:register",
    "https://100067.connect.garena.com/api/v2/oauth/guest:register",
]
GARENA_GUEST_GRANT_V2_URLS = [
    "https://ffmconnect.live.gop.garenanow.com/api/v2/oauth/guest/token:grant",
    "https://100067.connect.garena.com/api/v2/oauth/guest/token:grant",
]
GARENA_GUEST_GRANT_URL = "https://100067.connect.garena.com/oauth/guest/token/grant"
GARENA_APP_ID = 100067
GARENA_CLIENT_ID = "100067"
GARENA_CLIENT_SECRET = (
    "2ee44819e9b4598845141067b281621874d0d5d7af9d8f7e00c1e54715b7d1e3"
)
OPENID_XOR_KEY = [
    0, 0, 0, 2, 0, 1, 7, 0,
    0, 0, 0, 0, 2, 0, 1, 7,
    0, 0, 0, 0, 0, 2, 0, 1,
    7, 0, 0, 0, 0, 0, 2, 0,
]
_LOCAL_NICK_PREFIXES = (
    "Nova", "Vex", "Kairo", "Zyn", "Rift", "Apex", "Blaze", "Frost",
    "Shadow", "Ghost", "Nyx", "Draco", "Titan", "Storm", "Echo", "Rogue",
    "Sniper", "Venom", "Astra", "Cyber", "Pulse", "Razor", "Falcon", "Viper",
)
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

# Verified client security / environment blobs from capture session_20261213_090049
OB55_CLIENT_RPT_465_HEX = (
    "6db490ebed29536c0501d5762b2a15956e432c1326d4c58c63fc341233c5e079"
    "820f6490b1b3fb30ecc6aa08bd2345e451d085b24b9390c2a55198e572c34c23"
    "457a6cf84fd677b4e927323db4e4fed13d8a6e1fe61925a2689638e7600f0c4b"
    "b3264007f0fa07299a4b4ff2ec967986abddcffcce8d264ec3c7369aeabe470f"
    "3bbf97282ada4f4c047cf23f568a90c1db228f1ad7727ff5b85597b6dda7765a"
    "12ee74298ed63859f99fd1d0d611b093dcf8684f2015723ce32894c0d86f433d"
    "fe07ae9162d88b7ad803e6cb0e3d623154aecce1cb7916792d4d991550803c34"
    "946855628a687a7f8bdcb180746e13d7db203415d3efba0bea7ba089f2e48a29"
    "d5d0815e1cc13c58576398d97c86487b6c325320aab684162fd939e1c831d9d5"
    "b6f7cc37e574b3842fc77ac0195ce8f5b3d57c1ad91d45f83d6cbda59a30a99a"
    "6b87f1e474e0a76c80d0314d56af9884226eac30697f73b96bf23e5c3b8b6345"
    "5ef823147bcb30fdd5aef1ea093791d0d223503fff8ccc44a0cb1031ae5a938d"
    "c8d285097c78f99863244de05ff59b40ba8a6f0f4fa78587126f0418e052a9f2"
    "d7babc6fa1505256c4c696982b6ef3fac8ab7bb71921f5aad016803c1c708d98"
    "b6011f1eef042e471ae68d330f1e3c109e"
)

# Verified OB55 0x2819 sub=11 & 0x1D19 sub=1 MRPCS blobs from capture session_20261213_090049
OB55_CLIENT_RPT11_HEX = (
    "080b12c8080ac5087646096480afcf2f4366decfa96459203297a967a1eef531"
    "d3e4680538d19808d38c24e928bebbe4cbf26caf3d78d0cb6cc7b8dcb228ee86"
    "cb4044f0a3202bc5f358b69fe7ac41627f6de6c17a6bdcc57c794b453d0fb2b4"
    "16aec6d2ae607cbcab96aa4ea7bb25cfec0df242526850909a78e23bf4bf9deb"
    "f5b201d0d0d859b8f8c294be331bffc5791eca27e7a7ed83381f6c73fd444b0a"
    "da2157aff9ce66c4de9a52f90b965d36b721605bc2e0947d712a6cfcd3d5bcbf"
    "db38f2cbdb94a6014e785d35706e9dc94fdbf2ff2483e8b36132e8b0c7a936dd"
    "e597f3d2de7b18ec1a9070b9f21c540c079427d9b520fdec757d5c9d954d3fc5"
    "09220e9f0f23d6b0e1db548f974ebecc7e511229778f4e9341412b870b307f0d"
    "dd2a78de74546cf3817c16e6b8da7ae9c0fa3afd6fd8f8e5ce5a3ea66af63a03"
    "9561ecbe4a3b792abb08df11a2b85075b70afb9e033770321bc323a147eb6c77"
    "e7e9a6ab6187db46617b402da9408267a01ab4af40c0f3e312deb61854108c31"
    "c93bfc6425e1a06eb17afe84ddcefa6c7818660ad8a5ba3254530ca0c3383f01"
    "9c5567e938bf8a121f6e752eef3edf817f72f36022f29de049f9ba5d74795a22"
    "64a14b28a0301704bbea1b0201ab4131a924721ae20c52dc040774ae936d8ebf"
    "1a81cbe8ef364c6da20cc34abc77e6124c42a24e97d7ef6c7329c726f6038e48"
    "f8aff3efbb5b7bf9592048f57c5527379df9e42721d53837bc24a2c5d8e0ad7d"
    "15db06306dc8021e33dc059c5d5e3738311af9a86b0bae27878e3b682801e933"
    "11ef859334d2516c245e2d9ac2a87e9ff5594ec9d552c1d9629fead2b40182fa"
    "b5ca67b8419925710cf26d30e99b02667d1a532846e5e0da94b489063d8d8e9c"
    "658d5ede215a89830c87f3ab0c66f3112cc217265ddb2e0d1c851b365ef7d34e"
    "83bb54800c7d67aef80359f1b511bb3618cd5e7e0278313974bf5f2fc66e2369"
    "73bc805008bd8fed5a5ea78267021a8ae20d2d4b43cabf0a56476e2050974ae3"
    "bbe1be70b2762578bda31ab48d542803f072c62c4518672076d028ea4ef3cb94"
    "7b45a96b1b2976120fc724c7b10ab37098d1af6df46d25c0592913430ff78ae6"
    "8bd1c28893acad9ea86bafaf517f818ec092681def15f3899f9e05d4aa24c745"
    "02dac0d29949c047ce65ad3a910c4b68a4b8631fbb290f0320896297dd5199f6"
    "708a4b2f0531300a7bd3a280acf8662f20aaecc18dacaa54600bf7a5432e5d4"
    "9a8cbad0763b166454e0df096b31ff7298f0a3a10e2acd2a56b455dbba76124e"
    "ca8ba16e781bf52d0d11ea6fe8c3abe8856cc46a9abb2e614290dd87dc9d08bc"
    "14bd09bb420b021f69a0d2167d95efca69269c1897f10c83248ff7822c8bbcf4"
    "28d06e667cc134e9bebd4a7501869ad85332d177ed353462e1e101efd01e4ba2"
    "3626c68a71c06269269747f54139ed9950dff4da42ee2f94a21fc26e23e6878d"
    "6fd4c3a1e6706a636b22c326d0bc70ad69d5fd4a134b370c966b56384ed7216e"
    "94e6999d274f27a9bd46f255d07"
)
OB55_1D19_INIT_HEX = (
    "0801128a010a8401000000010084010a0009000000000000000100000005adf0"
    "028400682fffaf1eb603638effe81aeadfb5dc7061dca104b3aee22ee6fad08"
    "384dc1d561eace1ef0ef89603c8932c02e94ec7e276995c03344d496ca969791"
    "8baf5c005c07cb6b3544b0e80bdf87613cde2d00225ec02b13ad63d9d238e106"
    "552e62ba8c206d24826c0a138108401"
)
OB55_1D19_HELLO_HEX = (
    "080112260a22000000010022010a001300000000000000010000010c68656c6c6f2c20776f726c641022"
)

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

OB55_SQUAD_ENV_HEX = (
    "0a80013038464241333342383531413142303930323033313830323232323230"
    "3030303030374130303032303037383030333036313241373935463133413043"
    "4335463436373632353134323230313034303666656137386131376361336361"
    "3466393661613034643737303030303030346630363036303430636361636661"
    "313664108f021ab9037f585f5c1a03014900065209550a015f0303050a08000c"
    "06070b5a5603015505515b070358580704160200487c5c434d401a0119021817"
    "08034f095f7c73065c6945637e796b404473635d78700f770b6c720078780e12"
    "05457b5e6b58745278497e607e7655587d74485e7d505b5b5b52586a450c1655"
    "5e5a4d1e607114754145014d6c54777b6e5363476d5a6158515003585f5a065c"
    "7c040571050570041100064f5b754d6066495d714b59695458097a674d120464"
    "7e476b4677766a041a0a4d4104611b52626116630b7546695b4752437a524019"
    "7f1e5c4947780c100b45767057775b4c41537855160b43746402794e404b7e53"
    "555602667c091a084f0e536744534048607b42797f5e6a0744427d676f437e61"
    "75537b600e1205014d7b437378426203540c015901714354775847656d604255"
    "686b5e0108100248711a025d6a610071451a065f055b6f0c53441e5c02731277"
    "186e090f12014f574d7e504473607300646a04466868750c6a46521a404b037e"
    "7476041a00014942760212505a4b77557d475864604b4346080e4a7f0646587b"
    "4e700e1a0c4e5e4340587c5f5f58784b5044581865735141507368451e0c676b"
    "430422047d5e5a5c300c3a091d72007b627973101d4208312e3133322e323148"
    "0350025ac905036262535136326d545a363343417456324b796f566c596f4879"
    "665843574b4977556d7244694e733444424f7057335377793065354e6a2b7761"
    "495a713731507a6c77347165534f37325779337032376635776271314a664867"
    "68657a5542596f3567764f7879785462535877685a684a4d6b4e30416b6f6a4e"
    "2b39594e4d524a6146736c514555496d496831616b78765470716b7758764636"
    "3355664c30733850715231306153694334777742794f372f3849424b70626a43"
    "6f395a652f6743752f6c3573512b71707767677252397a7979384247376d547a"
    "6734556a7033663341366a6c41444b426b6f646156732f63475931632f5a574c"
    "7253384c61425961622f645868426a594d36634350354e4c762b68656c61636d"
    "2b48457a6e4d4c7676316b304434526e4b4f666c37624c374648473438693366"
    "724b302b61396b66766a7346474c5148487378466758444b344e655559793771"
    "393666474e764d714d376d72465779473353393162696f797635537444424c57"
    "6b4369532f6b6334764346444c6a486c5855374f4b4857686379703662577853"
    "5a53376a586a4c334d2f4644687a795a694e58477871485268587650366d4641"
    "336f347330504d584350444b69776b32324b7a47683330757032503332703636"
    "49694c334e6b5270507131674c755a47704e4478436947537a4e75786d4e7944"
    "724666594134364b685167446248333346735964794667682b4e4a722f7a2f6b"
    "53446d4a364b636a744b4f32387a4232356c48453132384c6b4a396b78464854"
    "682f78414e6537327a2b68546934456b4b48516361564c5754524c7a39783349"
    "5a45712f6f616372304d465654515a4e586b45664148764e7939776248356a52"
    "58664e65495273793047546d344b784b6f4742726a5a5254352b327079533051"
    "5a5153497938664e6968316239765a3369416e68456268764564526f5946644e"
    "35616337683933794f353049535830"
)

OB55_MATCH_ENV_HEX = (
    "0a80013038464241333342383531413142303930323035324430333333333330"
    "3030303030414630303032303041443030363335373532373935463044343536"
    "4439413436373632353134323230313034306466656137386131376361336361"
    "3466393661613034643737303030303030346630653065303830636361636661"
    "31366410ad041ab9037f585f5c1a03014900065209550a015f0303050a08000c"
    "06070b5a5603015505515b070358580704160200487c5c434d401a0119021817"
    "08034f095f7c73065c6945637e796b404473635d78700f770b6c720078780e12"
    "05457b5e6b58745278497e607e7655587d74485e7d505b5b5b52586a450c1655"
    "5e5a4d1e607114754145014d6c54777b6e5363476d5a6158515003585f5a065c"
    "7c040571050570041100064f5b754d6066495d714b59695458097a674d120464"
    "7e476b4677766a041a0a4d4104611b52626116630b7546695b4752437a524019"
    "7f1e5c4947780c100b45767057775b4c41537855160b43746402794e404b7e53"
    "555602667c091a084f0e536744534048607b42797f5e6a0744427d676f437e61"
    "75537b600e1205014d7b437378426203540c015901714354775847656d604255"
    "686b5e0108100248711a025d6a610071451a065f055b6f0c53441e5c02731277"
    "186e090f12014f574d7e504473607300646a04466868750c6a46521a404b037e"
    "7476041a00014942760212505a4b77557d475864604b4346080e4a7f0646587b"
    "4e700e1a0c4e5e4340587c5f5f58784b5044581865735141507368451e0c676b"
    "430422047d5e5a5c300c3a091d72007b627973101d4208312e3133322e323148"
    "0350025acd05036262535136784e4f6f2b444e417456324b796f566c53526e4e"
    "48557a344c5a616d6b746576425772374a5a307364354a31454a316337774843"
    "3431336f4c6857304977466d6c372b6d4d4c73716b6a4b4752734868472f796b"
    "536a37443834654f2f6d6636776558506a4230506430476e3137635234325646"
    "58656f6f4c4d7275776a6e58484761576d506333664a3761696d394f37382b32"
    "5a4649742f306a6768466c2f634878506272505631584e6e64664c4b354c5533"
    "41517442527174564d564f6a64465968686c6d61426434664f66774d7857524c"
    "746652423475475253745834306c6d666541354164385a646c4f6b7059324c46"
    "5673314e705a34596e6a6269715039776679512f39496946564e46663235444a"
    "46724d4e6d41652b57383575504e71382f46723138596b3432436a7774704d63"
    "68774878517a555370524942475254684e2f48674b4f486c565762396e366f39"
    "62696635565a6564703054546975394f6e366177652f6a334c582f58624e556f"
    "4468704e3672306855766b66496f4c303164526e6a2b696c4c6f6c4d37674776"
    "62377156666f4270424f3939556d2f62542b483077636f372b77474131445563"
    "3975384e6f344d316467536a776c574e5230484a66476d46546150395546505a"
    "784363737532506c4470364737466a4b73544f544a4f53483650517263684b76"
    "4c56676636594e3772797070546c754151676b6a507a347a4e654b32565a7150"
    "6339786271436a48676e4e6c4c59514666704d76504351305172434676732b36"
    "4d552b6f794a537361525652515a54764a37784d367766514d726e376f703231"
    "74646c435a417349622b75446351385370416959746b67486c656e395151486a"
    "4a37386459584c6f686a4e387443674d72465a58584947626750646d316e3266"
    "5738454f6b2f50383779367159687762566b6253623039324772336331597241"
    "51335752394c7444683837516868502b413530"
)

OB55_MATCH_TAIL20_HEX = (
    "a201050803108a03a201050804108703a20105080510c001a20105081d10cc01"
    "a2010408161078a20105080e10af01a201020815"
)

MATCH_MODE_PRESETS: Dict[str, Tuple[int, int, int, str]] = {
    "cs_rank": (1, 15, 6, "CS Rank (Bermuda)"),
    "cs": (1, 15, 1, "Clash Squad (Bermuda)"),
    "br": (1, 1, 2, "BR Ranked"),
    "classic": (1, 1, 1, "BR Classic (Bermuda)"),
    "1v1": (11, 43, 1, "1v1"),
}

CRC7_TABLE = bytes([
    0, 9, 18, 27, 36, 45, 54, 63, 72, 65, 90, 83, 108, 101, 126, 119, 25, 16, 11, 2, 61, 52, 47, 38,
    81, 88, 67, 74, 117, 124, 103, 110, 50, 59, 32, 41, 22, 31, 4, 13, 122, 115, 104, 97, 94, 87, 76, 69,
    43, 34, 57, 48, 15, 6, 29, 20, 99, 106, 113, 120, 71, 78, 85, 92, 100, 109, 118, 127, 64, 73, 82, 91,
    44, 37, 62, 55, 8, 1, 26, 19, 125, 116, 111, 102, 89, 80, 75, 66, 53, 60, 39, 46, 17, 24, 3, 10,
    86, 95, 68, 77, 114, 123, 96, 105, 30, 23, 12, 5, 58, 51, 40, 33, 79, 70, 93, 84, 107, 98, 121, 112,
    7, 14, 21, 28, 35, 42, 49, 56, 65, 72, 83, 90, 101, 108, 119, 126, 9, 0, 27, 18, 45, 36, 63, 54,
    88, 81, 74, 67, 124, 117, 110, 103, 16, 25, 2, 11, 52, 61, 38, 47, 115, 122, 97, 104, 87, 94, 69, 76,
    59, 50, 41, 32, 31, 22, 13, 4, 106, 99, 120, 113, 78, 71, 92, 85, 34, 43, 48, 57, 6, 15, 20, 29,
    37, 44, 55, 62, 1, 8, 19, 26, 109, 100, 127, 118, 73, 64, 91, 82, 60, 53, 46, 39, 24, 17, 10, 3,
    116, 125, 102, 111, 80, 89, 66, 75, 23, 30, 5, 12, 51, 58, 33, 40, 95, 86, 77, 68, 123, 114, 105, 96,
    14, 7, 28, 21, 42, 35, 56, 49, 70, 79, 84, 93, 98, 107, 112, 121,
])
TEA_M, TEA_DELTA, TEA_ROUNDS = 0xFFFFFFFF, 0x9E3779B9, 16
UDP_FIELD_SIZES = {0: 1, 1: 2, 2: 2, 3: 1, 4: 2}
UDP_FIELD_NAMES = {0: "sendOption", 1: "cmd", 2: "orderId", 3: "flags", 4: "length"}

try:
    import requests as _requests
except ImportError:
    _requests = None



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




APP_ID = "FFD58FB4F76F648C2A5E21EBCFA3AAE81B4C9B7D97"
VOICE_DISPATCHERS = [("148.222.67.12", 6674), ("148.222.82.60", 6674)]
VOICE_UUID = "549d9699-0c7f-4b19-89c5-4f5b56ea9708"
UDP_TOKEN = 0x6050BE7E
UDP_HELLO_K = bytes.fromhex("e4060000")
UDP_SILENCE = b"\x48"
DEFAULT_AVATAR_URL = "https://lh3.googleusercontent.com/a/ACg8ocKUtmlPUNJL7Tk9jW7Unh4Y1UGAPQcVWEV9mxVsPibjK-9ngw=s96-c"

try:
    import requests as _requests
except ImportError:
    _requests = None

try:
    import edge_tts as _edge_tts
except ImportError:
    _edge_tts = None

try:
    from telegram import InlineKeyboardButton, InlineKeyboardMarkup, Update
    from telegram.ext import (
        Application,
        CallbackQueryHandler,
        CommandHandler,
        ContextTypes,
        MessageHandler,
        filters,
    )
    _HAS_PTB = True
except ImportError:
    _HAS_PTB = False


# ── Simple .env loader (no python-dotenv dependency required) ─────────────────
def load_dotenv_file(path: str = ".env") -> None:
    candidates = [Path(path), Path(__file__).resolve().parent / path]
    seen: Set[str] = set()
    for p in candidates:
        try:
            rp = str(p.resolve())
        except Exception:
            continue
        if rp in seen or not p.is_file():
            continue
        seen.add(rp)
        try:
            for raw_line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
                line = raw_line.strip()
                if not line or line.startswith("#") or "=" not in line:
                    continue
                k, v = line.split("=", 1)
                k = k.strip()
                v = v.strip().strip('"').strip("'")
                if k and k not in os.environ:
                    os.environ[k] = v
        except Exception:
            pass


# ── AES-128-CBC & Protobuf Wire Helpers ───────────────────────────────────────
def _pkcs7_pad(data: bytes, block_size: int = 16) -> bytes:
    pad_len = block_size - (len(data) % block_size)
    return data + bytes([pad_len] * pad_len)


def aes_encrypt_cbc(raw: bytes, key: Optional[bytes] = None, iv: Optional[bytes] = None) -> bytes:
    k = AES_KEY if key is None else key
    v = AES_IV if iv is None else iv
    try:
        from Crypto.Cipher import AES  # type: ignore

        return AES.new(k, AES.MODE_CBC, v).encrypt(_pkcs7_pad(raw, 16))
    except ImportError:
        pass
    try:
        from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes  # type: ignore

        enc = Cipher(algorithms.AES(k), modes.CBC(v)).encryptor()
        return enc.update(_pkcs7_pad(raw, 16)) + enc.finalize()
    except ImportError:
        pass
    proc = subprocess.run(
        ["openssl", "enc", "-e", "-aes-128-cbc", "-K", k.hex(), "-iv", v.hex()],
        input=raw,
        capture_output=True,
    )
    if proc.returncode != 0:
        raise RuntimeError(
            "AES backend missing (`pip install pycryptodome` or install `openssl`): "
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
    return pb_bytes(field_num, str(val).encode("utf-8"))


def pb_encode(fields: Dict[int, Any]) -> bytes:
    """Encode nested protobuf dict (matches GPackGEN / ReQAPI convention)."""
    out = bytearray()
    for fn, val in fields.items():
        field_num = int(fn)
        if val is None:
            continue
        if isinstance(val, bool):
            out.extend(pb_varint(field_num, int(val)))
        elif isinstance(val, int):
            out.extend(pb_varint(field_num, val))
        elif isinstance(val, str):
            out.extend(pb_str(field_num, val))
        elif isinstance(val, (bytes, bytearray)):
            out.extend(pb_bytes(field_num, bytes(val)))
        elif isinstance(val, dict):
            out.extend(pb_bytes(field_num, pb_encode(val)))
        elif isinstance(val, list):
            for item in val:
                out.extend(pb_encode({field_num: item}))
    return bytes(out)


def read_varint(buf: bytes, idx: int) -> Tuple[int, int]:
    res, shift = 0, 0
    while True:
        b = buf[idx]
        idx += 1
        res |= (b & 0x7F) << shift
        if not (b & 0x80):
            return res, idx
        shift += 7


def decode_pb_list(buf: bytes) -> List[Tuple[int, str, Union[int, bytes]]]:
    idx, length = 0, len(buf)
    items: List[Tuple[int, str, Union[int, bytes]]] = []
    while idx < length:
        try:
            tag, idx = read_varint(buf, idx)
        except Exception:
            break
        field_num, wire_type = tag >> 3, tag & 7
        if field_num == 0:
            break
        if wire_type == 0:
            try:
                val, idx = read_varint(buf, idx)
            except Exception:
                break
            items.append((field_num, "varint", val))
        elif wire_type == 1:
            if idx + 8 > length:
                break
            items.append((field_num, "fixed64", buf[idx : idx + 8]))
            idx += 8
        elif wire_type == 2:
            try:
                ln, idx = read_varint(buf, idx)
            except Exception:
                break
            if idx + ln > length:
                break
            items.append((field_num, "bytes", buf[idx : idx + ln]))
            idx += ln
        elif wire_type == 5:
            if idx + 4 > length:
                break
            items.append((field_num, "fixed32", buf[idx : idx + 4]))
            idx += 4
        else:
            break
    return items


def decode_pb(buf: bytes) -> Dict[int, Union[int, bytes]]:
    out: Dict[int, Union[int, bytes]] = {}
    for fn, _wt, val in decode_pb_list(buf):
        out[fn] = val
    return out


def _pb_str(d: Dict[int, Union[int, bytes]], fn: int, default: str = "") -> str:
    val = d.get(fn)
    if isinstance(val, (bytes, bytearray)):
        return bytes(val).decode("utf-8", "replace")
    return default


def _pb_int(d: Dict[int, Union[int, bytes]], fn: int, default: int = 0) -> int:
    val = d.get(fn)
    return val if isinstance(val, int) else default


def _decode_pb_exact(buf: bytes) -> Optional[Dict[int, Any]]:
    """Strictly decode raw bytes as protobuf only if every byte is valid wire data."""
    if not buf:
        return None
    idx, length = 0, len(buf)
    out: Dict[int, Any] = {}
    while idx < length:
        try:
            tag, idx = read_varint(buf, idx)
        except Exception:
            return None
        fn, wt = tag >> 3, tag & 7
        if fn <= 0 or fn > 500:
            return None
        if wt == 0:
            try:
                val, idx = read_varint(buf, idx)
            except Exception:
                return None
            parsed: Any = val
        elif wt == 1:
            if idx + 8 > length:
                return None
            parsed = buf[idx : idx + 8]
            idx += 8
        elif wt == 2:
            try:
                ln, idx = read_varint(buf, idx)
            except Exception:
                return None
            if ln < 0 or idx + ln > length:
                return None
            raw = buf[idx : idx + ln]
            idx += ln
            if not raw:
                parsed = ""
            else:
                has_ctrl = any(b < 0x20 and b not in (9, 10, 13) for b in raw)
                nested = _decode_pb_exact(raw) if has_ctrl else None
                if nested is not None:
                    parsed = nested
                else:
                    try:
                        txt = raw.decode("utf-8")
                        if all(ch.isprintable() or ch in "\n\r\t" for ch in txt):
                            parsed = txt
                        else:
                            parsed = _decode_pb_exact(raw) or raw
                    except Exception:
                        parsed = _decode_pb_exact(raw) or raw
        elif wt == 5:
            if idx + 4 > length:
                return None
            parsed = buf[idx : idx + 4]
            idx += 4
        else:
            return None
        if fn in out:
            if not isinstance(out[fn], list):
                out[fn] = [out[fn]]
            out[fn].append(parsed)
        else:
            out[fn] = parsed
    return out if out else None


def _pb_decode_nested(buf: bytes) -> Dict[int, Any]:
    """Recursively decode protobuf fields into Python ints/strs/dicts for flexible packet inspection."""
    exact = _decode_pb_exact(buf)
    if exact is not None:
        return exact
    out: Dict[int, Any] = {}
    for fn, wt, val in decode_pb_list(buf):
        parsed: Any = val
        if wt == "bytes":
            raw = bytes(val)
            if not raw:
                parsed = ""
            else:
                has_ctrl = any(b < 0x20 and b not in (9, 10, 13) for b in raw)
                nested = _decode_pb_exact(raw) if has_ctrl else None
                if nested is not None:
                    parsed = nested
                else:
                    try:
                        txt = raw.decode("utf-8")
                        if txt and all(ch.isprintable() or ch in "\n\r\t" for ch in txt):
                            parsed = txt
                        else:
                            parsed = _pb_decode_nested(raw) or raw
                    except Exception:
                        parsed = _pb_decode_nested(raw) or raw
        if fn in out:
            if not isinstance(out[fn], list):
                out[fn] = [out[fn]]
            out[fn].append(parsed)
        else:
            out[fn] = parsed
    return out


# ── Auth Session & OB56 HTTP Login ────────────────────────────────────────────
@dataclasses.dataclass
class AuthSession:
    uid: str
    password: str
    access_token: str
    open_id: str
    account_id: int
    jwt_token: str
    server_url: str
    region: str
    session_blob_f22: bytes
    session_blob_f23: bytes
    lobby_tcp: str
    chat_tcp: str
    login_ts: int
    nickname: str = "JXE_BOT"
    region_code: int = 0x19
    clan_id: int = 0
    clan_key: str = ""


def _http_post(url: str, body: bytes, headers: Dict[str, str], timeout: int = 20) -> Tuple[int, bytes]:
    if _requests is not None:
        try:
            resp = _requests.post(url, data=body, headers=headers, timeout=timeout)
        except Exception as exc:
            if "SSL" in type(exc).__name__ or "ssl" in str(exc).lower() or "cert" in str(exc).lower():
                resp = _requests.post(url, data=body, headers=headers, timeout=timeout, verify=False)
            else:
                raise
        content = resp.content
        if content.startswith(b"\x1f\x8b"):
            content = gzip.decompress(content)
        return resp.status_code, content
    req = urllib.request.Request(url, data=body, headers=headers, method="POST")
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    try:
        with urllib.request.urlopen(req, timeout=timeout, context=ctx) as resp:
            enc = (resp.headers.get("Content-Encoding") or "").lower()
            content = resp.read()
            if enc == "deflate" and content:
                try:
                    content = zlib.decompress(content)
                except zlib.error:
                    content = zlib.decompress(content, -zlib.MAX_WBITS)
            if content.startswith(b"\x1f\x8b"):
                content = gzip.decompress(content)
            return resp.status, content
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read()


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


def _detect_public_ip(default_ip: str = "103.145.210.140") -> str:
    pool = REGIONAL_IPS.get(COUNTRY_CODE.upper())
    if pool:
        return random.choice(pool)
    return default_ip


def _patch_env_version(hex_str: str) -> bytes:
    raw = bytes.fromhex(hex_str)
    for old_v in (b"1.132.1", b"1.134.1", b"1.135.1", b"1.135.3", b"1.135.4"):
        if old_v in raw and len(old_v) == len(CLIENT_VERSION):
            raw = raw.replace(old_v, CLIENT_VERSION.encode("ascii"))
    return raw


def sync_live_ob_version(timeout: float = 2.5) -> Dict[str, Any]:
    global RELEASE_VERSION
    url = f"https://version.ggwhitehawk.com/live/ver.php?version={urllib.parse.quote(CLIENT_VERSION)}&lang=en&device=android"
    try:
        req = urllib.request.Request(
            url,
            headers={"User-Agent": "UnityPlayer/2018.4.12f1", "Accept": "application/json"},
            method="GET",
        )
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            data = json.loads(resp.read().decode("utf-8", "ignore"))
        if isinstance(data, dict):
            rel = str(data.get("latest_release_version") or "").strip()
            surl = str(data.get("server_url") or "").strip().rstrip("/")
            if rel:
                RELEASE_VERSION = rel
            if surl and surl not in LOGIN_BASE_URLS:
                LOGIN_BASE_URLS.insert(0, surl)
            return data
    except Exception:
        pass
    return {}


def _xor_encrypt_open_id(open_id: str) -> bytes:
    raw = open_id.encode("utf-8")
    return bytes(b ^ OPENID_XOR_KEY[i % len(OPENID_XOR_KEY)] ^ 48 for i, b in enumerate(raw))


def _garena_signature(raw_json_bytes: bytes) -> str:
    import hmac
    return hmac.new(
        GARENA_CLIENT_SECRET.encode("utf-8"),
        raw_json_bytes,
        hashlib.sha256,
    ).hexdigest()


def _fast_local_nick() -> str:
    import secrets
    return f"{random.choice(_LOCAL_NICK_PREFIXES)}{secrets.token_hex(3).upper()}"


def register_garena_guest(password: Optional[str] = None, region: str = "BD") -> Tuple[str, str]:
    import secrets
    reg = (region or COUNTRY_CODE or "BD").strip().upper()
    raw_pw = password or f"FF_OB56_{secrets.token_hex(6)}"
    pw_hash = hashlib.sha256(raw_pw.encode("utf-8")).hexdigest().upper()
    payload = {
        "app_id": GARENA_APP_ID,
        "client_type": 2,
        "source": 2,
        "password": pw_hash,
    }
    body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
    hdrs = {
        "Content-Type": "application/json; charset=utf-8",
        "Accept": "application/json",
        "Accept-Encoding": "gzip",
        "User-Agent": f"GarenaMSDK/4.0.19P10(I2404 ;Android 15;en;{reg};)",
        "Authorization": f"Signature {_garena_signature(body)}",
    }
    last_st, last_err = 0, ""
    for url in GARENA_GUEST_REGISTER_URLS:
        try:
            st, raw = _http_post(url, body, hdrs, timeout=12)
            last_st = st
            if st == 200 and raw:
                data = json.loads(raw.decode("utf-8"))
                uid_val = (data.get("data") or {}).get("uid") or data.get("uid")
                if uid_val:
                    return str(uid_val), pw_hash
            last_err = raw.decode("utf-8", "ignore")[:160] if raw else f"HTTP {st}"
        except Exception as exc:
            last_err = str(exc)
    raise RuntimeError(f"Garena guest register failed (HTTP {last_st}): {last_err}")


def _post_loginbp_guest(path: str, pb_payload: bytes, jwt_token: str = "") -> Tuple[int, bytes]:
    enc = aes_encrypt_cbc(pb_payload)
    hdrs = unity_headers(jwt_token)
    last = (0, b"")
    for base in list(LOGIN_BASE_URLS):
        try:
            st, raw = _http_post(f"{base}{path}", enc, hdrs, timeout=12)
            last = (st, raw)
            if st == 200 and raw:
                return st, raw
        except Exception as exc:
            last = (0, str(exc).encode("utf-8", "ignore"))
    return last


def generate_nickname(open_id: str, lang: str = "en") -> str:
    pb = pb_str(1, lang) + pb_str(2, open_id)
    st, raw = _post_loginbp_guest("/GenerateNickname", pb)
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
    st, raw = _post_loginbp_guest("/MajorRegister", pb)
    if st != 200 or not raw:
        raise RuntimeError(f"/MajorRegister HTTP {st}: {raw[:160]!r}")
    resp = decode_pb(raw)
    account_id = _pb_int(resp, 3)
    if not account_id:
        raise RuntimeError(f"/MajorRegister missing account_id: {resp}")
    return account_id


def choose_newbie_choice(account_id: int, choice: int = 1) -> bool:
    pb = pb_varint(1, account_id) + pb_varint(2, choice) + pb_varint(3, 3)
    st, _ = _post_loginbp_guest("/ChooseNewbieChoice", pb)
    return st == 200


def auto_create_guest_account(region: str = "BD", custom_nick: str = "", fast: bool = True) -> Dict[str, Any]:
    """Create and register a fresh Free Fire OB56 Guest account automatically."""
    global COUNTRY_CODE
    target_reg = (region or COUNTRY_CODE or "BD").strip().upper()
    prev_cc = COUNTRY_CODE
    COUNTRY_CODE = target_reg
    try:
        sync_live_ob_version()
        uid, pw = register_garena_guest(region=target_reg)
        oauth = guest_oauth_grant(uid, pw)
        access_token = oauth["access_token"]
        open_id = oauth["open_id"]
        nick = custom_nick.strip() or (_fast_local_nick() if fast else generate_nickname(open_id))
        account_id = major_register(nick, access_token, open_id)
        choose_newbie_choice(account_id, choice=1)
        return {
            "uid": uid,
            "password": pw,
            "open_id": open_id,
            "account_id": account_id,
            "nickname": nick,
            "region": target_reg,
        }
    finally:
        COUNTRY_CODE = prev_cc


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
    v2_hdrs = {
        "Content-Type": "application/json; charset=utf-8",
        "Accept": "application/json",
        "Accept-Encoding": "gzip",
        "User-Agent": f"GarenaMSDK/4.0.19P10(I2404 ;Android 15;en;{COUNTRY_CODE};)",
    }
    last_err = ""
    for url in GARENA_GUEST_GRANT_V2_URLS:
        try:
            st, raw = _http_post(url, v2_body, v2_hdrs, timeout=15)
            if st == 200 and raw:
                parsed = json.loads(raw.decode("utf-8"))
                inner = parsed.get("data") if isinstance(parsed.get("data"), dict) else parsed
                if isinstance(inner, dict) and inner.get("access_token") and inner.get("open_id"):
                    return inner
                last_err = f"{url} -> {parsed}"
            else:
                last_err = f"{url} HTTP {st}"
        except Exception as exc:
            last_err = str(exc)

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
    form_hdrs = {
        "Content-Type": "application/x-www-form-urlencoded",
        "User-Agent": f"GarenaMSDK/4.0.19P10(I2404 ;Android 15;en;{COUNTRY_CODE};)",
        "Accept-Encoding": "gzip",
    }
    st, raw = _http_post(GARENA_GUEST_GRANT_URL, form, form_hdrs, timeout=15)
    if st != 200:
        raise RuntimeError(f"Guest OAuth failed HTTP {st} ({last_err})")
    data = json.loads(raw.decode("utf-8"))
    if "access_token" not in data:
        raise RuntimeError(f"Guest OAuth failed: {data}")
    return data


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


def login_account(uid: str, password: str) -> AuthSession:
    sync_live_ob_version()
    oauth = guest_oauth_grant(uid, password)
    access_token = oauth["access_token"]
    open_id = oauth["open_id"]
    client_ip = _detect_public_ip()

    last_err = ""
    raw = b""
    major_pb = b""
    used_base = LOGIN_BASE_URLS[0]
    got = False

    for p_idx, prof in enumerate(MAJOR_LOGIN_PROFILES):
        major_pb = build_major_login_pb(
            access_token, open_id, client_ts=int(time.time()), profile=prof, client_ip=client_ip
        )
        enc = aes_encrypt_cbc(major_pb)
        for base in list(LOGIN_BASE_URLS):
            st, r = _http_post(f"{base}/MajorLogin", enc, unity_headers())
            if st == 200 and r:
                f_try = decode_pb(r[64:] if len(r) > 64 else r)
                if _pb_str(f_try, 8):
                    raw = r
                    used_base = base
                    got = True
                    break
                err_txt = _extract_major_login_error(r)
                last_err = f"{base} [{prof['name']}]: {err_txt}"
                if "Protection Bypass" in err_txt:
                    break
            else:
                last_err = f"{base} HTTP {st}: {r[:100]!r}"
        if got or "Protection Bypass" in last_err:
            break
        if p_idx < len(MAJOR_LOGIN_PROFILES) - 1:
            time.sleep(0.5)

    if not got:
        raise RuntimeError(f"/MajorLogin failed ({last_err})")

    f = decode_pb(raw[64:] if len(raw) > 64 else raw)
    account_id = _pb_int(f, 1)
    region = _pb_str(f, 2) or _pb_str(f, 7) or COUNTRY_CODE
    jwt_token = _pb_str(f, 8)
    server_url = _pb_str(f, 10).rstrip("/")
    if jwt_token and not server_url:
        cr_pb = pb_str(1, region or COUNTRY_CODE) + pb_varint(2, 1)
        _http_post(f"{used_base}/ChooseRegion", aes_encrypt_cbc(cr_pb), unity_headers(jwt_token))
        st2, r2 = _http_post(f"{used_base}/MajorLogin", aes_encrypt_cbc(major_pb), unity_headers())
        if st2 == 200 and r2:
            f = decode_pb(r2[64:] if len(r2) > 64 else r2)
            account_id = _pb_int(f, 1) or account_id
            region = _pb_str(f, 2) or _pb_str(f, 7) or region
            jwt_token = _pb_str(f, 8) or jwt_token
            server_url = _pb_str(f, 10).rstrip("/")
    login_ts = _pb_int(f, 21) or int(time.time())
    f22 = bytes(f[22]) if isinstance(f.get(22), (bytes, bytearray)) else b""
    f23 = bytes(f[23]) if isinstance(f.get(23), (bytes, bytearray)) else b""
    if not jwt_token or len(f22) != 16 or len(f23) != 16 or not server_url:
        raise RuntimeError(f"/MajorLogin missing keys/server_url (account_id={account_id})")

    gl_pb = major_pb.replace(pb_str(99, "4"), pb_str(99, "0"), 1)
    st_ld, raw_ld = _http_post(f"{server_url}/GetLoginData", aes_encrypt_cbc(gl_pb), unity_headers(jwt_token))
    if st_ld != 200 or not raw_ld:
        raise RuntimeError(f"/GetLoginData failed HTTP {st_ld}")
    ld = decode_pb(raw_ld)
    lobby_tcp = _pb_str(ld, 14)
    chat_tcp = _pb_str(ld, 32) or _pb_str(ld, 15)
    nickname = _pb_str(ld, 4) or "JXE_BOT"
    if not lobby_tcp:
        raise RuntimeError("/GetLoginData missing lobby_tcp (f14)")

    # Extract region_code from f19 server list when present (fallback 0x19 = 25, matching JXE_MusicBOT main.py)
    region_code = 0x19
    for fn, wt, val in decode_pb_list(raw_ld):
        if fn == 19 and wt == "bytes":
            sub19 = decode_pb(bytes(val))
            s_reg = _pb_str(sub19, 2).upper()
            s_code = _pb_int(sub19, 1)
            if s_reg == region.upper() and s_code > 0:
                region_code = s_code & 0xFF
                break

    # Extract optional clan id/key (ReQAPI uses f20/f55; keep f36/f37 fallback)
    clan_id = _pb_int(ld, 20) or _pb_int(ld, 36)
    clan_key = _pb_str(ld, 55) or _pb_str(ld, 37)

    return AuthSession(
        uid=uid,
        password=password,
        access_token=access_token,
        open_id=open_id,
        account_id=account_id,
        jwt_token=jwt_token,
        server_url=server_url,
        region=region,
        session_blob_f22=f22,
        session_blob_f23=f23,
        lobby_tcp=lobby_tcp,
        chat_tcp=chat_tcp,
        login_ts=login_ts,
        nickname=nickname,
        region_code=region_code,
        clan_id=clan_id,
        clan_key=clan_key,
    )


# ── OB56 TCP Frame & Packet Builders (Team Bot + GPackGEN unified) ────────────
def parse_host_port(addr: str) -> Tuple[str, int]:
    host, port_str = addr.rsplit(":", 1)
    return host.strip(), int(port_str.strip())


def build_c2s_frame(msg_id: int, payload: bytes, proto_flag: int = 0x19) -> bytes:
    return struct.pack(">BBI", msg_id & 0xFF, proto_flag & 0xFF, len(payload)) + payload


def build_encrypted_c2s_frame(
    msg_id: int,
    pb_payload: bytes,
    tcp_key: bytes,
    tcp_iv: bytes,
    proto_flag: int = 0x19,
) -> bytes:
    ct = aes_encrypt_cbc(pb_payload, tcp_key, tcp_iv)
    return build_c2s_frame(msg_id, ct, proto_flag=proto_flag)


def build_auth_packet(
    account_id: int,
    jwt_token: str,
    tcp_key: bytes,
    tcp_iv: bytes,
    is_chat: bool = False,
    login_ts: Optional[int] = None,
    auth_cmd: Optional[int] = None,
    region_code: int = 0x19,
) -> bytes:
    now_ts = int(time.time())
    ts = int(login_ts if login_ts else now_ts)
    rc = int(region_code or 0x19) & 0xFF
    enc_jwt = aes_encrypt_cbc(jwt_token.encode("utf-8"), tcp_key, tcp_iv)
    if is_chat:
        cmd = 0x92 if auth_cmd is None else auth_cmd
        return struct.pack(">BBQII", cmd & 0xFF, rc, account_id, ts, len(enc_jwt)) + enc_jwt
    cmd = 0x73 if auth_cmd is None else auth_cmd
    return struct.pack(">BBQIIII", cmd & 0xFF, rc, account_id, ts, 0, ts, len(enc_jwt)) + enc_jwt


def build_keepalive_frame(region_code: int = 0x19) -> bytes:
    return bytes([0x02, int(region_code or 0x19) & 0xFF])


def build_heartbeat_18_frame(tcp_key: bytes, tcp_iv: bytes) -> bytes:
    pb = pb_varint(1, 2) + pb_bytes(2, pb_varint(2, int(time.time()) + 1))
    return build_encrypted_c2s_frame(0x18, pb, tcp_key, tcp_iv)


def build_heartbeat_1d_frame(tcp_key: bytes, tcp_iv: bytes) -> bytes:
    pb = pb_varint(1, 6) + pb_bytes(
        2,
        pb_varint(1, 3) + pb_str(2, CLIENT_VERSION_CODE) + pb_varint(3, 2) + pb_varint(4, 1),
    )
    return build_encrypted_c2s_frame(0x1D, pb, tcp_key, tcp_iv)


def build_squad_create_pb(
    mode_byte: int = 1,
    squad_mode: int = 3,
    region_lang: str = "en",
    sub_mode: int = 15,
    queue_type: int = 6,
    include_env: bool = True,
) -> bytes:
    inner_parts = [
        pb_bytes(2, bytes([mode_byte & 0xFF])),
        pb_varint(3, sub_mode),
        pb_varint(4, squad_mode),
        pb_str(5, region_lang),
        pb_bytes(8, pb_str(1, "IDC1") + pb_varint(2, 70) + pb_str(3, COUNTRY_CODE)),
        pb_bytes(8, pb_str(1, "IDC2") + pb_varint(2, 130) + pb_str(3, COUNTRY_CODE)),
        pb_bytes(8, pb_str(1, "IDC3") + pb_varint(2, 140) + pb_str(3, COUNTRY_CODE)),
        pb_varint(9, queue_type),
        pb_bytes(10, bytes.fromhex("0107090a0b12191a202729")),
        pb_varint(11, 1),
        pb_varint(13, 1),
    ]
    if include_env:
        inner_parts.append(pb_bytes(14, _patch_env_version(OB55_SQUAD_ENV_HEX)))
    inner_parts.extend([
        pb_varint(19, 329),
        pb_bytes(21, bytes.fromhex("374f5219")),
        bytes.fromhex(OB55_MATCH_TAIL20_HEX).replace(b"\xa2\x01", b"\xc2\x01"),
    ])
    return pb_varint(1, 1) + pb_bytes(2, b"".join(inner_parts))


class GPack:
    """Unified GPackGEN + OB56 framed packet builder bound to an AuthSession."""

    def __init__(self, sess: AuthSession):
        self.sess = sess
        self.key = sess.session_blob_f22
        self.iv = sess.session_blob_f23
        self.account_id = int(sess.account_id)
        self.region = str(sess.region or COUNTRY_CODE).upper()
        self.nickname = str(sess.nickname or "JXE_BOT")

    def _voice_token(self) -> str:
        return f"{APP_ID}{self.region}_{self.account_id}"

    def _frame_05(self, fields: Dict[int, Any]) -> bytes:
        rc = int(getattr(self.sess, "region_code", 0x19) or 0x19) & 0xFF
        return build_encrypted_c2s_frame(0x05, pb_encode(fields), self.key, self.iv, proto_flag=rc)

    def _frame_12(self, fields: Dict[int, Any]) -> bytes:
        rc = int(getattr(self.sess, "region_code", 0x19) or 0x19) & 0xFF
        return build_encrypted_c2s_frame(0x12, pb_encode(fields), self.key, self.iv, proto_flag=rc)

    def leave_squad(self) -> bytes:
        return self._frame_05({1: 7, 2: {1: self.account_id}})

    def send_emote(self, emote_id: int) -> bytes:
        return self._frame_05({
            1: 21,
            2: {
                1: self.account_id,
                2: {
                    1: self.account_id,
                    2: int(emote_id),
                },
            },
        })

    def open_micro(self) -> bytes:
        device = {
            1: 55,
            2: 11,
            3: 1,
            4: "samsung",
            5: "15",
            6: 562135116,
            7: {12: 7005479156896394610},
            8: "",
            9: "f848a016-d179-4915-a7e4-bfce0725d3f8",
            10: APP_ID,
            11: "voice",
            12: "SM-A145F",
            13: 1,
            14: "s5e3830",
        }
        return self._frame_05({1: 88, 2: device, 3: 4529, 4: self._voice_token(), 5: "all"})

    def join_squad(self, team_code: str) -> bytes:
        return self._frame_05({
            1: 4,
            2: {
                4: bytes([1, 7, 9, 10, 11, 18, 15, 25, 32, 39, 41]),
                5: str(team_code),
                6: 6,
                8: 1,
                9: {
                    1: "08FBA33B0522052002041B0222220007000C00010004000547E265AE1080779546762514110104076fa2e8770e748c3f6a68ed75000000ff08080500cacfa16d",
                    2: 235,
                    3: {14: 80, 11: 86},
                    4: "{Y\\R",
                    6: 13,
                    7: {2: 4},
                    8: CLIENT_VERSION,
                    9: 2,
                    10: 1,
                    11: "0362625351",
                },
                11: {1: "IDC1", 2: 107, 3: self.region},
                13: "en",
                16: "374f5219",
                20: {1: 21},
                23: "a_6534489873065906362",
                24: "https://dl-sg-production.freefiremobile.com/",
                27: {1: 2, 2: 4},
            },
        })

    def accept_squad(self, owner_uid: int, group_id: str) -> bytes:
        return self._frame_05({
            1: 4,
            2: {
                1: int(owner_uid),
                3: int(owner_uid),
                4: bytes.fromhex("0107090a0b120f19202729"),
                8: 1,
                9: {
                    1: "08FBA33B0522052002041B0222220007000C00010004000547E265AE1080779546762514110104076fa2e8770e748c3f6a68ed75000000ff08080500cacfa16d",
                    2: 235,
                    3: {14: 80, 11: 86},
                    4: "{Y\\R",
                    6: 13,
                    7: {2: 4},
                    8: CLIENT_VERSION,
                    9: 2,
                    10: 1,
                    11: "0362625351",
                },
                10: str(group_id),
                11: {1: "IDC1", 2: 107, 3: self.region},
                13: "en",
                16: "374f5219",
                20: {1: 21},
                23: "a_6534489873065906362",
                24: "https://dl-sg-production.freefiremobile.com/",
                27: {1: 2, 2: 4},
            },
        })

    def send_chat(self, chat_id: int, chat_type: int, message: str) -> bytes:
        now_ts = int(time.time())
        inner = {
            1: self.account_id,
            2: int(chat_id),
            3: int(chat_type),
            4: str(message),
            5: now_ts,
            9: {
                1: self.nickname,
                2: 902037031,
                3: 901037021,
                4: 312,
                5: 827001005,
                8: self.nickname,
                10: 1,
                11: 554,
                13: {1: 2},
                14: {1: self.account_id, 2: 8, 3: b"\x01\x06\x02"},
                18: {1: self.account_id, 3: 6, 4: ""},
            },
            10: "en",
            13: {1: DEFAULT_AVATAR_URL, 2: 1, 3: 1},
            14: {1: {1: 1, 2: 4, 3: 15, 4: 1, 5: now_ts, 6: self.region}},
        }
        return self._frame_12({1: 1, 2: pb_encode(inner)})

    def auth_team_chat(self, owner_uid: int, team_chat_id: str) -> bytes:
        return self._frame_12({
            1: 3,
            2: {1: int(owner_uid), 3: "en", 4: str(team_chat_id)},
        })

    def auth_clan_chat(self, clan_id: int, clan_key: str) -> bytes:
        return self._frame_12({
            1: 3,
            2: {1: int(clan_id), 2: 1, 4: str(clan_key)},
        })


def _parse_squad_members(body: bytes) -> List[Dict[str, Any]]:
    members: List[Dict[str, Any]] = []
    for fn, wt, val in decode_pb_list(body):
        if fn == 6 and wt == "bytes":
            mf = decode_pb(bytes(val))
            members.append({
                "account_id": _pb_int(mf, 1),
                "nickname": _pb_str(mf, 2),
                "region": _pb_str(mf, 3),
                "level": _pb_int(mf, 7),
            })
    return members


def parse_squad_payload(sub: int, f5_bytes: bytes) -> Dict[str, Any]:
    f5 = decode_pb(f5_bytes)
    if sub in (6, 8, 58):
        if isinstance(f5.get(3), (bytes, bytearray)):
            inner_raw = bytes(f5[3])
            src = decode_pb(inner_raw)
            members = _parse_squad_members(inner_raw) or _parse_squad_members(f5_bytes)
        else:
            src = f5
            members = _parse_squad_members(f5_bytes)
        return {
            "event": "SQUAD_UPDATE",
            "sub": sub,
            "leader_id": _pb_int(src, 1) or _pb_int(f5, 1),
            "region": _pb_str(src, 2),
            "team_code": _pb_str(src, 11),
            "group_room_id": _pb_str(src, 14),
            "group_session_id": _pb_int(src, 17),
            "members": members,
        }
    if sub == 13:
        return {"event": "SQUAD_LEFT", "sub": sub, "account_id": _pb_int(f5, 1)}
    return {
        "event": "SQUAD_CREATED" if sub == 1 else f"SQUAD_SUB_{sub}",
        "sub": sub,
        "leader_id": _pb_int(f5, 1),
        "region": _pb_str(f5, 2),
        "team_code": _pb_str(f5, 11),
        "group_room_id": _pb_str(f5, 14),
        "group_session_id": _pb_int(f5, 17),
        "members": _parse_squad_members(f5_bytes),
        "raw_f5": f5_bytes,
    }


def _try_parse_voice_info(decoded: Dict[int, Any]) -> Tuple[Optional[str], Optional[int]]:
    """Find voice room_id / squad_id inside decoded 0500 squad protobuf (exact JXE_MusicBOT priority: 17 -> 14 -> 31 -> 33)."""
    if not isinstance(decoded, dict):
        return None, None

    def _valid_room(val: Any) -> Optional[str]:
        if isinstance(val, (str, int)) and not isinstance(val, bool):
            sv = str(val).strip()
            if len(sv) >= 6 and ("_" in sv or sv.isdigit()):
                return sv
        return None

    # Check top-level f5 and sub=6/8/58 inner f5[3] first across exact priority order (never shadowed by member f5[6])
    candidates: List[Dict[Any, Any]] = [decoded]
    inner3 = decoded.get(3) if isinstance(decoded.get(3), dict) else decoded.get("3")
    if isinstance(inner3, dict):
        candidates.append(inner3)

    top_sq = (
        decoded.get(1) if isinstance(decoded.get(1), int)
        else (decoded.get("1") if isinstance(decoded.get("1"), int) else None)
    )
    for rk in (17, "17", 14, "14", 31, "31", 33, "33"):
        for cand in candidates:
            sv = _valid_room(cand.get(rk))
            if sv is not None:
                csq = cand.get(1) if isinstance(cand.get(1), int) else (cand.get("1") if isinstance(cand.get("1"), int) else top_sq)
                sq_out = csq if (isinstance(csq, int) and csq > 10000) else (int(sv) if sv.isdigit() and int(sv) > 10000 else None)
                return sv, sq_out

    def _find(obj: Any) -> Tuple[Optional[str], Optional[int]]:
        if isinstance(obj, dict):
            sq_val = obj.get(1) if isinstance(obj.get(1), int) else (obj.get("1") if isinstance(obj.get("1"), int) else None)
            for rk in (17, "17", 14, "14", 31, "31", 33, "33"):
                sv = _valid_room(obj.get(rk))
                if sv is not None:
                    sq_out = sq_val if (isinstance(sq_val, int) and sq_val > 10000) else (int(sv) if sv.isdigit() and int(sv) > 10000 else None)
                    return sv, sq_out
            for k, v in obj.items():
                if k in (6, "6"):
                    continue
                if isinstance(v, (dict, list)):
                    r, s = _find(v)
                    if r is not None:
                        return r, s
        elif isinstance(obj, list):
            for item in obj:
                if isinstance(item, (dict, list)):
                    r, s = _find(item)
                    if r is not None:
                        return r, s
        return None, None

    return _find(decoded)


def _clean_track_title(raw: str, max_len: int = 28) -> str:
    s = str(raw or "Unknown").strip()
    s = re.sub(r'["\'`]+', "", s)
    s = re.sub(r"\([^)]*(?:official|lyric|audio|video|hd|4k|8k|full\s*song|slowed|reverb|status)[^)]*\)", "", s, flags=re.I)
    s = re.sub(r"\[[^\]]*(?:official|lyric|audio|video|hd|4k|8k|full\s*song)[^\]]*\]", "", s, flags=re.I)
    if "|" in s:
        parts = [p.strip() for p in s.split("|") if p.strip()]
        ascii_parts = [p for p in parts if any("a" <= c.lower() <= "z" for c in p)]
        s = ascii_parts[0] if ascii_parts else parts[0]
    s = re.sub(r"\s+", " ", s).strip(" -|/,.")
    if len(s) > max_len:
        cut = s[:max_len].rstrip(" -|/,(")
        if " " in cut and len(cut) > 12:
            cut = cut.rsplit(" ", 1)[0]
        s = cut.rstrip(" -|/,(")
    return s or "Track"


# ── GRTC Voice TCP/UDP Opus Audio Engine (from JXE MusicBOT) ──────────────────
def _voice_device_id(region: str = "BD") -> str:
    return f"{APP_ID}{str(region or 'BD').upper()}"


def _normalize_voice_chat_id(gvoice_room_id: str, region: str = "BD") -> str:
    cid = str(gvoice_room_id or "").strip()
    if not cid:
        return ""
    known = (
        "VN_", "BB_", "IDC1_", "IDC2_", "IDC3_", "IDC4_",
        "BD_", "IND_", "SG_", "ID_", "ME_", "PK_", "TH_", "TW_",
        "BR_", "US_", "SAC_", "EUROPE_", "EU_", "RU_", "CIS_", "NA_",
        f"{str(region or '').upper()}_",
    )
    changed = True
    while changed:
        changed = False
        for pfx in known:
            if pfx and pfx != "_" and cid.upper().startswith(pfx):
                cid = cid[len(pfx):]
                changed = True
                break
    # Strip trailing team-chat suffix (e.g. '1797871913697682969_hlshis9mqt' -> '1797871913697682969')
    # or leading prefix (e.g. 'PREFIX_1797871913697682969' -> '1797871913697682969').
    if "_" in cid:
        head = cid.split("_", 1)[0]
        tail = cid.rsplit("_", 1)[-1]
        if head.isdigit() and len(head) >= 10:
            cid = head
        elif tail.isdigit() and len(tail) >= 5:
            cid = tail
    return cid


def _generate_test_beep_wav(out_path: str, duration: float = 2.0, freq: float = 520.0) -> str:
    import math
    import wave

    sr = 48000
    n_samples = int(sr * duration)
    with wave.open(out_path, "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(sr)
        frames = bytearray()
        for i in range(n_samples):
            t = i / sr
            # Short clean pulse pattern (0.4s beep, 0.1s pause) so it's unmistakable in-game
            phase = t % 0.5
            amp = 0.45 if phase < 0.35 else 0.0
            val = int(32767.0 * amp * math.sin(2.0 * math.pi * freq * t))
            frames.extend(struct.pack("<h", val))
        wf.writeframes(bytes(frames))
    return out_path


def _vi(n: int) -> bytes:
    return encode_varint(n)


def _vs(f: int, v: Union[str, bytes]) -> bytes:
    b = v.encode("utf-8") if isinstance(v, str) else v
    return _vi((f << 3) | 2) + _vi(len(b)) + b


def _vn(f: int, v: int) -> bytes:
    return _vi(f << 3) + _vi(int(v))


def _voice_inner(cmd_type: int, device_id: str) -> bytes:
    return (
        _vn(1, cmd_type) + _vn(2, 11) + _vn(3, 1) + _vs(4, "samsung") + _vs(5, "14")
        + _vn(6, 562135118) + _vs(7, "armeabi-v7a") + _vs(8, "") + _vs(9, VOICE_UUID)
        + _vs(10, device_id[:42]) + _vs(11, "voice") + _vs(12, "SM-E135F")
        + _vn(13, 1) + _vs(14, "exynos850")
    )


def built_voice_server_packet(chat_id: str, region: str = "BD") -> bytes:
    device_id = _voice_device_id(region)
    body = _vs(1, f"{device_id}_{chat_id}") + _vs(2, _voice_inner(17, device_id)) + _vn(3, 2) + _vs(4, "ie")
    return struct.pack(">I", len(body)) + body


def built_voice_auth_packet(chat_id: str, uid: int, region: str = "BD") -> bytes:
    device_id = _voice_device_id(region)
    body = (
        _vs(1, _voice_inner(7, device_id)) + _vs(2, f"{device_id}_{chat_id}") + _vn(4, 5) + _vn(5, 1)
        + _vn(6, 1104) + _vn(7, 0) + _vn(8, 0) + _vn(10, 1) + _vs(11, str(uid)) + _vn(12, 0) + _vn(14, 0) + _vn(16, 1)
    )
    return struct.pack(">I", len(body)) + body


def built_voice_ping_packet(session: int, region: str = "BD") -> bytes:
    device_id = _voice_device_id(region)
    body = _vs(1, _voice_inner(9, device_id)) + _vn(2, int(session))
    return struct.pack(">I", len(body)) + body


def built_voice_bin_packet(
    session: int, uid: int, chat_id: str, server_ip: str, port: int, stamp: int, region: str = "BD"
) -> bytes:
    device_id = _voice_device_id(region)
    s16 = lambda x: (lambda b: struct.pack(">H", len(b)) + b)(x.encode() if isinstance(x, str) else x)
    body = (
        bytes.fromhex("feffff7f04b50001")
        + s16(VOICE_UUID)
        + s16(device_id[:42])
        + s16(device_id[42:] + "_" + str(chat_id))
        + s16(str(uid))
        + b"\x00\x00\x00\x00"
        + struct.pack(">H", int(session))
        + s16("0.0.0.0")
        + s16(server_ip)
        + b"\x00\x00"
        + struct.pack(">H", int(port))
        + struct.pack(">I", stamp & 0xFFFFFFFF)
        + b"\x00\x00\x00\x00"
    )
    return struct.pack(">I", len(body)) + body


def built_voice_type30_packet(session: int, chat_id: str, value: int = 1073121296, region: str = "BD") -> bytes:
    device_id = _voice_device_id(region)
    body = _vs(1, _voice_inner(0x1E, device_id)) + _vn(2, int(session)) + _vs(3, f"{device_id}_{chat_id}") + _vn(4, int(value))
    return struct.pack(">I", len(body)) + body


def built_voice_join_batch(session: int, uid: int, chat_id: str, region: str = "BD") -> bytes:
    device_id = _voice_device_id(region)
    frame = lambda b: struct.pack(">I", len(b)) + b
    s = int(session)
    pkt_a = frame(_vs(1, _voice_inner(0x18, device_id)) + _vn(2, s) + _vs(3, str(uid)) + _vn(4, 0) + _vn(5, 0))
    pkt_b = frame(_vs(1, _voice_inner(0x18, device_id)) + _vn(2, s) + _vs(3, str(uid)) + _vn(4, 1) + _vn(5, 0))
    pkt_c = frame(
        _vs(1, _voice_inner(0x23, device_id)) + _vn(2, s) + _vs(3, f"{device_id}_{chat_id}")
        + _vn(4, 0) + _vn(5, 2**64 - 1) + _vn(6, 1)
    )
    return pkt_a + pkt_b + pkt_c


def built_voice_join_packets(session: int, uid: int, chat_id: str, region: str = "BD") -> List[bytes]:
    device_id = _voice_device_id(region)
    frame = lambda b: struct.pack(">I", len(b)) + b
    s = int(session)
    pkt_a = frame(_vs(1, _voice_inner(0x18, device_id)) + _vn(2, s) + _vs(3, str(uid)) + _vn(4, 0) + _vn(5, 0))
    pkt_b = frame(_vs(1, _voice_inner(0x18, device_id)) + _vn(2, s) + _vs(3, str(uid)) + _vn(4, 1) + _vn(5, 0))
    pkt_c = frame(
        _vs(1, _voice_inner(0x23, device_id)) + _vn(2, s) + _vs(3, f"{device_id}_{chat_id}")
        + _vn(4, 0) + _vn(5, 2**64 - 1) + _vn(6, 1)
    )
    return [pkt_a, pkt_b, pkt_c]


def built_voice_all_packet(session: int, chat_id: str, region: str = "BD") -> bytes:
    device_id = _voice_device_id(region)
    body = _vs(1, _voice_inner(0x37, device_id)) + _vn(2, int(session)) + _vs(3, f"{device_id}_{chat_id}") + _vs(4, "all")
    return struct.pack(">I", len(body)) + body


def built_udp_hello(session: int, token: int = UDP_TOKEN) -> bytes:
    return bytes([0x71, 0, 0, 0]) + UDP_HELLO_K + struct.pack(">II", token, int(session))


def built_udp_audio(seq: int, ts: int, session: int, opus_frame: bytes, ssrc: int) -> bytes:
    return b"\x41\x6f" + struct.pack(">HIII", seq & 0xFFFF, ts & 0xFFFFFFFF, ssrc & 0xFFFFFFFF, int(session)) + opus_frame


_FFMPEG_LOCK = threading.Lock()


def _refresh_python_paths() -> None:
    try:
        importlib.invalidate_caches()
    except Exception:
        pass
    extra_dirs: List[str] = []
    try:
        user_site = site.getusersitepackages()
        if user_site:
            extra_dirs.append(user_site)
    except Exception:
        pass
    try:
        for sp in site.getsitepackages():
            if sp:
                extra_dirs.append(sp)
    except Exception:
        pass
    ver_tag = f"python{sys.version_info.major}.{sys.version_info.minor}"
    extra_dirs.extend([
        os.path.expanduser(f"~/.local/lib/{ver_tag}/site-packages"),
        f"/usr/local/lib/{ver_tag}/site-packages",
        f"/usr/local/lib/{ver_tag}/dist-packages",
        f"/usr/lib/{ver_tag}/dist-packages",
    ])
    for d in extra_dirs:
        if d and os.path.isdir(d) and d not in sys.path:
            try:
                site.addsitedir(d)
            except Exception:
                if d not in sys.path:
                    sys.path.append(d)


def _ensure_executable_file(path: str) -> Optional[str]:
    if not path or not os.path.isfile(path):
        return None
    try:
        if os.path.getsize(path) < 100_000:
            return None
    except OSError:
        return None
    if not os.access(path, os.X_OK):
        try:
            os.chmod(path, 0o755)
        except OSError:
            pass
    return path if os.access(path, os.X_OK) else None


def _local_ffmpeg_bin_dirs() -> List[Path]:
    dirs: List[Path] = []
    try:
        dirs.append(Path(__file__).resolve().parent / ".jxe_bin")
    except Exception:
        pass
    dirs.append(Path.cwd() / ".jxe_bin")
    dirs.append(Path(tempfile.gettempdir()) / "jxe_bin")
    return dirs


def _resolve_ffmpeg_bin() -> Optional[str]:
    env_bin = os.environ.get("FFMPEG_BIN", "").strip()
    if env_bin:
        ok = _ensure_executable_file(env_bin)
        if ok:
            return ok
    found = shutil.which("ffmpeg")
    if found:
        ok = _ensure_executable_file(found)
        if ok:
            return ok
    local_cands: List[str] = []
    for d in _local_ffmpeg_bin_dirs():
        local_cands.append(str(d / "ffmpeg"))
        local_cands.append(str(d / "ffmpeg.exe"))
    try:
        script_dir = Path(__file__).resolve().parent
        local_cands.append(str(script_dir / "ffmpeg"))
    except Exception:
        pass
    local_cands.extend([
        "/usr/bin/ffmpeg",
        "/usr/local/bin/ffmpeg",
        os.path.expanduser("~/.local/bin/ffmpeg"),
        "/data/data/com.termux/files/usr/bin/ffmpeg",
    ])
    for cand in local_cands:
        ok = _ensure_executable_file(cand)
        if ok:
            return ok

    _refresh_python_paths()
    try:
        import imageio_ffmpeg  # type: ignore

        exe = imageio_ffmpeg.get_ffmpeg_exe()
        ok = _ensure_executable_file(exe or "")
        if ok:
            return ok
    except Exception:
        pass
    try:
        import static_ffmpeg  # type: ignore

        static_ffmpeg.add_paths()
        found2 = shutil.which("ffmpeg")
        ok = _ensure_executable_file(found2 or "")
        if ok:
            return ok
    except Exception:
        pass

    search_roots: List[str] = list(dict.fromkeys(p for p in sys.path if p and os.path.isdir(p)))
    for pat in (
        "/usr/local/lib/python*/site-packages",
        "/usr/local/lib/python*/dist-packages",
        "/usr/lib/python*/dist-packages",
        os.path.expanduser("~/.local/lib/python*/site-packages"),
    ):
        search_roots.extend(glob.glob(pat))

    seen_roots: Set[str] = set()
    for root in search_roots:
        if root in seen_roots or not os.path.isdir(root):
            continue
        seen_roots.add(root)
        for sub_glob in (
            os.path.join(root, "imageio_ffmpeg", "binaries", "ffmpeg*"),
            os.path.join(root, "static_ffmpeg", "bin", "*", "ffmpeg*"),
        ):
            for match in sorted(glob.glob(sub_glob), reverse=True):
                ok = _ensure_executable_file(match)
                if ok:
                    return ok
    return None


def _verify_ffmpeg_runs(exe: str) -> bool:
    try:
        proc = subprocess.run([exe, "-version"], capture_output=True, text=True, timeout=10)
        return proc.returncode == 0
    except Exception:
        return False


def _download_ffmpeg_from_pypi_sync() -> Tuple[Optional[str], str]:
    sys_name = platform.system().lower()
    mach = platform.machine().lower()
    if sys_name != "linux":
        return None, f"direct wheel fallback unsupported on {sys_name or 'os'}"
    if mach in ("x86_64", "amd64"):
        arch_tokens = ("manylinux", "x86_64")
    elif mach in ("aarch64", "arm64"):
        arch_tokens = ("manylinux", "aarch64")
    else:
        return None, f"no static ffmpeg wheel for {mach}"

    try:
        req = urllib.request.Request(
            "https://pypi.org/pypi/imageio-ffmpeg/json",
            headers={"User-Agent": "Mozilla/5.0 JXE-Bot/1.0"},
        )
        with urllib.request.urlopen(req, timeout=20) as resp:
            meta = json.loads(resp.read().decode("utf-8", errors="ignore"))
        urls = meta.get("urls") or []
        wheel_url = ""
        for item in urls:
            fn = str(item.get("filename") or "").lower()
            if fn.endswith(".whl") and all(tok in fn for tok in arch_tokens):
                wheel_url = str(item.get("url") or "")
                break
        if not wheel_url:
            return None, f"no imageio-ffmpeg wheel for {mach}"

        print(f"[AUDIO] Downloading static ffmpeg wheel for {mach} ...", flush=True)
        wreq = urllib.request.Request(wheel_url, headers={"User-Agent": "Mozilla/5.0 JXE-Bot/1.0"})
        with tempfile.NamedTemporaryFile(prefix="jxe_ff_", suffix=".whl", delete=False) as tf:
            whl_path = tf.name
            with urllib.request.urlopen(wreq, timeout=90) as wresp:
                shutil.copyfileobj(wresp, tf)
        try:
            with zipfile.ZipFile(whl_path, "r") as zf:
                bins = [
                    n for n in zf.namelist()
                    if n.startswith("imageio_ffmpeg/binaries/ffmpeg") and not n.endswith("/")
                ]
                if not bins:
                    return None, "ffmpeg binary missing in wheel"
                member = bins[0]
                for bdir in _local_ffmpeg_bin_dirs():
                    try:
                        bdir.mkdir(parents=True, exist_ok=True)
                        dest = bdir / "ffmpeg"
                        tmp_dest = bdir / f".ffmpeg.tmp.{os.getpid()}"
                        with zf.open(member, "r") as src, open(tmp_dest, "wb") as dst:
                            shutil.copyfileobj(src, dst)
                        os.chmod(tmp_dest, 0o755)
                        os.replace(tmp_dest, dest)
                        if _verify_ffmpeg_runs(str(dest)):
                            return str(dest), ""
                    except Exception:
                        continue
        finally:
            try:
                os.remove(whl_path)
            except OSError:
                pass
        return None, "failed writing/running extracted ffmpeg"
    except Exception as exc:
        return None, f"pypi dl err: {str(exc)[:90]}"


def _ensure_ffmpeg_available_sync() -> Tuple[Optional[str], str]:
    exe = _resolve_ffmpeg_bin()
    if exe:
        return exe, "ok"
    with _FFMPEG_LOCK:
        exe = _resolve_ffmpeg_bin()
        if exe:
            return exe, "ok"
        print("[AUDIO] ffmpeg not found — auto-installing ...", flush=True)
        last_err = ""

        # Termux has no Linux glibc PyPI wheels; install via pkg directly if present
        if os.path.isdir("/data/data/com.termux/files/usr"):
            for pm in ("pkg", "apt-get", "apt"):
                pm_bin = shutil.which(pm)
                if pm_bin:
                    try:
                        proc = subprocess.run(
                            [pm_bin, "install", "-y", "ffmpeg"],
                            capture_output=True,
                            text=True,
                            timeout=180,
                        )
                        if proc.returncode == 0:
                            exe = _resolve_ffmpeg_bin()
                            if exe:
                                print(f"[AUDIO] Termux ffmpeg ready: {exe}", flush=True)
                                return exe, "installed"
                        last_err = (proc.stderr or proc.stdout or "").strip().splitlines()[-1][:100]
                    except Exception as exc:
                        last_err = str(exc)[:100]

        flag_matrix = (
            [],
            ["--user"],
            ["--break-system-packages"],
            ["--user", "--break-system-packages"],
        )
        for pkg in ("imageio-ffmpeg", "static-ffmpeg"):
            for extra in flag_matrix:
                try:
                    proc = subprocess.run(
                        [sys.executable, "-m", "pip", "install", "--quiet", "--no-input", *extra, pkg],
                        capture_output=True,
                        text=True,
                        timeout=120,
                    )
                    exe = _resolve_ffmpeg_bin()
                    if exe:
                        print(f"[AUDIO] {pkg} ready: {exe}", flush=True)
                        return exe, "installed"
                    raw_out = (proc.stderr or proc.stdout or "").strip()
                    if raw_out:
                        last_err = " ".join(raw_out.splitlines()[-2:])[-100:]
                except Exception as exc:
                    last_err = str(exc)[:100]

        # Pure-Python fallback: pull official imageio-ffmpeg wheel binary directly from PyPI
        dl_exe, dl_err = _download_ffmpeg_from_pypi_sync()
        if dl_exe:
            print(f"[AUDIO] PyPI wheel ffmpeg ready: {dl_exe}", flush=True)
            return dl_exe, "installed"
        if dl_err:
            last_err = dl_err

        short_reason = (last_err or "install failed").replace("\n", " ").strip()[:80]
        return None, (
            f"ffmpeg নেই ({short_reason})। Termux: pkg install ffmpeg | Linux: apt install ffmpeg"
        )


def _extract_ogg_opus_packets(data: bytes) -> List[bytes]:
    if not data or not data.startswith(b"OggS"):
        return []
    pk: List[bytes] = []
    cur = bytearray()
    p = 0
    length = len(data)
    while p + 27 <= length and data[p : p + 4] == b"OggS":
        n = data[p + 26]
        if p + 27 + n > length:
            break
        seg = data[p + 27 : p + 27 + n]
        q = p + 27 + n
        for seg_len in seg:
            if q + seg_len > length:
                break
            cur.extend(data[q : q + seg_len])
            q += seg_len
            if seg_len < 255:
                if cur and not cur.startswith((b"OpusHead", b"OpusTags")):
                    pk.append(bytes(cur))
                cur.clear()
        p = q
    return pk


class _OggOpusStreamParser:
    """Incremental stateful Ogg/Opus packet parser for live ffmpeg stdout streaming."""

    def __init__(self) -> None:
        self._buf = bytearray()
        self._cur = bytearray()

    def feed(self, chunk: bytes) -> List[bytes]:
        if not chunk:
            return []
        self._buf.extend(chunk)
        out: List[bytes] = []
        buf = self._buf
        cur = self._cur
        while len(buf) >= 27:
            if buf[:4] != b"OggS":
                idx = buf.find(b"OggS", 1)
                if idx == -1:
                    buf.clear()
                    break
                del buf[:idx]
                continue
            n = buf[26]
            if len(buf) < 27 + n:
                break
            seg = buf[27 : 27 + n]
            total_page = 27 + n + sum(seg)
            if len(buf) < total_page:
                break
            q = 27 + n
            for seg_len in seg:
                cur.extend(buf[q : q + seg_len])
                q += seg_len
                if seg_len < 255:
                    if cur and not cur.startswith((b"OpusHead", b"OpusTags")):
                        out.append(bytes(cur))
                    cur.clear()
            del buf[:total_page]
        return out


_FFMPEG_HTTPS_CACHE: Dict[str, bool] = {}


def _ffmpeg_supports_https(ffmpeg_bin: str) -> bool:
    cached = _FFMPEG_HTTPS_CACHE.get(ffmpeg_bin)
    if cached is not None:
        return cached
    ok = False
    try:
        proc = subprocess.run([ffmpeg_bin, "-protocols"], capture_output=True, text=True, timeout=6)
        ok = "https" in (proc.stdout or "").lower().split()
    except Exception:
        ok = False
    _FFMPEG_HTTPS_CACHE[ffmpeg_bin] = ok
    return ok


_ACTIVE_ENCODE_PROCS: Set[asyncio.subprocess.Process] = set()
_ACTIVE_DL_PROCS: Set[asyncio.subprocess.Process] = set()


def _kill_procs(proc_set: Set[asyncio.subprocess.Process]) -> None:
    for p in list(proc_set):
        try:
            if p.returncode is None:
                p.kill()
        except Exception:
            pass


async def _run_ffmpeg_opus_cmd(
    cmd: List[str],
    output_file: Optional[str] = None,
    timeout: float = 240.0,
    cancel_check: Optional[Callable[[], bool]] = None,
) -> Tuple[List[bytes], str]:
    proc = await asyncio.create_subprocess_exec(
        *cmd,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    _ACTIVE_ENCODE_PROCS.add(proc)
    comm_task = asyncio.create_task(proc.communicate())
    deadline = time.monotonic() + timeout
    try:
        while not comm_task.done():
            if cancel_check and cancel_check():
                try:
                    proc.kill()
                except Exception:
                    pass
                try:
                    await asyncio.wait_for(comm_task, timeout=2.0)
                except Exception:
                    comm_task.cancel()
                return [], "cancelled"
            rem = deadline - time.monotonic()
            if rem <= 0:
                try:
                    proc.kill()
                except Exception:
                    pass
                try:
                    await asyncio.wait_for(comm_task, timeout=2.0)
                except Exception:
                    comm_task.cancel()
                return [], "ffmpeg encode timed out"
            done, _ = await asyncio.wait({comm_task}, timeout=min(0.25, rem))
            if done:
                break
        stdout_data, stderr_data = await comm_task
    finally:
        _ACTIVE_ENCODE_PROCS.discard(proc)

    err_txt = stderr_data.decode("utf-8", errors="ignore").strip()
    if output_file is not None:
        if proc.returncode == 0 and os.path.isfile(output_file) and os.path.getsize(output_file) > 0:
            raw = await asyncio.to_thread(Path(output_file).read_bytes)
            frames = await asyncio.to_thread(_extract_ogg_opus_packets, raw)
            if frames:
                return frames, ""
            return [], f"Ogg Opus output empty/invalid ({len(raw)} bytes)"
        return [], err_txt or f"ffmpeg exit code {proc.returncode}"

    if proc.returncode == 0 and stdout_data:
        frames = await asyncio.to_thread(_extract_ogg_opus_packets, stdout_data)
        if frames:
            return frames, ""
        return [], f"Ogg Opus stdout empty/invalid ({len(stdout_data)} bytes)"
    return [], err_txt or f"ffmpeg exit code {proc.returncode}"


def _build_ffmpeg_opus_attempts(
    ffmpeg_bin: str,
    path: str,
    bitrate: str = "24k",
    tmp_ogg: Optional[str] = None,
    pipe_only: bool = False,
) -> List[Tuple[str, List[str], Optional[str]]]:
    # Primary strategy matches JXE_MusicBOT's proven SILK-WB (toc=0x48 mono) profile,
    # with -compression_level 0 for fast low-CPU encoding.
    is_remote = path.startswith(("http://", "https://"))
    in_prefix = ["-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "3"] if is_remote else []
    attempts: List[Tuple[str, List[str], Optional[str]]] = [
        (
            "libopus_jxe_pipe",
            [
                ffmpeg_bin, "-nostdin", "-loglevel", "error", "-threads", "1",
                *in_prefix, "-i", path,
                "-vn", "-ac", "1", "-ar", "48000",
                "-c:a", "libopus", "-application", "voip", "-frame_duration", "20",
                "-b:a", bitrate, "-cutoff", "8000", "-compression_level", "0",
                "-f", "ogg", "pipe:1",
            ],
            None,
        ),
        (
            "libopus_jxe_compat",
            [
                ffmpeg_bin, "-nostdin", "-loglevel", "error", *in_prefix, "-i", path,
                "-vn", "-ac", "1", "-ar", "48000",
                "-c:a", "libopus", "-application", "voip", "-frame_duration", "20",
                "-b:a", bitrate, "-cutoff", "8000", "-f", "ogg", "pipe:1",
            ],
            None,
        ),
        (
            "libopus_resync_pipe",
            [
                ffmpeg_bin, "-nostdin", "-loglevel", "error", "-fflags", "+discardcorrupt", *in_prefix, "-i", path,
                "-vn", "-ac", "1", "-ar", "48000",
                "-c:a", "libopus", "-application", "voip", "-frame_duration", "20",
                "-b:a", bitrate, "-cutoff", "8000", "-compression_level", "0",
                "-f", "ogg", "pipe:1",
            ],
            None,
        ),
        (
            "libopus_voip_pipe",
            [
                ffmpeg_bin, "-nostdin", "-loglevel", "error", *in_prefix, "-i", path,
                "-vn", "-ac", "1", "-ar", "48000",
                "-c:a", "libopus", "-application", "voip", "-frame_duration", "20",
                "-b:a", bitrate, "-compression_level", "0", "-f", "ogg", "pipe:1",
            ],
            None,
        ),
    ]
    if not pipe_only and tmp_ogg:
        attempts.append((
            "libopus_file",
            [
                ffmpeg_bin, "-nostdin", "-y", "-loglevel", "error", *in_prefix, "-i", path,
                "-vn", "-ac", "1", "-ar", "48000",
                "-c:a", "libopus", "-application", "voip", "-b:a", bitrate,
                "-frame_duration", "20", "-compression_level", "0",
                "-f", "ogg", tmp_ogg,
            ],
            tmp_ogg,
        ))
    return attempts


async def opus_frames_from_file_ex(
    path: str,
    bitrate: str = "24k",
    cancel_check: Optional[Callable[[], bool]] = None,
) -> Tuple[List[bytes], str]:
    is_remote = bool(path and path.startswith(("http://", "https://")))
    if not path or (not is_remote and not os.path.exists(path)):
        msg = f"Audio file not found: {path}"
        print(f"[AUDIO] {msg}", flush=True)
        return [], msg
    if not is_remote and os.path.getsize(path) == 0:
        msg = "Downloaded audio file is empty (0 bytes)."
        print(f"[AUDIO] {msg}", flush=True)
        return [], msg

    ffmpeg_bin, ff_msg = await asyncio.to_thread(_ensure_ffmpeg_available_sync)
    if not ffmpeg_bin:
        print(f"[AUDIO] {ff_msg}", flush=True)
        return [], ff_msg

    if cancel_check and cancel_check():
        return [], "cancelled"

    size_kb = f"{os.path.getsize(path)//1024}KB" if not is_remote else "stream"
    print(f"[AUDIO] Encoding {os.path.basename(path) if not is_remote else path[:60]} ({size_kb})...", flush=True)
    tmp_dir = tempfile.mkdtemp(prefix="jxe_opus_")
    tmp_ogg = os.path.join(tmp_dir, "out.ogg")
    attempts = _build_ffmpeg_opus_attempts(ffmpeg_bin, path, bitrate=bitrate, tmp_ogg=tmp_ogg)

    last_err = ""
    try:
        for name, cmd, out_file in attempts:
            if cancel_check and cancel_check():
                return [], "cancelled"
            if out_file and os.path.exists(out_file):
                try:
                    os.remove(out_file)
                except Exception:
                    pass
            frames, err_txt = await _run_ffmpeg_opus_cmd(
                cmd, output_file=out_file, timeout=240.0, cancel_check=cancel_check
            )
            if err_txt == "cancelled":
                return [], "cancelled"
            if frames:
                toc = frames[0][0] if frames[0] else 0
                is_stereo = bool(toc & 0x04)
                if is_stereo:
                    print(f"[AUDIO] Strategy {name} produced stereo Opus (toc=0x{toc:02X}) — skipping", flush=True)
                    last_err = f"{name} produced stereo Opus"
                    continue
                print(
                    f"[AUDIO] Encoded {len(frames)} Opus frames ({len(frames)*0.02:.1f}s) "
                    f"via {name} | toc=0x{toc:02X} mono",
                    flush=True,
                )
                return frames, ""
            if err_txt:
                last_err = err_txt
                short_err = err_txt.splitlines()[-1][:160]
                print(f"[AUDIO] Strategy {name} failed: {short_err}", flush=True)
    finally:
        shutil.rmtree(tmp_dir, ignore_errors=True)

    short = (last_err.replace("\n", " ").strip() or "unknown error")[-220:]
    low = short.lower()
    if "unknown encoder" in low or "libopus" in low:
        return [], (
            f"FFmpeg libopus নেই ({short})। "
            "Termux: pkg install ffmpeg | VPS: apt install ffmpeg"
        )
    return [], f"FFmpeg Opus encode failed ({ffmpeg_bin}): {short}"


async def opus_frames_from_file(path: str, bitrate: str = "24k") -> List[bytes]:
    frames, _ = await opus_frames_from_file_ex(path, bitrate=bitrate)
    return frames


class VoiceUDP:
    """Dedicated-thread 20ms precision UDP sender/receiver isolated from asyncio event loop jitter."""

    def __init__(self, ip: str, port: int, session: int, idle_silence: bool = True):
        self.ip, self.port, self.session = ip, int(port), int(session)
        self.idle_silence = idle_silence
        self.ssrc = random.getrandbits(32)
        self.start_ts = random.randint(0x10000000, 0x3FFFFFFF)
        self.ts = self.start_ts
        self.seq = random.getrandbits(16)
        self._sock: Optional[socket.socket] = None
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._lock = threading.Lock()
        self._stop_ev = threading.Event()
        self._rx_thread: Optional[threading.Thread] = None
        self._tx_thread: Optional[threading.Thread] = None
        self._running = False
        self.hello_ev = asyncio.Event()
        self.rx_count = 0
        self.peer_rx_count = 0
        self.tx_audio_count = 0
        self.tx_silence_count = 0
        self.last_rx_ts: float = 0.0
        self.last_err: str = ""
        self.queue: Deque[bytes] = deque()
        self.current_title: str = ""
        self._stream_open: bool = False
        self._stream_id: int = 0

    @property
    def is_running(self) -> bool:
        return self._running and self._sock is not None and not self._stop_ev.is_set()

    def has_audio(self) -> bool:
        with self._lock:
            return bool(self.queue) or self._stream_open

    def start_streaming_track(
        self,
        initial_frames: List[bytes],
        title: str = "",
        stream_open: bool = True,
    ) -> int:
        with self._lock:
            self._stream_id += 1
            sid = self._stream_id
            self.queue.clear()
            if initial_frames:
                self.queue.extend(initial_frames)
            self.current_title = title
            self._stream_open = bool(stream_open)
            return sid

    def append_frames(self, frames: List[bytes], stream_id: Optional[int] = None) -> bool:
        if not frames:
            return True
        with self._lock:
            if self._stop_ev.is_set():
                return False
            if stream_id is not None and stream_id != self._stream_id:
                return False
            self.queue.extend(frames)
            return True

    def finish_streaming(self, stream_id: Optional[int] = None) -> None:
        finished = ""
        with self._lock:
            if stream_id is not None and stream_id != self._stream_id:
                return
            self._stream_open = False
            if not self.queue and self.current_title:
                finished = self.current_title
                self.current_title = ""
        if finished:
            print(
                f"[VOICE UDP] Track finished: {finished} "
                f"(tx_audio={self.tx_audio_count}, rx={self.rx_count})",
                flush=True,
            )

    def set_track(self, frames: List[bytes], title: str = "") -> None:
        self.start_streaming_track(frames, title=title, stream_open=False)

    def _rx_loop(self) -> None:
        while not self._stop_ev.is_set():
            sock = self._sock
            if sock is None:
                break
            try:
                data, _addr = sock.recvfrom(4096)
            except (socket.timeout, ConnectionResetError, ConnectionRefusedError, InterruptedError):
                continue
            except OSError as exc:
                if not self._stop_ev.is_set():
                    self.last_err = str(exc)
                break
            if not data:
                continue
            self.rx_count += 1
            self.last_rx_ts = time.monotonic()
            if data[:1] == b"\x71":
                first_hello = not self.hello_ev.is_set()
                if self._loop and not self._loop.is_closed():
                    self._loop.call_soon_threadsafe(self.hello_ev.set)
                else:
                    self.hello_ev.set()
                if first_hello or self.rx_count <= 3:
                    print(f"[UDP] RX hello echo OK ({len(data)}B)", flush=True)
                continue
            if len(data) >= 16 and data[0] == 0x41:
                ssrc, sess = struct.unpack(">II", data[8:16])
                if ssrc != self.ssrc and sess != self.session:
                    self.peer_rx_count += 1
                    if len(data) > 17 and (self.peer_rx_count <= 3 or self.peer_rx_count % 100 == 1):
                        print(f"[UDP] RX peer speech from sess={sess} ssrc={ssrc:08x} ({len(data)-16}B)", flush=True)

    async def hello(self, tries: int = 3, wait: float = 1.0) -> bool:
        self._loop = asyncio.get_running_loop()
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        for opt in (socket.SO_SNDBUF, socket.SO_RCVBUF):
            try:
                sock.setsockopt(socket.SOL_SOCKET, opt, 262144)
            except OSError:
                pass
        sock.bind(("0.0.0.0", 0))
        sock.settimeout(0.25)
        self._sock = sock
        self._stop_ev.clear()
        self._running = True
        self._rx_thread = threading.Thread(
            target=self._rx_loop,
            name=f"jxe_udp_rx_{self.session}",
            daemon=True,
        )
        self._rx_thread.start()

        pkt = built_udp_hello(self.session)
        target = (self.ip, self.port)
        for _ in range(tries):
            if self._sock is not None and not self._stop_ev.is_set():
                try:
                    self._sock.sendto(pkt, target)
                    print(f"[UDP] TX hello -> {self.ip}:{self.port} (session={self.session})", flush=True)
                except OSError as exc:
                    self.last_err = str(exc)
                    print(f"[VOICE UDP ERR] {exc}", flush=True)
            try:
                await asyncio.wait_for(self.hello_ev.wait(), wait)
                return True
            except asyncio.TimeoutError:
                pass
        print(
            f"[VOICE UDP WARN] Hello echo timeout from {self.ip}:{self.port} (rx={self.rx_count})! "
            "Outbound UDP may be blocked or NAT-dropped.",
            flush=True,
        )
        return False

    def start_stream(self) -> None:
        if self._tx_thread is None or not self._tx_thread.is_alive():
            self._tx_thread = threading.Thread(
                target=self._tx_loop,
                name=f"jxe_udp_tx_{self.session}",
                daemon=True,
            )
            self._tx_thread.start()

    def _tx_loop(self) -> None:
        frame_dur = 0.02
        nxt = time.perf_counter()
        target = (self.ip, self.port)
        try:
            while not self._stop_ev.is_set():
                sock = self._sock
                if sock is None:
                    break
                frame: Optional[bytes] = None
                is_audio = False
                finished_title = ""
                q_rem = 0
                with self._lock:
                    if self.queue:
                        frame = self.queue.popleft()
                        q_rem = len(self.queue)
                        is_audio = True
                        if q_rem == 0 and not self._stream_open and self.current_title:
                            finished_title = self.current_title
                            self.current_title = ""
                    elif self.idle_silence:
                        frame = UDP_SILENCE

                if frame is not None:
                    pkt = built_udp_audio(self.seq, self.ts, self.session, frame, self.ssrc)
                    try:
                        sock.sendto(pkt, target)
                    except (BlockingIOError, InterruptedError, ConnectionResetError, ConnectionRefusedError):
                        pass
                    except OSError as exc:
                        if not self._stop_ev.is_set():
                            self.last_err = str(exc)
                            print(f"[VOICE UDP ERR] {exc}", flush=True)
                    self.seq = (self.seq + 1) & 0xFFFF
                    self.ts = (self.ts + 960) & 0xFFFFFFFF
                    if is_audio:
                        self.tx_audio_count += 1
                        if self.tx_audio_count % 250 == 1:
                            print(
                                f"[UDP] TX speech #{self.tx_audio_count} ({len(frame)}B, q={q_rem}, rx={self.rx_count})",
                                flush=True,
                            )
                        if finished_title:
                            print(
                                f"[VOICE UDP] Track finished: {finished_title} "
                                f"(tx_audio={self.tx_audio_count}, rx={self.rx_count})",
                                flush=True,
                            )
                    else:
                        self.tx_silence_count += 1

                nxt += frame_dur
                now = time.perf_counter()
                rem = nxt - now
                if rem > 0.002:
                    if self._stop_ev.wait(rem - 0.0015):
                        break
                while not self._stop_ev.is_set():
                    now2 = time.perf_counter()
                    left = nxt - now2
                    if left <= 0:
                        # Clamp big OS hiccups without bursting caught-up frames back-to-back
                        if left < -0.04:
                            nxt = now2
                        break
                    if left > 0.0006:
                        time.sleep(0.0003)
        except Exception as exc:
            self.last_err = str(exc)
            print(f"[VOICE UDP] Stream error: {exc}", flush=True)

    def stop_audio(self) -> None:
        with self._lock:
            self._stream_id += 1
            self._stream_open = False
            self.queue.clear()
            self.current_title = ""

    async def stop(self) -> None:
        self._running = False
        self._stop_ev.set()
        with self._lock:
            self._stream_id += 1
            self._stream_open = False
            self.queue.clear()
            self.current_title = ""
        sock = self._sock
        self._sock = None
        if sock is not None:
            try:
                sock.close()
            except Exception:
                pass
        for t in (self._tx_thread, self._rx_thread):
            if t and t.is_alive():
                await asyncio.to_thread(t.join, 1.0)
        self._tx_thread = None
        self._rx_thread = None


async def send_voice_server(chat_id: str, region: str = "BD", timeout: float = 8.0) -> Optional[Dict[int, Any]]:
    pkt = built_voice_server_packet(chat_id, region)
    for host, port in VOICE_DISPATCHERS:
        writer = None
        try:
            reader, writer = await asyncio.wait_for(asyncio.open_connection(host, port), timeout=timeout)
            writer.write(pkt[:4])
            await writer.drain()
            writer.write(pkt[4:])
            await writer.drain()
            hdr = await asyncio.wait_for(reader.readexactly(4), timeout=timeout)
            n = struct.unpack(">I", hdr)[0]
            if 0 < n < 65535:
                body = await asyncio.wait_for(reader.readexactly(n), timeout=timeout)
                return _pb_decode_nested(body)
        except Exception as exc:
            print(f"[VOICE] Dispatcher {host}:{port} err: {exc}", flush=True)
        finally:
            if writer:
                writer.close()
                try:
                    await writer.wait_closed()
                except Exception:
                    pass
    return None


# ── HTTP Social/API Helpers (Bio, Emote, Friend Accept, Groq AI) ──────────────
def api_change_bio(sess: AuthSession, bio_text: str) -> Tuple[bool, int]:
    pb = pb_encode({5: "", 6: "", 8: str(bio_text), 9: 1, 11: "", 12: "", 16: ""})
    st, _ = _http_post(f"{sess.server_url}/UpdateSocialBasicInfo", aes_encrypt_cbc(pb), unity_headers(sess.jwt_token))
    return st == 200, st


def api_choose_emote(sess: AuthSession, emote_id: int) -> Tuple[bool, int]:
    pb = pb_encode({6: {1: 1, 2: int(emote_id)}})
    enc = aes_encrypt_cbc(pb)
    bases: List[str] = []
    for cand in (
        sess.server_url,
        "https://clientbp.ggblueshark.com",
        "https://clientbp.common.ggbluefox.com",
        *LOGIN_BASE_URLS,
    ):
        b = str(cand or "").strip().rstrip("/")
        if b and b not in bases:
            bases.append(b)
    paths = ("/ChooseEmote", "/UpdateEmote", "/SetEmote", "/EquipEmote")
    last_st = 404
    for base in bases:
        host = urllib.parse.urlparse(base).netloc
        hdrs = unity_headers(sess.jwt_token)
        if host:
            hdrs["Host"] = host
        for path in paths:
            if base != bases[0] and path != "/ChooseEmote":
                continue
            try:
                st, _ = _http_post(f"{base}{path}", enc, hdrs, timeout=8)
                last_st = st
                if st == 200:
                    return True, st
                if st not in (404, 405, 0):
                    return False, st
            except Exception:
                pass
    return False, last_st


def api_accept_friend(sess: AuthSession, target_uid: int) -> Tuple[bool, int]:
    pb = pb_encode({1: int(target_uid), 2: int(sess.account_id)})
    hdrs = unity_headers(sess.jwt_token)
    hdrs["Host"] = urllib.parse.urlparse(sess.server_url).netloc
    try:
        st, resp = _http_post(f"{sess.server_url}/ConfirmFriendRequest", aes_encrypt_cbc(pb), hdrs)
        if st == 200:
            nick = ""
            if resp:
                try:
                    info = decode_pb(resp)
                    nick = _pb_str(info, 3)
                except Exception:
                    pass
            print(f"[FRIEND ACCEPT] uid={target_uid} ({nick or 'ok'}) HTTP 200", flush=True)
            return True, st
        print(f"[FRIEND ACCEPT ERR] uid={target_uid} HTTP {st} body={resp[:120]!r}", flush=True)
        return False, st
    except Exception as exc:
        print(f"[FRIEND ACCEPT ERR] uid={target_uid}: {exc}", flush=True)
        return False, 0


def api_get_friend_requests_diag(sess: AuthSession) -> Tuple[List[int], int, bytes]:
    """Fetch pending incoming friend request UIDs via POST /GetFriendRequestList (with raw diagnostics)."""
    hdrs = unity_headers(sess.jwt_token)
    hdrs["Host"] = urllib.parse.urlparse(sess.server_url).netloc
    try:
        st, resp = _http_post(f"{sess.server_url}/GetFriendRequestList", aes_encrypt_cbc(b""), hdrs)
        if st != 200 or not resp:
            if st != 200:
                print(f"[FRIEND LIST ERR] HTTP {st} body={resp[:80]!r}", flush=True)
            return [], st, resp
        uids: List[int] = []
        seen: Set[int] = set()

        def _add_uid(val: int) -> None:
            if 100000 <= val <= 999_999_999_999 and val != sess.account_id and val not in seen:
                seen.add(val)
                uids.append(val)

        for fn, wt, val in decode_pb_list(resp):
            if fn in (1, 2, 3, 4, 5, 6, 7) and wt == "bytes":
                item = decode_pb(bytes(val))
                uid = _pb_int(item, 1)
                if uid >= 100000:
                    _add_uid(uid)
                else:
                    # Check one level deeper (e.g. wrapper message {1: {1: uid}})
                    for sfn, swt, sval in decode_pb_list(bytes(val)):
                        if swt == "bytes" and sfn in (1, 2, 3):
                            sub_uid = _pb_int(decode_pb(bytes(sval)), 1)
                            if sub_uid >= 100000:
                                _add_uid(sub_uid)
            elif fn in (1, 2) and wt == "varint":
                _add_uid(int(val))

        if resp and not uids:
            print(f"[FRIEND LIST RAW] HTTP {st} len={len(resp)} hex={resp[:64].hex()}", flush=True)
        return uids, st, resp
    except Exception as exc:
        print(f"[FRIEND LIST ERR] {exc}", flush=True)
        return [], 0, b""


def api_get_friend_requests(sess: AuthSession) -> List[int]:
    uids, _, _ = api_get_friend_requests_diag(sess)
    return uids


def _yt_http_search_sync(query: str, limit: int = 5) -> List[Dict[str, str]]:
    """Zero-dependency YouTube search fallback using ytInitialData JSON."""
    url = f"https://www.youtube.com/results?search_query={urllib.parse.quote(query)}"
    req = urllib.request.Request(
        url,
        headers={
            "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
            "Accept-Language": "en-US,en;q=0.9",
        },
    )
    html = urllib.request.urlopen(req, timeout=12).read().decode("utf-8", "ignore")
    m = re.search(r"var ytInitialData = (\{.*?\});</script>", html)
    if not m:
        m = re.search(r'ytInitialData"\s*:\s*(\{.*?\})\s*;\s*</script>', html)
    if not m:
        return []
    data = json.loads(m.group(1))
    vod_items: List[Dict[str, str]] = []
    live_items: List[Dict[str, str]] = []
    seen_ids: Set[str] = set()

    def _walk(obj: Any) -> None:
        if len(vod_items) >= limit:
            return
        if isinstance(obj, dict):
            vr = obj.get("videoRenderer")
            if isinstance(vr, dict):
                vid = str(vr.get("videoId") or "").strip()
                runs = (vr.get("title") or {}).get("runs") or []
                title = "".join(str(r.get("text") or "") for r in runs).strip()
                dur = str((vr.get("lengthText") or {}).get("simpleText") or "").strip()
                is_live = not dur or dur.upper() == "LIVE"
                if vid and title and vid not in seen_ids:
                    seen_ids.add(vid)
                    entry = {
                        "id": vid,
                        "title": title,
                        "url": f"https://www.youtube.com/watch?v={vid}",
                        "duration": dur or "LIVE",
                    }
                    if is_live:
                        live_items.append(entry)
                    else:
                        vod_items.append(entry)
                return
            for v in obj.values():
                _walk(v)
        elif isinstance(obj, list):
            for it in obj:
                _walk(it)

    _walk(data)
    return vod_items[:limit] if vod_items else live_items[:limit]


def _default_cookies_save_path() -> Path:
    script_dir = Path(__file__).resolve().parent
    env_path = os.environ.get("YT_COOKIES_FILE", "").strip()
    if env_path:
        return Path(env_path)
    try:
        if os.access(script_dir, os.W_OK):
            return script_dir / "cookies.txt"
    except Exception:
        pass
    return Path("cookies.txt")


def _find_yt_cookies_file(explicit_path: Optional[str] = None) -> Optional[str]:
    candidates: List[Path] = []
    for raw in (explicit_path or "", os.environ.get("YT_COOKIES_FILE", "")):
        p = raw.strip()
        if p:
            candidates.append(Path(p))
    script_dir = Path(__file__).resolve().parent
    for name in ("cookies.txt", "youtube_cookies.txt"):
        candidates.append(Path(name))
        candidates.append(script_dir / name)

    seen: Set[str] = set()
    for cand in candidates:
        try:
            resolved = str(cand.resolve())
        except Exception:
            resolved = str(cand)
        if resolved in seen:
            continue
        seen.add(resolved)
        try:
            if cand.is_file() and cand.stat().st_size > 0:
                return str(cand)
        except Exception:
            continue
    return None


def _is_netscape_cookies_text(text: str) -> bool:
    if not text:
        return False
    low = text.lower()
    if "netscape http cookie file" in low:
        return True
    tab_cookie_lines = 0
    for line in text.splitlines():
        s = line.strip()
        if not s or s.startswith("#"):
            continue
        parts = s.split("\t")
        if len(parts) >= 7 and ("youtube" in parts[0].lower() or "google" in parts[0].lower()):
            tab_cookie_lines += 1
            if tab_cookie_lines >= 1:
                return True
    return False


def _is_yt_cookies_error(err_text: str) -> bool:
    low = (err_text or "").lower()
    markers = (
        "sign in to confirm",
        "not a bot",
        "how-do-i-pass-cookies",
        "exporting-youtube-cookies",
        "use --cookies",
        "login_required",
        "age-restricted",
        "cookies are no longer valid",
        "rotated in the browser",
    )
    return any(m in low for m in markers)


def _is_youtube_url(url: str) -> bool:
    low = (url or "").lower()
    return "youtube.com" in low or "youtu.be" in low


def _extract_youtube_id(url: str) -> str:
    if not url:
        return ""
    patterns = (
        r"(?:v=|/v/|/embed/|/shorts/|youtu\.be/)([A-Za-z0-9_-]{11})",
    )
    for pat in patterns:
        m = re.search(pat, url)
        if m:
            return m.group(1)
    return ""


def _yt_oembed_title_sync(url: str) -> str:
    try:
        oembed_url = f"https://www.youtube.com/oembed?url={urllib.parse.quote(url, safe='')}&format=json"
        req = urllib.request.Request(
            oembed_url,
            headers={"User-Agent": "Mozilla/5.0"},
        )
        with urllib.request.urlopen(req, timeout=8) as resp:
            data = json.loads(resp.read().decode("utf-8", "ignore"))
        return str(data.get("title") or "").strip()
    except Exception:
        return ""


_SEARCH_NOISE_WORDS = frozenset({
    "official", "video", "audio", "lyric", "lyrics", "hd", "4k", "8k", "full",
    "song", "music", "track", "copyright", "free", "announcement", "status",
    "visualizer", "mv", "ncs", "release", "new", "by", "ft", "feat", "the", "a",
})

_UNDESIRABLE_RESULT_WORDS = frozenset({
    "karaoke", "instrumental", "ringtone", "8d", "slowed", "reverb", "nightcore",
    "acapella", "tutorial", "reaction", "podcast", "interview", "episode",
})

_EXTENDED_MIX_WORDS = frozenset({
    "mix", "nonstop", "hour", "lofi", "jukebox", "playlist", "mashup", "medley",
})


def _clean_search_query(raw: str) -> str:
    """Clean YouTube/track titles into crisp music search queries while preserving Bengali/Unicode letters."""
    s = str(raw or "").strip()
    if not s:
        return ""
    s = re.sub(r"[\U00010000-\U0010FFFF\u2600-\u27BF\u2300-\u23FF]+", " ", s)
    s = re.sub(
        r"\([^)]*(?:official|lyric|audio|video|hd|4k|8k|full\s*song|copyright|status|announcement)[^)]*\)",
        " ",
        s,
        flags=re.I,
    )
    s = re.sub(
        r"\[[^\]]*(?:official|lyric|audio|video|hd|4k|8k|full\s*song|copyright|status|announcement)[^\]]*\]",
        " ",
        s,
        flags=re.I,
    )
    s = re.sub(r"\bno\.\s*\d+\b", " ", s, flags=re.I)
    if "|" in s:
        parts = [p.strip() for p in s.split("|") if p.strip()]
        if parts:
            s = parts[0]
    s = re.sub(r"\b(?:official(?:\s+(?:music\s+)?(?:video|audio))?|lyric\s+video|copyright\s+free|announcement)\b", " ", s, flags=re.I)
    s = re.sub(r"[\"'`•★☆♪♫🔥✅❌]+", " ", s)
    s = re.sub(r"\s+", " ", s).strip(" -|/,.")
    return s[:72].strip()


def _tokenize_title_words(text: str) -> List[str]:
    cleaned = re.sub(r"[\U00010000-\U0010FFFF\u2600-\u27BF\u2300-\u23FF]", " ", str(text or "").lower())
    cleaned = re.sub(r"[\(\)\[\]\{\}\-_\/|\\.,:;!?\"'~`@#$%^&*+=]+", " ", cleaned)
    return [tok for tok in cleaned.split() if len(tok) >= 2]


def _score_fallback_match(
    query: str,
    cand_title: str,
    artist: str = "",
    duration_sec: float = 0.0,
) -> Tuple[bool, float]:
    """Verify fallback candidate genuinely matches the requested song."""
    q_toks = [t for t in _tokenize_title_words(query) if t not in _SEARCH_NOISE_WORDS]
    if not q_toks:
        q_toks = _tokenize_title_words(query)
    c_toks = set(_tokenize_title_words(f"{cand_title} {artist}"))
    if not q_toks or not c_toks:
        return False, 0.0

    q_set = set(q_toks)
    if duration_sec > 0:
        if duration_sec < 18.0:
            return False, 0.0
        if duration_sec > 1200.0 and not (q_set & _EXTENDED_MIX_WORDS):
            return False, 0.0

    for bad in _UNDESIRABLE_RESULT_WORDS:
        if bad in c_toks and bad not in q_set:
            return False, 0.0

    matched = sum(1 for t in q_set if t in c_toks)
    overlap = matched / max(1, len(q_set))
    min_overlap = 1.0 if len(q_set) == 1 else (0.5 if len(q_set) == 2 else 0.45)
    if overlap < min_overlap:
        return False, 0.0

    score = overlap * 100.0
    low_q = " ".join(q_toks)
    low_c = f"{cand_title} {artist}".lower()
    if low_q and low_q in low_c:
        score += 35.0
    if any(r in c_toks and r not in q_set for r in ("remix", "cover", "live", "parody", "slowed")):
        score -= 12.0
    return True, score


def _http_get_json_sync(url: str, timeout: int = 8) -> Any:
    hdrs = {
        "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        "Accept": "application/json,text/plain,*/*",
    }
    req = urllib.request.Request(url, headers=hdrs, method="GET")
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    with urllib.request.urlopen(req, timeout=timeout, context=ctx) as resp:
        raw = resp.read()
        if raw.startswith(b"\x1f\x8b"):
            raw = gzip.decompress(raw)
        return json.loads(raw.decode("utf-8", errors="ignore"))


def _download_http_audio_sync(audio_url: str, out_path: str, timeout: int = 35) -> Tuple[bool, str]:
    hdrs = {
        "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
        "Accept": "*/*",
    }
    req = urllib.request.Request(audio_url, headers=hdrs, method="GET")
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    try:
        with urllib.request.urlopen(req, timeout=timeout, context=ctx) as resp:
            ctype = (resp.headers.get("Content-Type") or "").lower()
            if "text/html" in ctype or "application/json" in ctype:
                return False, f"non-audio content-type: {ctype}"
            total = 0
            max_bytes = 35 * 1024 * 1024
            with open(out_path, "wb") as fp:
                while True:
                    chunk = resp.read(65536)
                    if not chunk:
                        break
                    fp.write(chunk)
                    total += len(chunk)
                    if total > max_bytes:
                        return False, "audio file exceeds 35MB limit"
        if total < 8192:
            return False, f"file too small ({total} bytes)"
        return True, ""
    except Exception as exc:
        return False, str(exc)


def _download_hls_audio_sync(m3u8_url: str, out_path: str, timeout: int = 35) -> Tuple[bool, str]:
    """Pure-Python HLS VOD audio downloader (works even when static ffmpeg lacks TLS)."""
    hdrs = {
        "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
        "Accept": "*/*",
    }
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    try:
        with urllib.request.urlopen(urllib.request.Request(m3u8_url, headers=hdrs), timeout=10, context=ctx) as r:
            m3u8_txt = r.read().decode("utf-8", errors="ignore")
        seg_urls: List[str] = []
        m_map = re.search(r'#EXT-X-MAP:URI="([^"]+)"', m3u8_txt)
        if m_map:
            seg_urls.append(urllib.parse.urljoin(m3u8_url, m_map.group(1)))
        for line in m3u8_txt.splitlines():
            s = line.strip()
            if not s or s.startswith("#"):
                continue
            seg_urls.append(urllib.parse.urljoin(m3u8_url, s))
        if not seg_urls:
            return False, "empty HLS playlist"
        deadline = time.monotonic() + timeout
        total = 0
        with open(out_path, "wb") as fp:
            for s_url in seg_urls:
                if time.monotonic() > deadline:
                    return False, "HLS download timed out"
                with urllib.request.urlopen(urllib.request.Request(s_url, headers=hdrs), timeout=10, context=ctx) as sr:
                    data = sr.read()
                fp.write(data)
                total += len(data)
                if total > 35 * 1024 * 1024:
                    return False, "HLS file exceeds 35MB"
        if total < 8192:
            return False, f"HLS too small ({total}B)"
        return True, ""
    except Exception as exc:
        return False, f"hls: {str(exc)[:90]}"


_PIPED_FAIL_UNTIL: Dict[str, float] = {}


def _download_via_piped_sync(video_id: str, tmp_dir: str) -> Tuple[Optional[str], str]:
    if not video_id:
        return None, "no video_id"
    instances = (
        "https://pipedapi.kavin.rocks",
        "https://pipedapi.adminforge.de",
        "https://pipedapi.ducks.party",
        "https://api.piped.private.coffee",
    )
    now = time.monotonic()
    active = [b for b in instances if now >= _PIPED_FAIL_UNTIL.get(b, 0.0)]
    if not active:
        active = list(instances)

    from concurrent.futures import ThreadPoolExecutor, as_completed

    def _probe(base: str) -> Tuple[str, Optional[Dict[str, Any]], str]:
        try:
            data = _http_get_json_sync(f"{base}/streams/{video_id}", timeout=4)
            streams = data.get("audioStreams") if isinstance(data, dict) else None
            if not isinstance(streams, list) or not streams:
                _PIPED_FAIL_UNTIL[base] = time.monotonic() + 240.0
                return base, None, f"{base}: no audioStreams"
            valid = [s for s in streams if isinstance(s, dict) and s.get("url")]
            if not valid:
                _PIPED_FAIL_UNTIL[base] = time.monotonic() + 240.0
                return base, None, f"{base}: empty stream urls"
            valid.sort(key=lambda s: (
                0 if "m4a" in str(s.get("format") or "").lower() or "mp4" in str(s.get("mimeType") or "").lower() else 1,
                -int(s.get("bitrate") or 0),
            ))
            return base, valid[0], ""
        except Exception as exc:
            _PIPED_FAIL_UNTIL[base] = time.monotonic() + 240.0
            return base, None, f"{base}: {str(exc)[:80]}"

    last_err = "no piped instances reachable"
    chosen_base = ""
    chosen_stream: Optional[Dict[str, Any]] = None
    with ThreadPoolExecutor(max_workers=len(active)) as pool:
        futs = [pool.submit(_probe, b) for b in active]
        for fut in as_completed(futs, timeout=5.5):
            try:
                base, st_obj, err = fut.result()
                if st_obj is not None:
                    chosen_base, chosen_stream = base, st_obj
                    break
                if err:
                    last_err = err
            except Exception:
                pass

    if chosen_stream is None:
        return None, last_err

    ext = (
        "m4a"
        if "mp4" in str(chosen_stream.get("mimeType") or "").lower()
        or "m4a" in str(chosen_stream.get("format") or "").lower()
        else "webm"
    )
    out_path = os.path.join(tmp_dir, f"piped_track.{ext}")
    ok, dl_err = _download_http_audio_sync(str(chosen_stream["url"]), out_path, timeout=25)
    if ok:
        return out_path, ""
    return None, f"{chosen_base}: {dl_err}"


_SC_CLIENT_CACHE: Dict[str, Any] = {"id": "", "ts": 0.0}
_SC_CLIENT_LOCK = threading.Lock()


def _get_soundcloud_client_id_sync() -> str:
    now = time.monotonic()
    with _SC_CLIENT_LOCK:
        if _SC_CLIENT_CACHE["id"] and (now - float(_SC_CLIENT_CACHE["ts"])) < 3600.0:
            return str(_SC_CLIENT_CACHE["id"])
        ctx = ssl.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        hdrs = {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"}
        try:
            with urllib.request.urlopen(urllib.request.Request("https://soundcloud.com/search/sounds?q=music", headers=hdrs), timeout=6, context=ctx) as r:
                html = r.read().decode("utf-8", errors="ignore")
            scripts = re.findall(r"https://a-v2\.sndcdn\.com/assets/[^\"'\s>]+\.js", html)
            for sc_js in reversed(scripts[-5:]):
                try:
                    with urllib.request.urlopen(urllib.request.Request(sc_js, headers=hdrs), timeout=5, context=ctx) as jr:
                        js = jr.read().decode("utf-8", errors="ignore")
                    m = re.search(r'client_id\s*:\s*"([A-Za-z0-9]{20,40})"', js)
                    if m:
                        _SC_CLIENT_CACHE["id"] = m.group(1)
                        _SC_CLIENT_CACHE["ts"] = time.monotonic()
                        return m.group(1)
                except Exception:
                    continue
        except Exception:
            pass
    return ""


def _download_via_soundcloud_api_sync(query: str, tmp_dir: str) -> Tuple[Optional[str], str, str]:
    """Zero-ytdlp SoundCloud search + direct MP3 / HLS download or stream URL."""
    cid = _get_soundcloud_client_id_sync()
    if not cid:
        return None, "", "sc client_id unavailable"
    try:
        q_enc = urllib.parse.quote(query)
        s_url = f"https://api-v2.soundcloud.com/search/tracks?q={q_enc}&client_id={cid}&limit=6"
        data = _http_get_json_sync(s_url, timeout=8)
        col = data.get("collection") if isinstance(data, dict) else None
        if not isinstance(col, list) or not col:
            return None, "", "no match"

        ranked: List[Tuple[float, Dict[str, Any], Dict[str, Any]]] = []
        for tr in col:
            if not isinstance(tr, dict):
                continue
            trans = ((tr.get("media") or {}).get("transcodings") or [])
            if not isinstance(trans, list) or not trans:
                continue
            dur_s = float(tr.get("duration") or 0.0) / 1000.0
            full_dur_s = float(tr.get("full_duration") or dur_s * 1000.0) / 1000.0
            policy = str(tr.get("policy") or "").upper()
            is_snip = (policy == "SNIP") or (full_dur_s > 60.0 and dur_s <= 35.0)
            artist = str(((tr.get("user") or {}).get("username") or "")).strip()
            t_title = str(tr.get("title") or "").strip()
            ok_m, score = _score_fallback_match(query, t_title, artist=artist, duration_sec=dur_s)
            if not ok_m:
                continue
            full_trans = [
                t for t in trans
                if isinstance(t, dict)
                and t.get("url")
                and not t.get("snipped")
                and "/preview/" not in str(t.get("url") or "").lower()
            ]
            cand_trans = full_trans if full_trans else (
                [t for t in trans if isinstance(t, dict) and t.get("url")]
            )
            prog = [t for t in cand_trans if ((t.get("format") or {}).get("protocol") == "progressive")]
            hls = [t for t in cand_trans if ((t.get("format") or {}).get("protocol") == "hls")]
            chosen = prog[0] if prog else (hls[0] if hls else None)
            if chosen is None:
                continue
            if is_snip or chosen.get("snipped") or "/preview/" in str(chosen.get("url") or "").lower():
                score -= 60.0
            elif prog:
                score += 8.0
            ranked.append((score, tr, chosen))

        if not ranked:
            return None, "", "no relevant sc match"
        ranked.sort(key=lambda x: -x[0])

        last_err = "sc stream failed"
        ffmpeg_bin = _resolve_ffmpeg_bin()
        can_https = bool(ffmpeg_bin and _ffmpeg_supports_https(ffmpeg_bin))

        for _, tr, chosen in ranked[:3]:
            t_title = str(tr.get("title") or query).strip()
            proto = str((chosen.get("format") or {}).get("protocol") or "")
            try:
                uinfo = _http_get_json_sync(f"{chosen['url']}?client_id={cid}", timeout=6)
                dl_url = str((uinfo or {}).get("url") or "").strip()
            except Exception as exc:
                last_err = f"sc resolve: {str(exc)[:60]}"
                continue
            if not dl_url.startswith("http"):
                continue
            if proto == "progressive":
                out_path = os.path.join(tmp_dir, "sc_track.mp3")
                ok, dl_err = _download_http_audio_sync(dl_url, out_path, timeout=25)
                if ok:
                    return out_path, t_title, ""
                last_err = dl_err
            else:
                # For HLS: stream direct URL if ffmpeg supports https (starts in <1s!), else download HLS in Python
                if can_https:
                    return dl_url, t_title, ""
                out_path = os.path.join(tmp_dir, "sc_track.m4a")
                ok, hls_err = _download_hls_audio_sync(dl_url, out_path, timeout=30)
                if ok:
                    return out_path, t_title, ""
                last_err = hls_err
        return None, "", last_err
    except Exception as exc:
        return None, "", f"sc: {str(exc)[:80]}"


def _jiosaavn_des_decrypt(enc_b64: str) -> str:
    import base64
    from Crypto.Cipher import DES  # type: ignore

    cipher = DES.new(b"38346591", DES.MODE_ECB)
    raw = cipher.decrypt(base64.b64decode(enc_b64.strip()))
    pad = raw[-1]
    if 1 <= pad <= 8:
        raw = raw[:-pad]
    url = raw.decode("utf-8", errors="ignore").strip()
    if "_96." in url:
        url = url.replace("_96.", "_160.")
    return url


def _download_via_jiosaavn_sync(query: str, tmp_dir: str) -> Tuple[Optional[str], str, str]:
    q_enc = urllib.parse.quote(query)
    last_err = "no match"
    # 1) Official JioSaavn JSON search endpoint + DES URL decrypt (with relevance filter)
    try:
        api_url = (
            "https://www.jiosaavn.com/api.php?__call=search.getResults"
            f"&q={q_enc}&_format=json&_marker=0&api_version=4&ctx=web6dot0&n=6&p=1"
        )
        data = _http_get_json_sync(api_url, timeout=8)
        results = data.get("results") if isinstance(data, dict) else None
        if isinstance(results, list):
            ranked: List[Tuple[float, Dict[str, Any], str]] = []
            for item in results:
                if not isinstance(item, dict):
                    continue
                more = item.get("more_info") if isinstance(item.get("more_info"), dict) else {}
                enc_url = str(more.get("encrypted_media_url") or "").strip()
                if not enc_url:
                    continue
                song_title = str(item.get("title") or "").replace("&quot;", '"').strip()
                artist = str(more.get("music") or item.get("subtitle") or "").strip()
                try:
                    dur_s = float(more.get("duration") or 0)
                except Exception:
                    dur_s = 0.0
                ok_m, score = _score_fallback_match(query, song_title, artist=artist, duration_sec=dur_s)
                if not ok_m:
                    continue
                ranked.append((score, item, enc_url))
            ranked.sort(key=lambda x: -x[0])
            for _, item, enc_url in ranked[:2]:
                try:
                    dl_url = _jiosaavn_des_decrypt(enc_url)
                except Exception as exc:
                    last_err = f"des: {exc}"
                    continue
                if not dl_url.startswith("http"):
                    continue
                out_path = os.path.join(tmp_dir, "saavn_track.mp4")
                ok, dl_err = _download_http_audio_sync(dl_url, out_path, timeout=25)
                if ok:
                    song_title = str(item.get("title") or query).replace("&quot;", '"').strip()
                    return out_path, song_title, ""
                last_err = dl_err
            if results and not ranked:
                last_err = "no relevant saavn match"
    except Exception as exc:
        last_err = f"jiosaavn: {str(exc)[:80]}"

    return None, "", last_err


def _download_via_audius_sync(query: str, tmp_dir: str) -> Tuple[Optional[str], str, str]:
    try:
        q_enc = urllib.parse.quote(query)
        api_url = f"https://discoveryprovider.audius.co/v1/tracks/search?query={q_enc}&app_name=jxemusic"
        data = _http_get_json_sync(api_url, timeout=8)
        items = data.get("data") if isinstance(data, dict) else None
        if not isinstance(items, list) or not items:
            return None, "", "no match"
        ranked: List[Tuple[float, Dict[str, Any]]] = []
        for item in items[:6]:
            if not isinstance(item, dict) or not item.get("id"):
                continue
            song_title = str(item.get("title") or "").strip()
            artist = str(((item.get("user") or {}).get("name") or "")).strip()
            dur_s = float(item.get("duration") or 0)
            ok_m, score = _score_fallback_match(query, song_title, artist=artist, duration_sec=dur_s)
            if ok_m:
                ranked.append((score, item))
        if not ranked:
            return None, "", "no relevant audius match"
        ranked.sort(key=lambda x: -x[0])
        for _, item in ranked[:2]:
            tid = str(item["id"]).strip()
            stream_url = f"https://discoveryprovider.audius.co/v1/tracks/{tid}/stream?app_name=jxemusic"
            out_path = os.path.join(tmp_dir, "audius_track.mp3")
            ok, dl_err = _download_http_audio_sync(stream_url, out_path, timeout=25)
            if ok:
                song_title = str(item.get("title") or query).strip()
                return out_path, song_title, ""
            last_err = dl_err
        return None, "", locals().get("last_err", "download failed")
    except Exception as exc:
        return None, "", f"audius: {str(exc)[:80]}"


_YTDLP_LOCK = threading.Lock()


def _resolve_ytdlp_cmd() -> Optional[List[str]]:
    yt_bin = shutil.which("yt-dlp")
    if yt_bin:
        return [yt_bin]
    for cand in (
        os.path.expanduser("~/.local/bin/yt-dlp"),
        "/usr/local/bin/yt-dlp",
    ):
        if os.path.isfile(cand) and os.access(cand, os.X_OK):
            return [cand]
    _refresh_python_paths()
    try:
        import importlib.util
        if importlib.util.find_spec("yt_dlp") is not None:
            return [sys.executable, "-m", "yt_dlp"]
    except Exception:
        pass
    return None


def _update_ytdlp_sync(force_upgrade: bool = False) -> Tuple[bool, str]:
    if not force_upgrade and _resolve_ytdlp_cmd() is not None:
        return True, "ok"
    with _YTDLP_LOCK:
        if not force_upgrade and _resolve_ytdlp_cmd() is not None:
            return True, "ok"
        print("[YT-DLP] Installing/updating yt-dlp via pip ...", flush=True)
        last_err = ""
        for extra in ([], ["--user"], ["--break-system-packages"], ["--user", "--break-system-packages"]):
            try:
                proc = subprocess.run(
                    [sys.executable, "-m", "pip", "install", "--quiet", "--no-input", "-U", *extra, "yt-dlp"],
                    capture_output=True,
                    text=True,
                    timeout=120,
                )
                cmd = _resolve_ytdlp_cmd()
                if proc.returncode == 0 and cmd is not None:
                    ver = ""
                    try:
                        _refresh_python_paths()
                        import yt_dlp.version  # type: ignore
                        ver = str(getattr(yt_dlp.version, "__version__", "") or "").strip()
                    except Exception:
                        pass
                    if not ver:
                        try:
                            vp = subprocess.run([*cmd, "--version"], capture_output=True, text=True, timeout=20)
                            ver = (vp.stdout or "").strip()
                        except Exception:
                            pass
                    print(f"[YT-DLP] Ready (version={ver or 'latest'})!", flush=True)
                    return True, f"updated ({ver or 'latest'})"
                raw_out = (proc.stderr or proc.stdout or "").strip()
                if raw_out:
                    last_err = " ".join(raw_out.splitlines()[-2:])[-120:]
            except Exception as exc:
                last_err = str(exc)[:120]
        return False, f"yt-dlp missing/update failed (run: pip install -U yt-dlp). {last_err}"


def _ensure_ytdlp_installed_sync() -> Tuple[bool, str]:
    return _update_ytdlp_sync(force_upgrade=False)


def api_ai_reply(prompt: str, sender_name: str = "User") -> Optional[str]:
    api_key = os.environ.get("GROQ_API_KEY", "").strip()
    if not api_key:
        print("[AI ERR] GROQ_API_KEY is empty in env/.env", flush=True)
        return None
    env_model = os.environ.get("GROQ_MODEL", "").strip()
    models_to_try = [m for m in (env_model, "openai/gpt-oss-20b", "llama-3.1-8b-instant") if m]
    seen_m: Set[str] = set()
    url = "https://api.groq.com/openai/v1/chat/completions"
    hdrs = {
        "Authorization": f"Bearer {api_key}",
        "Content-Type": "application/json",
    }
    for model in models_to_try:
        if model in seen_m:
            continue
        seen_m.add(model)
        payload: Dict[str, Any] = {
            "model": model,
            "messages": [
                {
                    "role": "system",
                    "content": "You are a helpful Free Fire squad assistant. Keep replies short, friendly, and clear.",
                },
                {"role": "user", "content": f"From {sender_name}: {prompt}"},
            ],
            "max_tokens": 200,
            "temperature": 0.7,
        }
        if "gpt-oss" in model:
            payload["reasoning_effort"] = "low"
        try:
            st, raw = _http_post(url, json.dumps(payload).encode("utf-8"), hdrs, timeout=20)
        except Exception as exc:
            print(f"[AI ERR] model={model} net={exc}", flush=True)
            continue
        if st != 200 or not raw:
            err_preview = raw.decode("utf-8", "ignore")[:220] if raw else "empty"
            print(f"[AI ERR] model={model} HTTP {st}: {err_preview}", flush=True)
            if st in (401, 403):
                return None
            continue
        try:
            data = json.loads(raw.decode("utf-8"))
            content = str(data["choices"][0]["message"].get("content") or "").strip()
            content = re.sub(r"<think>.*?</think>", "", content, flags=re.S).strip()
            if content:
                return content
        except Exception as exc:
            print(f"[AI ERR] model={model} parse={exc}", flush=True)
    return None


# ── Unified OB56 Team-Creator + JXE MusicBOT Runtime ──────────────────────────
class JxeTeamMusicBot:
    def __init__(
        self,
        uid: str,
        password: str,
        *,
        region: str = "BD",
        squad_mode: int = 3,
        mode_byte: int = 1,
        sub_mode: int = 15,
        queue_type: int = 6,
        default_audio: str = "s1.mp3",
        cookies_file: str = "",
        accounts_path: str = "accounts.txt",
        auto_accept_friends: bool = True,
        auto_accept_invites: bool = True,
        auto_guest: bool = True,
        on_event: Optional[Callable[[str], Coroutine[Any, Any, None]]] = None,
    ):
        self.uid = uid
        self.password = password
        self.region = region.upper()
        self.squad_mode = squad_mode
        self.mode_byte = mode_byte
        self.sub_mode = sub_mode
        self.queue_type = queue_type
        self.default_audio = default_audio
        self.cookies_file = cookies_file.strip()
        self.accounts_path = accounts_path or "accounts.txt"
        self.auto_accept_friends = auto_accept_friends
        self.auto_accept_invites = auto_accept_invites
        self.auto_guest = bool(auto_guest)
        self.on_event = on_event

        self.sess: Optional[AuthSession] = None
        self.pgen: Optional[GPack] = None
        self.is_online: bool = False
        self.running: bool = False

        self.lobby_reader: Optional[asyncio.StreamReader] = None
        self.lobby_writer: Optional[asyncio.StreamWriter] = None
        self.chat_reader: Optional[asyncio.StreamReader] = None
        self.chat_writer: Optional[asyncio.StreamWriter] = None
        self._lobby_lock = asyncio.Lock()
        self._chat_lock = asyncio.Lock()

        self.team_code: str = ""
        self.current_room_id: Optional[str] = None
        self.current_squad_id: Optional[int] = None
        self.current_team_chat_id: Optional[str] = None
        self.leader_id: int = 0
        self.members: List[Dict[str, Any]] = []

        self.voice_client: Optional[VoiceUDP] = None
        self._voice_writer: Optional[asyncio.StreamWriter] = None
        self._voice_session: int = 0
        self._voice_chat_id: str = ""
        self._voice_acks: Dict[str, bool] = {"0x1f": False, "0x24": False, "0x38": False}
        self._voice_ready: bool = False
        self._voice_ready_ts: float = 0.0
        self._voice_task: Optional[asyncio.Task] = None
        self._lobby_task: Optional[asyncio.Task] = None
        self._chat_task: Optional[asyncio.Task] = None
        self._ka_task: Optional[asyncio.Task] = None
        self._friend_poll_task: Optional[asyncio.Task] = None

        self.music_playlist: List[Dict[str, str]] = []
        self.temp_search_results: List[Dict[str, str]] = []
        self.last_chat_id: int = 0
        self.last_chat_type: int = 1
        self._squad_created_ev = asyncio.Event()
        self._state_lock = asyncio.Lock()
        self.welcome_tts_text: str = "Welcome to the JXE Music squad!"
        self.ai_chat_enabled: bool = True
        self._accepted_friends: Set[int] = set()
        self._friend_retry_after: Dict[int, float] = {}
        self._seen_lobby_types: Set[int] = set()
        self.last_friend_diag: str = "not checked yet"
        self.last_voice_error: str = ""
        self._last_squad_join_ts: float = 0.0
        self._play_seq: int = 0
        self._downloading_count: int = 0
        self._user_stopped: bool = False
        self._opus_cache: Dict[Tuple[str, int, int], List[bytes]] = {}
        self._encode_lock = asyncio.Lock()
        self._stream_feeder_task: Optional[asyncio.Task] = None
        self._ytdlp_warmed: bool = False
        self._yt_bot_blocked_until: float = 0.0
        self._chat_tasks: Set[asyncio.Task] = set()

    def _resolve_local_audio_arg(self, name: str) -> Optional[str]:
        raw = str(name or "").strip().strip('"').strip("'")
        if not raw or raw.startswith(("http://", "https://")) or os.path.sep in raw and raw.startswith("-"):
            return None
        script_dir = Path(__file__).resolve().parent
        for cand in (Path(raw), script_dir / raw):
            try:
                if cand.is_file() and cand.stat().st_size > 0:
                    return str(cand)
            except Exception:
                pass
        return None

    def _resolve_default_audio(self) -> Optional[str]:
        raw = str(self.default_audio or "").strip()
        script_dir = Path(__file__).resolve().parent
        candidates: List[Path] = []
        if raw:
            candidates.append(Path(raw))
            candidates.append(script_dir / raw)
        for fallback in ("s1.mp3", "default.mp3"):
            candidates.append(Path(fallback))
            candidates.append(script_dir / fallback)
        seen: Set[str] = set()
        for c in candidates:
            key = str(c)
            if key in seen:
                continue
            seen.add(key)
            try:
                if c.is_file() and c.stat().st_size > 0:
                    return str(c)
            except Exception:
                pass
        return None

    async def _emit(self, text: str) -> None:
        print(text, flush=True)
        if self.on_event is not None:
            try:
                await self.on_event(text)
            except Exception:
                pass

    def _print_banner(self, team_code: str, room_id: str = "", reconnected: bool = False) -> str:
        tag = "NEW TEAM CODE (RECONNECTED)" if reconnected else "TEAM CODE"
        lines = [
            "============================================",
            f"  {tag} : {team_code}",
            f"  BOT ACCOUNT : {self.sess.account_id if self.sess else '?'} ({self.region})",
            f"  ROOM ID     : {room_id or '-'}",
            "  MODE        : NO AUTO MATCH START (JXE Ready)",
            "============================================",
        ]
        banner = "\n".join(lines)
        print("\n" + banner + "\n", flush=True)
        return banner

    async def _send_lobby(self, data: bytes) -> bool:
        if not self.lobby_writer or self.lobby_writer.is_closing():
            return False
        async with self._lobby_lock:
            try:
                self.lobby_writer.write(data)
                await asyncio.wait_for(self.lobby_writer.drain(), timeout=4.0)
                return True
            except Exception as exc:
                print(f"[LOBBY TX ERR] {exc}", flush=True)
                return False

    async def _send_chat_raw(self, data: bytes) -> bool:
        if not self.chat_writer or self.chat_writer.is_closing():
            return False
        async with self._chat_lock:
            try:
                self.chat_writer.write(data)
                await asyncio.wait_for(self.chat_writer.drain(), timeout=4.0)
                return True
            except Exception as exc:
                print(f"[CHAT TX ERR] {exc}", flush=True)
                return False

    async def send_team_chat(self, message: str, chat_id: Optional[int] = None, chat_type: Optional[int] = None) -> bool:
        if not self.pgen:
            return False
        cid = int(chat_id if chat_id is not None else (self.last_chat_id or self.leader_id or self.pgen.account_id))
        ctype = int(chat_type if chat_type is not None else self.last_chat_type)
        return await self._send_chat_raw(self.pgen.send_chat(cid, ctype, message))

    async def _read_exact_frame(self, reader: asyncio.StreamReader, timeout: Optional[float] = 3.0) -> Optional[Tuple[int, int, bytes]]:
        hdr = await asyncio.wait_for(reader.readexactly(5), timeout=timeout)
        msg_type = hdr[0]
        flag = hdr[1]
        length = int.from_bytes(hdr[1:5], "big")
        if length > 5_000_000:
            length = int.from_bytes(hdr[2:5], "big")
        if length > 5_000_000:
            return None
        body = await asyncio.wait_for(reader.readexactly(length), timeout=timeout) if length else b""
        return msg_type, flag, body

    async def _read_chat_frame(self, reader: asyncio.StreamReader, timeout: Optional[float] = None) -> Optional[Tuple[int, int, bytes]]:
        """Read Chat TCP 5-byte header frame (matches JXE main.py & JXE_XT.py header[1:5])."""
        coro = reader.readexactly(5)
        hdr = await (asyncio.wait_for(coro, timeout=timeout) if timeout is not None else coro)
        msg_type = hdr[0]
        flag = hdr[1]
        length = int.from_bytes(hdr[1:5], "big")
        if length > 5_000_000:
            length = int.from_bytes(hdr[2:5], "big")
        if length > 5_000_000:
            return None
        body_coro = reader.readexactly(length)
        body = (await (asyncio.wait_for(body_coro, timeout=timeout) if timeout is not None else body_coro)) if length else b""
        return msg_type, flag, body

    async def _close_sockets(self) -> None:
        self.is_online = False
        for t in (self._ka_task, self._lobby_task, self._chat_task, self._friend_poll_task):
            if t and not t.done():
                t.cancel()
        for w in (self.lobby_writer, self.chat_writer):
            if w:
                w.close()
                try:
                    await w.wait_closed()
                except Exception:
                    pass
        self.lobby_reader = self.lobby_writer = None
        self.chat_reader = self.chat_writer = None

    async def stop_voice_session(self) -> None:
        if self._voice_task and not self._voice_task.done():
            self._voice_task.cancel()
            try:
                await self._voice_task
            except Exception:
                pass
        self._voice_task = None
        if self.voice_client is not None:
            vc = self.voice_client
            self.voice_client = None
            await vc.stop()

    async def connect_and_create_team(self, reconnected: bool = False) -> Tuple[bool, str]:
        async with self._state_lock:
            await self.stop_voice_session()
            await self._close_sockets()
            self.team_code = ""
            self.current_room_id = None
            self.current_squad_id = None
            self.current_team_chat_id = None
            self._squad_created_ev.clear()

            global COUNTRY_CODE
            COUNTRY_CODE = self.region

            await self._emit(f"[LOGIN] Logging in UID={self.uid} (region={self.region}) ...")
            sess = await asyncio.to_thread(login_account, self.uid, self.password)
            self.sess = sess
            self.pgen = GPack(sess)
            self.region = sess.region.upper() or self.region

            l_host, l_port = parse_host_port(sess.lobby_tcp)
            key, iv = sess.session_blob_f22, sess.session_blob_f23
            ts = sess.login_ts or int(time.time())

            rc = int(getattr(sess, "region_code", 0x19) or 0x19) & 0xFF
            connected = False
            last_err = ""
            for cmd in (0x73, 0x75, 0x85, 0x84, 0x6D, 0x8E):
                w_try = None
                try:
                    r_try, w_try = await asyncio.wait_for(asyncio.open_connection(l_host, l_port), timeout=8.0)
                    pkt_auth = build_auth_packet(
                        sess.account_id, sess.jwt_token, key, iv,
                        is_chat=False, login_ts=ts, auth_cmd=cmd, region_code=rc,
                    )
                    pkt_18 = build_encrypted_c2s_frame(
                        0x18, pb_varint(1, 2) + pb_bytes(2, pb_varint(2, int(time.time()) + 1)), key, iv, proto_flag=rc
                    )
                    pkt_1d = build_encrypted_c2s_frame(
                        0x1D,
                        pb_varint(1, 6) + pb_bytes(2, pb_varint(1, 3) + pb_str(2, CLIENT_VERSION_CODE) + pb_varint(3, 2) + pb_varint(4, 1)),
                        key, iv, proto_flag=rc,
                    )
                    w_try.write(pkt_auth + pkt_18 + pkt_1d)
                    await w_try.drain()
                    first = await self._read_exact_frame(r_try, timeout=3.0)
                    if not first:
                        raise ConnectionError(f"Empty lobby auth response 0x{cmd:02X}")

                    pkt_03_7 = build_encrypted_c2s_frame(0x03, pb_varint(1, 7) + pb_bytes(2, pb_str(2, "en")), key, iv, proto_flag=rc)
                    pkt_0e = build_encrypted_c2s_frame(0x0E, pb_varint(1, 32), key, iv, proto_flag=rc)
                    pkt_05_67 = build_encrypted_c2s_frame(
                        0x05,
                        pb_varint(1, 67)
                        + pb_bytes(
                            2,
                            pb_str(1, "en")
                            + pb_varint(6, 301)
                            + pb_varint(10, 1)
                            + pb_varint(12, 1)
                            + pb_str(13, "")
                            + pb_str(14, "")
                            + pb_bytes(18, pb_varint(1, 2) + pb_varint(2, 4)),
                        ),
                        key,
                        iv,
                        proto_flag=rc,
                    )
                    w_try.write(pkt_03_7 + pkt_0e + pkt_05_67 + build_keepalive_frame(rc))
                    await w_try.drain()
                    self.lobby_reader, self.lobby_writer = r_try, w_try
                    connected = True
                    print(f"[LOBBY] Connected {l_host}:{l_port} (cmd=0x{cmd:02X}, reg_code=0x{rc:02X})", flush=True)
                    break
                except Exception as exc:
                    last_err = str(exc)
                    if w_try:
                        w_try.close()
                        try:
                            await w_try.wait_closed()
                        except Exception:
                            pass

            if not connected:
                return False, f"Lobby TCP auth failed: {last_err}"

            # Connect Chat TCP (ReQAPI uses 0x92 first, then legacy fallbacks)
            if sess.chat_tcp:
                c_host, c_port = parse_host_port(sess.chat_tcp)
                for c_cmd in (0x92, 0x8F, 0x93, 0x71, 0x80, 0x88):
                    cw_try = None
                    try:
                        cr_try, cw_try = await asyncio.wait_for(asyncio.open_connection(c_host, c_port), timeout=8.0)
                        pkt_cauth = build_auth_packet(
                            sess.account_id, sess.jwt_token, key, iv,
                            is_chat=True, login_ts=ts, auth_cmd=c_cmd, region_code=rc,
                        )
                        pkt_12_5 = build_encrypted_c2s_frame(0x12, pb_varint(1, 3) + pb_bytes(2, pb_varint(2, 5) + pb_str(3, "en")), key, iv, proto_flag=rc)
                        pkt_12_11 = build_encrypted_c2s_frame(0x12, pb_varint(1, 3) + pb_bytes(2, pb_varint(2, 11) + pb_str(3, "en")), key, iv, proto_flag=rc)
                        pkt_1e = build_encrypted_c2s_frame(0x1E, pb_varint(1, 3) + pb_bytes(2, b""), key, iv, proto_flag=rc)
                        cw_try.write(pkt_cauth + pkt_12_5 + pkt_12_11 + pkt_1e)
                        await cw_try.drain()
                        await self._read_chat_frame(cr_try, timeout=2.5)
                        self.chat_reader, self.chat_writer = cr_try, cw_try
                        print(f"[CHAT] Connected {c_host}:{c_port} (cmd=0x{c_cmd:02X}, reg_code=0x{rc:02X})", flush=True)
                        if sess.clan_id and sess.clan_key and self.pgen:
                            await self._send_chat_raw(self.pgen.auth_clan_chat(sess.clan_id, sess.clan_key))
                        break
                    except Exception:
                        if cw_try:
                            cw_try.close()
                            try:
                                await cw_try.wait_closed()
                            except Exception:
                                pass

            self.is_online = True
            self._lobby_task = asyncio.create_task(self._lobby_loop())
            self._chat_task = asyncio.create_task(self._chat_loop())
            self._ka_task = asyncio.create_task(self._keepalive_loop())
            self._friend_poll_task = asyncio.create_task(self._friend_poll_loop())

            ok, tc = await self.create_new_squad(reconnected=reconnected)
            if not ok:
                return False, f"Connected, but failed to create squad ({tc})"
            return True, tc

    async def create_new_squad(self, reconnected: bool = False) -> Tuple[bool, str]:
        if not self.is_online or not self.sess or not self.pgen:
            return False, "Bot is offline"
        await self.stop_voice_session()
        if self.team_code:
            await self._send_lobby(self.pgen.leave_squad())
            await asyncio.sleep(0.35)
        self.team_code = ""
        self.current_room_id = None
        self.current_squad_id = None
        self.current_team_chat_id = None
        self.members = []
        self._squad_created_ev.clear()

        rc = int(getattr(self.sess, "region_code", 0x19) or 0x19) & 0xFF
        pkt = build_encrypted_c2s_frame(
            0x05,
            build_squad_create_pb(
                mode_byte=self.mode_byte,
                squad_mode=self.squad_mode,
                sub_mode=self.sub_mode,
                queue_type=self.queue_type,
                include_env=True,
            ),
            self.sess.session_blob_f22,
            self.sess.session_blob_f23,
            proto_flag=rc,
        )
        self._last_squad_join_ts = time.monotonic()
        await self._send_lobby(pkt)
        await self._send_lobby(build_keepalive_frame(rc))

        try:
            await asyncio.wait_for(self._squad_created_ev.wait(), timeout=12.0)
        except asyncio.TimeoutError:
            return False, "Timed out waiting for TEAM CODE"

        banner = self._print_banner(self.team_code, self.current_room_id or "", reconnected=reconnected)
        await self._emit(
            f"SQUAD READY (NO AUTO MATCH START)\n"
            f"TEAM CODE: {self.team_code}\n"
            f"Account: {self.sess.account_id} ({self.region})\n"
            f"Room ID: {self.current_room_id or '-'}\n"
            f"Join the team (or invite the bot in-game) and use /search, /play, /tts, /emote, /bio, /chat, /stop!"
        )
        return True, self.team_code

    async def join_squad_code(self, team_code: str) -> Tuple[bool, str]:
        if not self.is_online or not self.pgen:
            return False, "Bot is offline"
        tc = team_code.strip()
        if not tc:
            return False, "Team code is empty"
        await self.stop_voice_session()
        if self.team_code or self.current_room_id:
            await self._send_lobby(self.pgen.leave_squad())
            await asyncio.sleep(0.45)
        self.team_code = tc
        self.current_room_id = None
        self.current_squad_id = None
        self.current_team_chat_id = None
        self.members = []
        self._squad_created_ev.clear()
        self._last_squad_join_ts = time.monotonic()
        await self._send_lobby(self.pgen.join_squad(tc))
        await asyncio.sleep(0.4)
        try:
            await asyncio.wait_for(self._squad_created_ev.wait(), timeout=8.0)
        except asyncio.TimeoutError:
            pass
        return True, f"Sent join request for team code {tc} (room={self.current_room_id or 'pending'})"

    async def leave_squad(self) -> None:
        await self.stop_voice_session()
        if self.pgen and self.is_online:
            await self._send_lobby(self.pgen.leave_squad())
        self.team_code = ""
        self.current_room_id = None
        self.current_squad_id = None
        self.current_team_chat_id = None

    async def open_voice_mic(self, audio_file: Optional[str] = None, cleanup: bool = False) -> bool:
        if not self.pgen or not self.current_room_id:
            return False
        await self.trigger_music_pipeline(
            self.current_room_id,
            self.current_squad_id or 0,
            audio_file=audio_file,
            cleanup=cleanup,
        )
        return True

    async def trigger_music_pipeline(
        self,
        gvoice_room_id: str,
        gvoice_squad_id: int,
        audio_file: Optional[str] = None,
        cleanup: bool = False,
    ) -> None:
        if not self.sess:
            return
        chat_id = _normalize_voice_chat_id(gvoice_room_id, self.region)
        if not chat_id:
            self.last_voice_error = f"empty chat_id from room={gvoice_room_id!r}"
            print(f"[VOICE] Empty normalized chat_id from room={gvoice_room_id!r}", flush=True)
            return
        print(f"[VOICE] Resolving dispatcher for room={gvoice_room_id} -> chat_id={chat_id} ({self.region})", flush=True)
        res = await send_voice_server(chat_id, self.region)
        if not res or not isinstance(res.get(1), str) or not isinstance(res.get(2), int):
            self.last_voice_error = f"dispatcher redirect failed (resp={res!r})"
            print(f"[VOICE] Could not resolve voice server redirect (resp={res!r}).", flush=True)
            return
        self.last_voice_error = ""
        await self.stop_voice_session()
        self._voice_task = asyncio.create_task(
            self._run_voice_session(res[1], int(res[2]), chat_id, self.sess.account_id, audio_file=audio_file, cleanup=cleanup)
        )

    async def refresh_voice_mic(self, force: bool = False) -> None:
        """Re-send GRTC voice TCP unmute/all packets so new peers receive our stream."""
        w = self._voice_writer
        sess_id = self._voice_session
        cid = self._voice_chat_id
        if not self._voice_ready:
            return
        if not force and (time.monotonic() - self._voice_ready_ts) < 4.0:
            return
        if w and not w.is_closing() and sess_id and cid and self.sess:
            try:
                burst = built_voice_join_batch(sess_id, self.sess.account_id, cid, self.region) + built_voice_all_packet(sess_id, cid, self.region)
                w.write(burst[:4])
                await w.drain()
                w.write(burst[4:])
                await w.drain()
            except Exception as exc:
                print(f"[VOICE] Mic refresh err: {exc}", flush=True)

    async def _run_voice_session(
        self,
        ip: str,
        port: int,
        chat_id: str,
        uid: int,
        audio_file: Optional[str] = None,
        cleanup: bool = False,
        timeout: float = 8.0,
    ) -> None:
        region = self.region

        def _decode_bin(b: bytes) -> Dict[str, Any]:
            p = 8

            def s16() -> str:
                nonlocal p
                ln = struct.unpack(">H", b[p : p + 2])[0]
                p += 2
                v = b[p : p + ln].decode(errors="ignore")
                p += ln
                return v

            d: Dict[str, Any] = {"type": "BIN", "uuid": s16(), "device42": s16(), "dev_chat": s16(), "uid": s16()}
            p += 4
            d["session"] = struct.unpack(">H", b[p : p + 2])[0]
            p += 2
            d["local_ip"] = s16()
            d["server_ip"] = s16()
            p += 2
            d["port"] = struct.unpack(">H", b[p : p + 2])[0]
            p += 2
            d["stamp"] = struct.unpack(">I", b[p : p + 4])[0]
            return d

        async def rx(reader: asyncio.StreamReader, t: float = timeout) -> Dict[Any, Any]:
            hdr = await asyncio.wait_for(reader.readexactly(4), t)
            n = struct.unpack(">I", hdr)[0]
            if n == 0 or n > 65535:
                raise ValueError(f"bad voice frame len={n}")
            body = await asyncio.wait_for(reader.readexactly(n), t)
            return _decode_bin(body) if body[:4] == b"\xfe\xff\xff\x7f" else _pb_decode_nested(body)

        async def tx(writer: asyncio.StreamWriter, pkt: bytes, label: str = "") -> None:
            writer.write(pkt[:4])
            await writer.drain()
            writer.write(pkt[4:])
            await writer.drain()
            if label:
                print(f"[VOICE] TX {label} ({len(pkt)}B)", flush=True)

        now_stamp = lambda: int(time.time() * 1000) & 0xFFFFFFFF
        writer = None
        udp: Optional[VoiceUDP] = None
        pump_task = None
        ping_task = None
        events: List[Dict[Any, Any]] = []
        self._voice_acks = {"0x1f": False, "0x24": False, "0x38": False}
        self._voice_ready = False
        self._voice_ready_ts = 0.0
        try:
            print(f"[VOICE] Connecting {ip}:{port} | chat_id={chat_id} | uid={uid}", flush=True)
            reader, writer = await asyncio.wait_for(asyncio.open_connection(ip, int(port)), timeout)
            await tx(writer, built_voice_auth_packet(chat_id, uid, region), "AUTH(type 7)")
            auth = await rx(reader)
            st_obj = auth.get(1) if isinstance(auth.get(1), dict) else {}
            auth_status = st_obj.get(2)
            session = auth.get(3)
            udp_port = auth.get(2)
            if not isinstance(session, int) or not isinstance(udp_port, int):
                print(f"[VOICE] Invalid auth response: {auth}", flush=True)
                return
            print(f"[VOICE] Auth status={auth_status} session={session} udp={ip}:{udp_port}", flush=True)

            async def pump() -> None:
                timeouts = 0
                try:
                    while not writer.is_closing():
                        try:
                            ev = await rx(reader, 12.0)
                        except asyncio.TimeoutError:
                            timeouts += 1
                            if timeouts >= 10:
                                print("[VOICE] TCP stream ended: no server response for 120s", flush=True)
                                break
                            continue
                        timeouts = 0
                        events.append(ev)
                        if isinstance(ev, dict):
                            if ev.get("type") == "BIN":
                                print(f"[VOICE] RX Peer BIN uid={ev.get('uid')} sess={ev.get('session')}", flush=True)
                            else:
                                f1 = ev.get(1)
                                cmd_id = f1.get(1) if isinstance(f1, dict) else f1
                                if cmd_id in (0x1F, 0x24, 0x38):
                                    self._voice_acks[f"0x{cmd_id:02x}"] = True
                                if cmd_id != 9:
                                    print(f"[VOICE] RX TCP cmd={cmd_id} keys={list(ev.keys())}", flush=True)
                except asyncio.CancelledError:
                    pass
                except Exception as exc:
                    print(f"[VOICE] TCP stream ended: {type(exc).__name__}: {exc}", flush=True)

            def seen(typ: int) -> bool:
                return any(isinstance(e, dict) and isinstance(e.get(1), dict) and e[1].get(1) == typ for e in events)

            async def wait_type(typ: int, t: float) -> bool:
                end = time.time() + t
                while time.time() < end:
                    if seen(typ):
                        return True
                    await asyncio.sleep(0.05)
                return False

            pump_task = asyncio.create_task(pump())
            await tx(writer, built_voice_ping_packet(session, region), "PING(type 9)")
            await asyncio.sleep(0.1)
            await tx(writer, built_voice_bin_packet(session, uid, chat_id, ip, int(port), now_stamp(), region), "BIN(#8)")

            udp = VoiceUDP(ip, udp_port, session, idle_silence=True)
            await udp.hello(tries=3, wait=1.0)
            await asyncio.sleep(1.5)

            # Exact original JXE_MusicBOT burst sequence (0x1e + JOIN x3 + ALL)
            burst = (
                built_voice_type30_packet(session, chat_id, value=udp.start_ts, region=region)
                + built_voice_join_batch(session, uid, chat_id, region)
                + built_voice_all_packet(session, chat_id, region)
            )
            await tx(writer, burst, "0x1e + JOIN x3 + ALL")
            udp.start_stream()
            self._voice_writer = writer
            self._voice_session = session
            self._voice_chat_id = chat_id
            self.voice_client = udp

            async def ping_loop() -> None:
                try:
                    while not writer.is_closing():
                        await asyncio.sleep(5.0)
                        if not writer.is_closing():
                            await tx(writer, built_voice_ping_packet(session, region))
                except asyncio.CancelledError:
                    pass
                except Exception as exc:
                    print(f"[VOICE] Ping err: {exc}", flush=True)

            # Start TCP keepalive PING immediately so long ffmpeg/pip setup never times out GRTC TCP
            ping_task = asyncio.create_task(ping_loop())

            ok_1f = await wait_type(0x1F, 4.0)
            ok_24 = await wait_type(0x24, 4.0)
            ok_38 = await wait_type(0x38, 4.0)
            self._voice_acks = {"0x1f": ok_1f, "0x24": ok_24, "0x38": ok_38}
            print(f"[VOICE] Ready ACKs: 0x1f={ok_1f} 0x24={ok_24} 0x38={ok_38} | udp_rx={udp.rx_count}", flush=True)

            await tx(writer, built_voice_bin_packet(session, uid, chat_id, ip, int(port), now_stamp(), region), "BIN(#13)")
            self._voice_ready = True
            self._voice_ready_ts = time.monotonic()

            if audio_file and os.path.exists(audio_file):
                asyncio.create_task(
                    self.play_file_into_udp(
                        audio_file,
                        title=os.path.basename(audio_file),
                        cleanup=cleanup,
                        is_auto=True,
                    )
                )

            print(
                f"[VOICE] Squad voice active! ip={ip}:{udp_port} session={session} "
                f"rx={udp.rx_count} acks={self._voice_acks}",
                flush=True,
            )

            while not pump_task.done():
                await asyncio.sleep(1.0)
        except asyncio.CancelledError:
            pass
        except Exception as exc:
            print(f"[VOICE ERR] {exc}", flush=True)
        finally:
            self._voice_ready = False
            self._voice_ready_ts = 0.0
            if ping_task:
                ping_task.cancel()
            if self._voice_writer is writer:
                self._voice_writer = None
                self._voice_session = 0
                self._voice_chat_id = ""
            if udp:
                if self.voice_client is udp:
                    self.voice_client = None
                await udp.stop()
            if pump_task:
                pump_task.cancel()
            if writer:
                writer.close()
                try:
                    await writer.wait_closed()
                except Exception:
                    pass

    def stop_current_audio(self) -> bool:
        self._play_seq += 1
        self._user_stopped = True
        _kill_procs(_ACTIVE_ENCODE_PROCS)
        _kill_procs(_ACTIVE_DL_PROCS)
        if self._stream_feeder_task and not self._stream_feeder_task.done():
            self._stream_feeder_task.cancel()
        if self.voice_client:
            self.voice_client.stop_audio()
            return True
        return False

    async def perform_emote(self, emote_id: int) -> Tuple[bool, str]:
        if not self.sess:
            return False, "বট অফলাইন।"
        http_ok, st = await asyncio.to_thread(api_choose_emote, self.sess, int(emote_id))
        tcp_sent = False
        if self.pgen and self.lobby_writer and not self.lobby_writer.is_closing() and self.current_room_id:
            try:
                tcp_sent = await self._send_lobby(self.pgen.send_emote(int(emote_id)))
            except Exception as exc:
                print(f"[EMOTE TCP ERR] {exc}", flush=True)
        if http_ok and tcp_sent:
            return True, f"Emote {emote_id} sent (HTTP + Squad)!"
        if http_ok:
            return True, f"Emote {emote_id} sent!"
        if tcp_sent:
            return True, f"Emote {emote_id} sent to squad!"
        if st == 404:
            return False, "HTTP 404 — আগে একটি স্কোয়াডে থাকুন (/create বা /join) তারপর /emote দিন!"
        if st == 400 and int(emote_id) < 900000000:
            return False, "HTTP 400 — 9-digit Emote ID দিন (যেমন: /emote 909000001)"
        return False, f"HTTP {st}"

    async def _ensure_voice_ready_for_playback(self, is_stale: Callable[[], bool]) -> bool:
        if self.voice_client is not None and self.voice_client.is_running and self._voice_ready:
            return True
        if self._voice_task and not self._voice_task.done():
            for _ in range(50):
                if is_stale():
                    return False
                if self.voice_client and self.voice_client.is_running and self._voice_ready:
                    return True
                if self._voice_task.done():
                    break
                await asyncio.sleep(0.2)
        if (self.voice_client is None or not self.voice_client.is_running) and self.current_room_id and not is_stale():
            await self.trigger_music_pipeline(self.current_room_id, self.current_squad_id or 0)
            for _ in range(50):
                if is_stale():
                    return False
                if self.voice_client and self.voice_client.is_running and self._voice_ready:
                    return True
                await asyncio.sleep(0.2)
        return bool(self.voice_client and self.voice_client.is_running)

    async def play_file_into_udp(
        self,
        audio_file: str,
        title: str = "",
        cleanup: bool = False,
        expected_seq: Optional[int] = None,
        is_auto: bool = False,
    ) -> Tuple[bool, str]:
        if is_auto:
            if (
                self._downloading_count > 0
                or self._user_stopped
                or (self.voice_client and self.voice_client.has_audio())
            ):
                return False, "Skipped auto default (active playback/download)."
            expected_seq = self._play_seq
        else:
            self._user_stopped = False
            if expected_seq is None:
                self._play_seq += 1
                expected_seq = self._play_seq
            _kill_procs(_ACTIVE_ENCODE_PROCS)
            if self._stream_feeder_task and not self._stream_feeder_task.done():
                self._stream_feeder_task.cancel()

        def _is_stale() -> bool:
            if expected_seq != self._play_seq:
                return True
            if is_auto and (self._downloading_count > 0 or self._user_stopped):
                return True
            return False

        def _cleanup_path() -> None:
            if cleanup and audio_file and not audio_file.startswith(("http://", "https://")) and os.path.exists(audio_file):
                try:
                    os.remove(audio_file)
                except Exception:
                    pass

        is_remote = bool(audio_file and audio_file.startswith(("http://", "https://")))
        if not audio_file or (not is_remote and not os.path.exists(audio_file)):
            _cleanup_path()
            return False, f"Audio file not found: {audio_file}"
        if not is_remote and os.path.getsize(audio_file) == 0:
            _cleanup_path()
            return False, "Downloaded audio file is empty (0 bytes)."

        track_title = title or (os.path.basename(audio_file) if not is_remote else "Live Stream")
        cache_key: Optional[Tuple[str, int, int]] = None
        cached_frames: Optional[List[bytes]] = None
        if not cleanup and not is_remote and os.path.isfile(audio_file):
            try:
                st = os.stat(audio_file)
                cache_key = (os.path.abspath(audio_file), int(st.st_mtime_ns), int(st.st_size))
                cached_frames = self._opus_cache.get(cache_key)
            except Exception:
                cache_key = None

        if cached_frames:
            print(
                f"[AUDIO] Using cached {len(cached_frames)} Opus frames ({len(cached_frames)*0.02:.1f}s) for {os.path.basename(audio_file)}",
                flush=True,
            )
            if not await self._ensure_voice_ready_for_playback(_is_stale):
                if _is_stale():
                    return False, "নতুন গান/স্টপ কমান্ড আসায় আগের ট্র্যাকটি বাতিল হয়েছে।"
                return False, "Voice stream not ready yet. Make sure bot is in a team (/create or /join)."
            if _is_stale():
                return False, "নতুন গান/স্টপ কমান্ড আসায় আগের ট্র্যাকটি বাতিল হয়েছে।"
            assert self.voice_client is not None
            self.voice_client.set_track(cached_frames, title=track_title)
            dur = len(cached_frames) * 0.02
            print(
                f"[VOICE UDP] Playing '{track_title}' ({len(cached_frames)} frames, {dur:.1f}s, rx={self.voice_client.rx_count})",
                flush=True,
            )
            warn = ""
            if self.voice_client.rx_count == 0:
                warn = (
                    "\n⚠️ সতর্কতা: UDP Hello reply (rx=0) পাওয়া যায়নি! "
                    "আপনার হোস্টিং/নেটওয়ার্ক আউটবাউন্ড UDP ব্লক করছে হতে পারে — `/voicetest` চালিয়ে দেখুন।"
                )
            return True, f"Now playing: {track_title} ({dur:.1f}s | UDP rx={self.voice_client.rx_count}){warn}"

        ffmpeg_bin, ff_msg = await asyncio.to_thread(_ensure_ffmpeg_available_sync)
        if not ffmpeg_bin and os.environ.get("JXE_ANDROID_MODE") == "1":
            # In-APK Android FFmpegKit fallback (zero Termux/external binary needed)
            try:
                from java import jclass  # type: ignore
                bridge = jclass("com.ftcgamer.jxebot.AndroidAudioBridge")
                tmp_ogg = tempfile.mktemp(prefix="jxe_and_", suffix=".ogg")
                rc = await asyncio.to_thread(bridge.encodeToOggFile, audio_file, tmp_ogg, "24k")
                if rc == 0 and os.path.isfile(tmp_ogg) and os.path.getsize(tmp_ogg) > 0:
                    raw_ogg = await asyncio.to_thread(Path(tmp_ogg).read_bytes)
                    try:
                        os.remove(tmp_ogg)
                    except Exception:
                        pass
                    frames_and = await asyncio.to_thread(_extract_ogg_opus_packets, raw_ogg)
                    _cleanup_path()
                    if frames_and:
                        if not await self._ensure_voice_ready_for_playback(_is_stale):
                            if _is_stale():
                                return False, "নতুন গান/স্টপ কমান্ড আসায় আগের ট্র্যাকটি বাতিল হয়েছে।"
                            return False, "Voice stream not ready yet. Make sure bot is in a team (/create or /join)."
                        assert self.voice_client is not None
                        self.voice_client.set_track(frames_and, title=track_title)
                        dur = len(frames_and) * 0.02
                        return True, f"Now playing: {track_title} ({dur:.1f}s | Android FFmpegKit | UDP rx={self.voice_client.rx_count})"
                else:
                    if os.path.exists(tmp_ogg):
                        try:
                            os.remove(tmp_ogg)
                        except Exception:
                            pass
                    ff_msg = f"Android FFmpegKit encode failed (rc={rc})"
            except Exception as and_exc:
                ff_msg = f"Android FFmpegKit unavailable ({and_exc})"

        if not ffmpeg_bin:
            _cleanup_path()
            print(f"[AUDIO] {ff_msg}", flush=True)
            return False, ff_msg

        if _is_stale():
            _cleanup_path()
            return False, "নতুন গান/স্টপ কমান্ড আসায় আগের ট্র্যাকটি বাতিল হয়েছে।"

        size_lbl = f"{os.path.getsize(audio_file)//1024}KB" if not is_remote else "stream"
        print(f"[AUDIO] Streaming {os.path.basename(audio_file) if not is_remote else audio_file[:64]} ({size_lbl})...", flush=True)

        attempts = _build_ffmpeg_opus_attempts(ffmpeg_bin, audio_file, bitrate="24k", pipe_only=True)
        prebuf_target = 75  # ~1.5s immediate playback buffer
        stall_timeout = 24.0
        last_err = ""
        handed_off_to_feeder = False

        try:
            async with self._encode_lock:
                old_feeder = self._stream_feeder_task
                if old_feeder and not old_feeder.done():
                    old_feeder.cancel()
                    try:
                        await asyncio.wait_for(asyncio.shield(old_feeder), timeout=1.5)
                    except Exception:
                        pass

                for name, cmd, _ in attempts:
                    if _is_stale():
                        return False, "নতুন গান/স্টপ কমান্ড আসায় আগের ট্র্যাকটি বাতিল হয়েছে।"
                    proc = await asyncio.create_subprocess_exec(
                        *cmd,
                        stdout=asyncio.subprocess.PIPE,
                        stderr=asyncio.subprocess.PIPE,
                    )
                    _ACTIVE_ENCODE_PROCS.add(proc)
                    parser = _OggOpusStreamParser()
                    prebuf: List[bytes] = []
                    eof_reached = False
                    stderr_chunks: List[bytes] = []

                    async def _drain_stderr(p_err: Optional[asyncio.StreamReader], sink: List[bytes]) -> None:
                        if p_err is None:
                            return
                        try:
                            while True:
                                d = await p_err.read(4096)
                                if not d:
                                    break
                                if sum(len(x) for x in sink) < 8192:
                                    sink.append(d)
                        except Exception:
                            pass

                    stderr_task = asyncio.create_task(_drain_stderr(proc.stderr, stderr_chunks))
                    attempt_err = ""
                    last_data_ts = time.monotonic()

                    try:
                        while len(prebuf) < prebuf_target:
                            if _is_stale():
                                attempt_err = "cancelled"
                                break
                            if (time.monotonic() - last_data_ts) > stall_timeout:
                                attempt_err = f"ffmpeg prebuffer stalled ({int(stall_timeout)}s)"
                                break
                            assert proc.stdout is not None
                            try:
                                chunk = await asyncio.wait_for(proc.stdout.read(4096), timeout=0.35)
                            except asyncio.TimeoutError:
                                continue
                            if not chunk:
                                eof_reached = True
                                break
                            last_data_ts = time.monotonic()
                            frames_chunk = parser.feed(chunk)
                            if frames_chunk:
                                prebuf.extend(frames_chunk)

                        if attempt_err == "cancelled":
                            try:
                                proc.kill()
                            except Exception:
                                pass
                            _ACTIVE_ENCODE_PROCS.discard(proc)
                            stderr_task.cancel()
                            return False, "নতুন গান/স্টপ কমান্ড আসায় আগের ট্র্যাকটি বাতিল হয়েছে।"

                        if attempt_err or not prebuf:
                            try:
                                proc.kill()
                            except Exception:
                                pass
                            try:
                                await asyncio.wait_for(proc.wait(), timeout=1.5)
                            except Exception:
                                pass
                            try:
                                await asyncio.wait_for(stderr_task, timeout=1.0)
                            except Exception:
                                stderr_task.cancel()
                            _ACTIVE_ENCODE_PROCS.discard(proc)
                            err_s = b"".join(stderr_chunks).decode("utf-8", errors="ignore").strip()
                            last_err = attempt_err or err_s or f"ffmpeg exit {proc.returncode}"
                            print(f"[AUDIO] Strategy {name} failed: {last_err.splitlines()[-1][:150]}", flush=True)
                            continue

                        toc = prebuf[0][0] if prebuf[0] else 0
                        if bool(toc & 0x04):
                            print(f"[AUDIO] Strategy {name} produced stereo Opus (toc=0x{toc:02X}) — skipping", flush=True)
                            last_err = f"{name} produced stereo Opus"
                            try:
                                proc.kill()
                            except Exception:
                                pass
                            _ACTIVE_ENCODE_PROCS.discard(proc)
                            stderr_task.cancel()
                            continue

                        if not await self._ensure_voice_ready_for_playback(_is_stale):
                            try:
                                proc.kill()
                            except Exception:
                                pass
                            _ACTIVE_ENCODE_PROCS.discard(proc)
                            stderr_task.cancel()
                            if _is_stale():
                                return False, "নতুন গান/স্টপ কমান্ড আসায় আগের ট্র্যাকটি বাতিল হয়েছে।"
                            return False, "Voice stream not ready yet. Make sure bot is in a team (/create or /join)."

                        if _is_stale():
                            try:
                                proc.kill()
                            except Exception:
                                pass
                            _ACTIVE_ENCODE_PROCS.discard(proc)
                            stderr_task.cancel()
                            return False, "নতুন গান/স্টপ কমান্ড আসায় আগের ট্র্যাকটি বাতিল হয়েছে।"

                        vc = self.voice_client
                        assert vc is not None
                        stream_id = vc.start_streaming_track(prebuf, title=track_title, stream_open=(not eof_reached))
                        all_frames_for_cache: Optional[List[bytes]] = list(prebuf) if cache_key is not None else None

                        if eof_reached:
                            try:
                                await asyncio.wait_for(proc.wait(), timeout=2.0)
                            except Exception:
                                pass
                            try:
                                await asyncio.wait_for(stderr_task, timeout=1.0)
                            except Exception:
                                stderr_task.cancel()
                            _ACTIVE_ENCODE_PROCS.discard(proc)
                            if cache_key is not None and all_frames_for_cache and proc.returncode == 0:
                                self._opus_cache[cache_key] = all_frames_for_cache
                            dur = len(prebuf) * 0.02
                            print(
                                f"[VOICE UDP] Playing '{track_title}' ({len(prebuf)} frames, {dur:.1f}s via {name} | toc=0x{toc:02X})",
                                flush=True,
                            )
                            return True, f"Now playing: {track_title} ({dur:.1f}s | UDP rx={vc.rx_count})"

                        print(
                            f"[VOICE UDP] Live-streaming '{track_title}' via {name} | toc=0x{toc:02X} mono (prebuf={len(prebuf)}f, rx={vc.rx_count})",
                            flush=True,
                        )
                        handed_off_to_feeder = True

                        async def _feed_remaining(
                            f_proc: asyncio.subprocess.Process,
                            f_parser: _OggOpusStreamParser,
                            f_vc: VoiceUDP,
                            f_sid: int,
                            f_stderr_task: asyncio.Task,
                            f_stderr_sink: List[bytes],
                            f_cache_key: Optional[Tuple[str, int, int]],
                            f_cache_list: Optional[List[bytes]],
                            f_name: str,
                        ) -> None:
                            total_f = len(f_cache_list) if f_cache_list is not None else len(prebuf)
                            last_feed_ts = time.monotonic()
                            active_vc = f_vc
                            active_sid = f_sid
                            try:
                                while True:
                                    if _is_stale():
                                        break
                                    if (time.monotonic() - last_feed_ts) > 28.0:
                                        print(f"[AUDIO] Stream stalled mid-track ({f_name}) — stopping feeder", flush=True)
                                        break
                                    assert f_proc.stdout is not None
                                    try:
                                        chunk = await asyncio.wait_for(f_proc.stdout.read(8192), timeout=0.35)
                                    except asyncio.TimeoutError:
                                        continue
                                    if not chunk:
                                        break
                                    last_feed_ts = time.monotonic()
                                    more = f_parser.feed(chunk)
                                    if more:
                                        total_f += len(more)
                                        if f_cache_list is not None:
                                            f_cache_list.extend(more)
                                        if active_vc.is_running:
                                            active_vc.append_frames(more, stream_id=active_sid)
                                        elif self.voice_client and self.voice_client.is_running and self._voice_ready and not _is_stale():
                                            active_vc = self.voice_client
                                            active_sid = active_vc.start_streaming_track(more, title=track_title, stream_open=True)
                                try:
                                    await asyncio.wait_for(f_proc.wait(), timeout=2.0)
                                except Exception:
                                    try:
                                        f_proc.kill()
                                    except Exception:
                                        pass
                                if f_cache_key is not None and f_cache_list is not None and f_proc.returncode == 0 and not _is_stale():
                                    self._opus_cache[f_cache_key] = f_cache_list
                                print(
                                    f"[AUDIO] Streamed {total_f} Opus frames ({total_f*0.02:.1f}s) for '{track_title}' (rc={f_proc.returncode})",
                                    flush=True,
                                )
                            except asyncio.CancelledError:
                                try:
                                    f_proc.kill()
                                except Exception:
                                    pass
                            except Exception as exc:
                                print(f"[AUDIO] Feeder error: {exc}", flush=True)
                            finally:
                                _ACTIVE_ENCODE_PROCS.discard(f_proc)
                                if f_proc.returncode is None:
                                    try:
                                        f_proc.kill()
                                    except Exception:
                                        pass
                                try:
                                    await asyncio.wait_for(f_stderr_task, timeout=0.5)
                                except Exception:
                                    f_stderr_task.cancel()
                                active_vc.finish_streaming(stream_id=active_sid)
                                _cleanup_path()

                        self._stream_feeder_task = asyncio.create_task(
                            _feed_remaining(
                                proc,
                                parser,
                                vc,
                                stream_id,
                                stderr_task,
                                stderr_chunks,
                                cache_key,
                                all_frames_for_cache,
                                name,
                            )
                        )
                        warn = ""
                        if vc.rx_count == 0:
                            warn = (
                                "\n⚠️ সতর্কতা: UDP Hello reply (rx=0) পাওয়া যায়নি! "
                                "আপনার হোস্টিং/নেটওয়ার্ক আউটবাউন্ড UDP ব্লক করছে হতে পারে — `/voicetest` চালিয়ে দেখুন।"
                            )
                        return True, f"Now playing: {track_title} (live stream | UDP rx={vc.rx_count}){warn}"
                    except BaseException:
                        _ACTIVE_ENCODE_PROCS.discard(proc)
                        if proc.returncode is None:
                            try:
                                proc.kill()
                            except Exception:
                                pass
                        stderr_task.cancel()
                        raise
        finally:
            if not handed_off_to_feeder:
                _cleanup_path()

        short = (last_err.replace("\n", " ").strip() or "unknown error")[-220:]
        low = short.lower()
        if "unknown encoder" in low or "libopus" in low:
            return False, f"FFmpeg libopus নেই ({short})। Termux: pkg install ffmpeg | VPS: apt install ffmpeg"
        return False, f"FFmpeg Opus stream failed: {short}"

    async def search_youtube(self, query: str) -> List[Dict[str, str]]:
        yt_cmd = _resolve_ytdlp_cmd()
        results: List[Dict[str, str]] = []
        cookies_path = _find_yt_cookies_file(self.cookies_file)
        if yt_cmd is not None:
            try:
                cmd = [
                    *yt_cmd,
                    f"ytsearch5:{query}",
                    "--dump-json",
                    "--flat-playlist",
                    "--no-playlist",
                    "--no-warnings",
                    "--no-check-certificates",
                    "--force-ipv4",
                ]
                if cookies_path:
                    cmd.extend(["--cookies", cookies_path])
                proc = await asyncio.create_subprocess_exec(
                    *cmd,
                    stdout=asyncio.subprocess.PIPE,
                    stderr=asyncio.subprocess.PIPE,
                )
                stdout, stderr = await asyncio.wait_for(proc.communicate(), timeout=15.0)
                vod_res: List[Dict[str, str]] = []
                live_res: List[Dict[str, str]] = []
                for line in stdout.decode("utf-8", errors="ignore").splitlines():
                    if not line.strip():
                        continue
                    try:
                        d = json.loads(line)
                        vid = d.get("id")
                        if vid:
                            is_live = bool(d.get("is_live")) or d.get("live_status") == "is_live" or not d.get("duration")
                            entry = {
                                "id": str(vid),
                                "title": str(d.get("title") or "Unknown"),
                                "url": f"https://www.youtube.com/watch?v={vid}",
                                "duration": str(d.get("duration_string") or ("LIVE" if is_live else "?")),
                            }
                            if is_live:
                                live_res.append(entry)
                            else:
                                vod_res.append(entry)
                    except Exception:
                        pass
                results = vod_res or live_res
                if not results and stderr:
                    print(f"[YT-DLP WARN] {stderr.decode('utf-8', 'ignore').strip()[:180]}", flush=True)
            except Exception as exc:
                print(f"[YT-DLP SEARCH WARN] {exc} — trying HTTP fallback", flush=True)

        if not results:
            try:
                results = await asyncio.to_thread(_yt_http_search_sync, query, 5)
                if results:
                    print(f"[YT HTTP] Found {len(results)} results for '{query}'", flush=True)
            except Exception as exc:
                print(f"[YT HTTP SEARCH ERR] {exc}", flush=True)

        self.temp_search_results = results
        return results

    async def _run_ytdlp_download_attempt(
        self,
        yt_cmd: List[str],
        target: str,
        tmp_dir: str,
        extra_args: List[str],
        fmt: str = "bestaudio[protocol^=http][protocol!*=m3u8][ext=m4a]/bestaudio[protocol^=http][protocol!*=m3u8][ext=webm]/bestaudio[protocol!*=m3u8]/bestaudio/best",
        timeout: float = 35.0,
        no_playlist: bool = True,
        expected_seq: Optional[int] = None,
    ) -> Tuple[Optional[str], str]:
        for fname in os.listdir(tmp_dir):
            fpath = os.path.join(tmp_dir, fname)
            try:
                if os.path.isfile(fpath):
                    os.remove(fpath)
            except Exception:
                pass
        tmpl = os.path.join(tmp_dir, "track.%(ext)s")
        cmd = [
            *yt_cmd,
            "-f", fmt,
            "--no-warnings",
            "--no-check-certificates",
            "--geo-bypass",
            "--match-filter", "!is_live",
            "--retries", "2",
            "--fragment-retries", "2",
            "--socket-timeout", "12",
            *extra_args,
            "-o", tmpl,
        ]
        if no_playlist:
            cmd.append("--no-playlist")
        else:
            cmd.extend(["--playlist-items", "1"])
        cmd.append(target)

        proc = await asyncio.create_subprocess_exec(
            *cmd,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        _ACTIVE_DL_PROCS.add(proc)
        comm_task = asyncio.create_task(proc.communicate())
        deadline = time.monotonic() + timeout
        try:
            while not comm_task.done():
                if expected_seq is not None and expected_seq != self._play_seq:
                    try:
                        proc.kill()
                    except Exception:
                        pass
                    try:
                        await asyncio.wait_for(comm_task, timeout=1.5)
                    except Exception:
                        comm_task.cancel()
                    return None, "cancelled"
                rem = deadline - time.monotonic()
                if rem <= 0:
                    try:
                        proc.kill()
                    except Exception:
                        pass
                    try:
                        await asyncio.wait_for(comm_task, timeout=1.5)
                    except Exception:
                        comm_task.cancel()
                    return None, "yt-dlp attempt timed out"
                done, _ = await asyncio.wait({comm_task}, timeout=min(0.25, rem))
                if done:
                    break
            _, err_bytes = await comm_task
        finally:
            _ACTIVE_DL_PROCS.discard(proc)
        err_text = err_bytes.decode("utf-8", errors="ignore").strip()
        files = [
            os.path.join(tmp_dir, f)
            for f in os.listdir(tmp_dir)
            if f.startswith("track.")
            and not f.endswith((".part", ".ytdl"))
            and os.path.isfile(os.path.join(tmp_dir, f))
            and os.path.getsize(os.path.join(tmp_dir, f)) > 0
        ]
        if proc.returncode == 0 and files:
            return files[0], ""
        return None, err_text

    async def download_and_play_url(self, url: str, title: str = "Track") -> Tuple[bool, str]:
        self._play_seq += 1
        req_seq = self._play_seq
        self._user_stopped = False
        self._downloading_count += 1
        _kill_procs(_ACTIVE_ENCODE_PROCS)
        _kill_procs(_ACTIVE_DL_PROCS)

        cookies_path = _find_yt_cookies_file(self.cookies_file)
        cookies_browser = os.environ.get("YT_COOKIES_BROWSER", "").strip()
        is_yt = _is_youtube_url(url)
        video_id = _extract_youtube_id(url) if is_yt else ""

        yt_cmd = _resolve_ytdlp_cmd()
        if yt_cmd is None and (not is_yt or cookies_path or cookies_browser):
            ok_inst, inst_msg = await asyncio.to_thread(_ensure_ytdlp_installed_sync)
            if ok_inst:
                yt_cmd = _resolve_ytdlp_cmd()
            else:
                print(f"[YT-DLP] Unavailable ({inst_msg}) — using HTTP fallbacks", flush=True)

        strategies: List[Tuple[str, List[str], float]] = []
        if cookies_path:
            self._yt_bot_blocked_until = 0.0
            strategies.append(("cookies+ipv4", ["--force-ipv4", "--cookies", cookies_path], 40.0))
        if cookies_browser and is_yt:
            self._yt_bot_blocked_until = 0.0
            strategies.append((
                f"browser:{cookies_browser}",
                ["--force-ipv4", "--cookies-from-browser", cookies_browser],
                30.0,
            ))
        if is_yt:
            if time.monotonic() >= self._yt_bot_blocked_until:
                strategies.extend([
                    ("android_vr", ["--force-ipv4", "--extractor-args", "youtube:player_client=android_vr"], 16.0),
                    ("tv_embedded", ["--force-ipv4", "--extractor-args", "youtube:player_client=tv_embedded"], 14.0),
                ])
        else:
            strategies.append(("default_ipv4", ["--force-ipv4"], 35.0))

        tmp_dir = tempfile.mkdtemp(prefix="jxe_audio_")
        last_err = ""
        saw_cookie_err = is_yt and not strategies
        diag_parts: List[str] = []
        pref_fmt = "bestaudio[protocol^=http][protocol!*=m3u8][ext=m4a]/bestaudio[protocol^=http][protocol!*=m3u8][ext=webm]/bestaudio[protocol!*=m3u8]/bestaudio/best"

        def _stage_for_playback(src_path: str) -> Tuple[str, bool]:
            if src_path.startswith(("http://", "https://")):
                return src_path, False
            ext = os.path.splitext(src_path)[1] or ".bin"
            staged = tempfile.mktemp(prefix="jxe_live_", suffix=ext)
            shutil.move(src_path, staged)
            return staged, True

        try:
            # 1) Try yt-dlp (skipped automatically for 180s if cookieless IP was recently bot-blocked)
            if yt_cmd is not None and strategies:
                consecutive_bot_blocks = 0
                for strat_name, extra_args, t_out in strategies:
                    if req_seq != self._play_seq:
                        return False, "নতুন গান/স্টপ কমান্ড আসায় আগের ডাউনলোড বাতিল হয়েছে।"
                    print(f"[YT-DLP] Trying strategy={strat_name} for {url}", flush=True)
                    fpath, err_text = await self._run_ytdlp_download_attempt(
                        yt_cmd, url, tmp_dir, extra_args,
                        fmt=pref_fmt,
                        timeout=t_out,
                        expected_seq=req_seq,
                    )
                    if err_text == "cancelled":
                        return False, "নতুন গান/স্টপ কমান্ড আসায় আগের ডাউনলোড বাতিল হয়েছে।"
                    if fpath:
                        print(f"[YT-DLP] Success via strategy={strat_name}", flush=True)
                        staged_p, do_clean = _stage_for_playback(fpath)
                        return await self.play_file_into_udp(
                            staged_p, title=_clean_track_title(title, 36), cleanup=do_clean, expected_seq=req_seq
                        )
                    if err_text and "requested format is not available" in err_text.lower():
                        fpath, err_text = await self._run_ytdlp_download_attempt(
                            yt_cmd, url, tmp_dir, extra_args, fmt="bestaudio/best", timeout=t_out, expected_seq=req_seq
                        )
                        if fpath:
                            print(f"[YT-DLP] Success (bestaudio/best) via strategy={strat_name}", flush=True)
                            staged_p, do_clean = _stage_for_playback(fpath)
                            return await self.play_file_into_udp(
                                staged_p, title=_clean_track_title(title, 36), cleanup=do_clean, expected_seq=req_seq
                            )
                    if err_text:
                        last_err = err_text
                        short_line = err_text.splitlines()[-1][:140]
                        print(f"[YT-DLP] Strategy {strat_name} failed: {short_line}", flush=True)
                        if _is_yt_cookies_error(err_text):
                            saw_cookie_err = True
                            if "cookies" not in strat_name and "browser" not in strat_name:
                                consecutive_bot_blocks += 1
                                self._yt_bot_blocked_until = time.monotonic() + 180.0
                                if consecutive_bot_blocks >= 2:
                                    print("[YT-DLP] Repeated YouTube bot-check — switching to cookieless fallbacks", flush=True)
                                    break
                diag_parts.append("YT: bot-check" if saw_cookie_err else f"YT: {last_err.splitlines()[-1][:60] if last_err else 'fail'}")
            elif is_yt and not strategies:
                print("[YT-DLP] Skipping bot-blocked YouTube clients (recent bot-check); using cookieless fallbacks", flush=True)
                diag_parts.append("YT: bot-check(cached)")
            else:
                diag_parts.append("YT: yt-dlp warming")

            # 2) Cookieless fallbacks when YouTube blocks this IP
            if is_yt and req_seq == self._play_seq:
                # 2a) Fast parallel Piped API (exact same YouTube video ID)
                if video_id:
                    print(f"[FALLBACK] Trying Piped API for video_id={video_id}", flush=True)
                    p_path, p_err = await asyncio.to_thread(_download_via_piped_sync, video_id, tmp_dir)
                    if p_path:
                        print("[FALLBACK] Piped API succeeded!", flush=True)
                        staged_p, do_clean = _stage_for_playback(p_path)
                        ok, play_msg = await self.play_file_into_udp(
                            staged_p, title=_clean_track_title(title, 32), cleanup=do_clean, expected_seq=req_seq
                        )
                        return (True, f"{play_msg} [Piped]") if ok else (False, play_msg)
                    print(f"[FALLBACK] Piped failed: {p_err}", flush=True)
                    diag_parts.append(f"Piped: {p_err[:45]}")

                search_title = title.strip()
                if not search_title or search_title.lower() in ("track", "url track", "unknown"):
                    fetched = await asyncio.to_thread(_yt_oembed_title_sync, url)
                    if fetched:
                        search_title = fetched
                        title = fetched
                clean_q = _clean_search_query(search_title) if search_title and search_title.lower() not in ("track", "url track", "unknown") else ""

                if clean_q and req_seq == self._play_seq:
                    # 2b) Direct SoundCloud HTTP API (zero yt-dlp, <2s progressive MP3 or live HLS)
                    print(f"[FALLBACK] Trying SoundCloud API for '{clean_q}'", flush=True)
                    sc_src, sc_title, sc_err = await asyncio.to_thread(_download_via_soundcloud_api_sync, clean_q, tmp_dir)
                    if sc_src and req_seq == self._play_seq:
                        print(f"[FALLBACK] SoundCloud API succeeded: {sc_title}", flush=True)
                        staged_p, do_clean = _stage_for_playback(sc_src)
                        ok, play_msg = await self.play_file_into_udp(
                            staged_p, title=_clean_track_title(sc_title or title, 32), cleanup=do_clean, expected_seq=req_seq
                        )
                        if ok:
                            return True, f"{play_msg} [SoundCloud]"
                        diag_parts.append(f"SC-play: {play_msg[:45]}")
                    elif sc_err:
                        print(f"[FALLBACK] SoundCloud API skipped: {sc_err}", flush=True)
                        diag_parts.append(f"SC-API: {sc_err[:45]}")

                    # 2c) JioSaavn direct HTTP audio (relevance-filtered, great for Bengali/Hindi/Bollywood)
                    if req_seq == self._play_seq:
                        print(f"[FALLBACK] Trying JioSaavn for '{clean_q}'", flush=True)
                        js_path, js_title, js_err = await asyncio.to_thread(_download_via_jiosaavn_sync, clean_q, tmp_dir)
                        if js_path:
                            print(f"[FALLBACK] JioSaavn succeeded: {js_title}", flush=True)
                            staged_p, do_clean = _stage_for_playback(js_path)
                            ok, play_msg = await self.play_file_into_udp(
                                staged_p, title=_clean_track_title(js_title or title, 32), cleanup=do_clean, expected_seq=req_seq
                            )
                            return (True, f"{play_msg} [JioSaavn]") if ok else (False, play_msg)
                        print(f"[FALLBACK] JioSaavn failed: {js_err}", flush=True)
                        diag_parts.append(f"Saavn: {js_err[:45]}")

                    # 2d) Audius open API (zero cookies, direct MP3, relevance-filtered)
                    if req_seq == self._play_seq:
                        print(f"[FALLBACK] Trying Audius for '{clean_q}'", flush=True)
                        au_path, au_title, au_err = await asyncio.to_thread(_download_via_audius_sync, clean_q, tmp_dir)
                        if au_path:
                            print(f"[FALLBACK] Audius succeeded: {au_title}", flush=True)
                            staged_p, do_clean = _stage_for_playback(au_path)
                            ok, play_msg = await self.play_file_into_udp(
                                staged_p, title=_clean_track_title(au_title or title, 32), cleanup=do_clean, expected_seq=req_seq
                            )
                            return (True, f"{play_msg} [Audius]") if ok else (False, play_msg)
                        print(f"[FALLBACK] Audius failed: {au_err}", flush=True)
                        diag_parts.append(f"Audius: {au_err[:45]}")

                    # 2e) SoundCloud via yt-dlp backup
                    if yt_cmd is not None and req_seq == self._play_seq:
                        print(f"[FALLBACK] Trying SoundCloud (yt-dlp) for '{clean_q}'", flush=True)
                        sc_path, sc_err2 = await self._run_ytdlp_download_attempt(
                            yt_cmd,
                            f"scsearch1:{clean_q}",
                            tmp_dir,
                            ["--force-ipv4"],
                            fmt="bestaudio/best",
                            timeout=22.0,
                            no_playlist=False,
                            expected_seq=req_seq,
                        )
                        if sc_path:
                            print("[FALLBACK] SoundCloud (yt-dlp) succeeded!", flush=True)
                            staged_p, do_clean = _stage_for_playback(sc_path)
                            ok, play_msg = await self.play_file_into_udp(
                                staged_p, title=_clean_track_title(title, 32), cleanup=do_clean, expected_seq=req_seq
                            )
                            return (True, f"{play_msg} [SoundCloud]") if ok else (False, play_msg)
                        sc_short = sc_err2.splitlines()[-1][:60] if sc_err2 else "no match"
                        print(f"[FALLBACK] SoundCloud (yt-dlp) failed: {sc_short}", flush=True)
                        diag_parts.append(f"SC-dl: {sc_short[:45]}")

            if req_seq != self._play_seq:
                return False, "নতুন গান/স্টপ কমান্ড আসায় আগের ডাউনলোড বাতিল হয়েছে।"

            summary = " | ".join(diag_parts)
            if saw_cookie_err:
                return (
                    False,
                    f"YouTube bot-check ব্লক করেছে এবং অন্য উৎসেও সঠিক গান পাওয়া যায়নি।\n"
                    f"ডায়াগনস্টিক: {summary}\n\n"
                    "সমাধান:\n"
                    "1) অন্য গানের নাম দিয়ে /search <song> দিন (যেমন সঠিক টাইটেল)।\n"
                    "2) অথবা ব্রাউজার থেকে cookies.txt এক্সপোর্ট করে সরাসরি এই Telegram বটে পাঠান!"
                )
            return False, f"গান ডাউনলোড ব্যর্থ: {summary or last_err[-200:]}"
        except Exception as exc:
            return False, str(exc)
        finally:
            self._downloading_count = max(0, self._downloading_count - 1)
            shutil.rmtree(tmp_dir, ignore_errors=True)

    async def speak_tts(self, text: str) -> Tuple[bool, str]:
        if _edge_tts is None:
            return False, "edge-tts is not installed (`pip install edge-tts`)."
        tmp = tempfile.mktemp(prefix="jxe_tts_", suffix=".mp3")
        try:
            voice = os.environ.get("TTS_VOICE", "en-US-ChristopherNeural")
            comm = _edge_tts.Communicate(text, voice, rate="-6%")
            await comm.save(tmp)
            return await self.play_file_into_udp(tmp, title=f"TTS: {text[:24]}", cleanup=True)
        except Exception as exc:
            if os.path.exists(tmp):
                try:
                    os.remove(tmp)
                except Exception:
                    pass
            return False, f"TTS error: {exc}"

    # ── Background TCP Loops ──────────────────────────────────────────────────
    async def _keepalive_loop(self) -> None:
        while self.is_online:
            try:
                await asyncio.sleep(5.0)
                rc = int(getattr(self.sess, "region_code", 0x19) or 0x19) & 0xFF
                await self._send_lobby(build_keepalive_frame(rc))
                if self.chat_writer and not self.chat_writer.is_closing():
                    await self._send_chat_raw(bytes([0x02, rc]))
            except asyncio.CancelledError:
                break
            except Exception:
                break

    async def _lobby_loop(self) -> None:
        try:
            while self.is_online and self.lobby_reader:
                try:
                    frame = await self._read_exact_frame(self.lobby_reader, timeout=60.0)
                except asyncio.TimeoutError:
                    continue
                if not frame:
                    continue
                msg_type, _flag, body = frame
                if msg_type not in self._seen_lobby_types:
                    self._seen_lobby_types.add(msg_type)
                    print(f"[LOBBY RX] msg=0x{msg_type:02X} flag=0x{_flag:02X} len={len(body)}", flush=True)
                if msg_type == 0x0B:
                    await self._emit("[WARN] Lobby 0x0B notice received; reconnecting ...")
                    break
                if msg_type == 0x06:
                    print(f"[LOBBY 0x06] flag=0x{_flag:02X} len={len(body)} hex={body[:48].hex()}", flush=True)
                    self._handle_friend_packet(body)
                    continue
                if msg_type not in (0x05, 0x08, 0x0E, 0x12):
                    continue
                pb_map = decode_pb(body)
                f2 = _pb_int(pb_map, 2)
                sub = _pb_int(pb_map, 4)
                f5_raw = bytes(pb_map[5]) if isinstance(pb_map.get(5), (bytes, bytearray)) else b""

                if msg_type == 0x05 and f5_raw:
                    f5_flat = decode_pb(f5_raw)
                    # Exact JXE_MusicBOT invite check: f2 == 5 and f4 == 3, group_id = f5[8]
                    if f2 == 5 and sub == 3:
                        owner = _pb_int(f5_flat, 1)
                        gid = _pb_str(f5_flat, 8) or str(_pb_int(f5_flat, 8) or "")
                        print(f"[INVITE] Squad invite from owner={owner} group_id={gid} (auto={self.auto_accept_invites})", flush=True)
                        if self.auto_accept_invites and owner and gid and self.pgen:
                            await self.stop_voice_session()
                            if self.team_code or self.current_room_id:
                                await self._send_lobby(self.pgen.leave_squad())
                                await asyncio.sleep(0.45)
                            self.team_code = ""
                            self.current_room_id = None
                            self.current_squad_id = None
                            self.current_team_chat_id = None
                            self.members = []
                            self._last_squad_join_ts = time.monotonic()
                            await self._send_lobby(self.pgen.accept_squad(owner, gid))
                            await self._emit(f"📩 Squad invite accepted (owner={owner})")
                        continue

                    sq = parse_squad_payload(sub, f5_raw)
                    ev = sq.get("event")
                    nested = _pb_decode_nested(f5_raw)
                    v_room, v_sq = _try_parse_voice_info(nested)
                    v_voice_id = _normalize_voice_chat_id(v_room or "", self.region) if v_room else ""

                    prev_member_count = len(self.members)
                    if sq.get("team_code"):
                        self.team_code = str(sq["team_code"])
                    if sq.get("leader_id"):
                        self.leader_id = int(sq["leader_id"])
                    if sq.get("members"):
                        self.members = sq["members"]
                    new_member_count = len(self.members)

                    f5_dbg = {k: nested.get(k) for k in (1, 8, 11, 14, 16, 17, 31, 33) if nested.get(k) is not None}
                    if not f5_dbg and isinstance(nested.get(3), dict):
                        f5_dbg = {f"3.{k}": nested[3].get(k) for k in (1, 11, 14, 16, 17, 31, 33) if nested[3].get(k) is not None}
                    print(
                        f"[TEAM F5] f2={f2} sub={sub} fields={f5_dbg} -> room={v_room} norm={v_voice_id} members={new_member_count}",
                        flush=True,
                    )

                    default_track = self._resolve_default_audio()
                    if v_voice_id and v_voice_id != self.current_room_id:
                        self.current_room_id = v_voice_id
                        self.current_squad_id = v_sq or sq.get("group_session_id") or 0
                        chat_room_id = str(sq.get("group_room_id") or nested.get(14) or v_room or v_voice_id)
                        if self.pgen:
                            owner_id = self.leader_id or (self.sess.account_id if self.sess else 0)
                            if owner_id:
                                await self._send_chat_raw(self.pgen.auth_team_chat(owner_id, chat_room_id))
                                self.current_team_chat_id = chat_room_id
                                print(f"[CHAT] Subscribed team chat (owner={owner_id} room={chat_room_id})", flush=True)
                                if new_member_count >= 2 or owner_id != self.pgen.account_id:
                                    await self.send_team_chat(
                                        "[00FF00]JXE Music Bot connected! Type /help for commands.",
                                        chat_id=owner_id,
                                        chat_type=0,
                                    )
                        asyncio.create_task(
                            self.trigger_music_pipeline(
                                v_voice_id,
                                self.current_squad_id or 0,
                                audio_file=default_track,
                                cleanup=False,
                            )
                        )
                    elif prev_member_count <= 1 and new_member_count >= 2:
                        # Player just joined our solo squad — notify team chat & ensure voice is live + playing
                        print(f"[SQUAD] Player joined squad (members={new_member_count})", flush=True)
                        if self.pgen:
                            owner_id = self.leader_id or (self.sess.account_id if self.sess else 0)
                            if owner_id:
                                await self.send_team_chat(
                                    "[00FF00]Welcome! JXE Music Bot ready — use /help, /search, /play, /stop!",
                                    chat_id=owner_id,
                                    chat_type=0,
                                )
                        voice_alive = bool(self.voice_client and self.voice_client.is_running and self._voice_ready)
                        if not voice_alive and self.current_room_id:
                            asyncio.create_task(
                                self.trigger_music_pipeline(
                                    self.current_room_id,
                                    self.current_squad_id or 0,
                                    audio_file=default_track,
                                    cleanup=False,
                                )
                            )
                        elif voice_alive:
                            asyncio.create_task(self.refresh_voice_mic(force=True))
                            if default_track and self.voice_client and not self.voice_client.has_audio() and self._downloading_count == 0 and not self._user_stopped:
                                asyncio.create_task(
                                    self.play_file_into_udp(
                                        default_track,
                                        title=os.path.basename(default_track),
                                        cleanup=False,
                                        is_auto=True,
                                    )
                                )

                    if self.team_code and self.current_room_id:
                        self._squad_created_ev.set()
                    if ev == "SQUAD_LEFT":
                        left_uid = int(sq.get("account_id") or 0)
                        my_uid = int(self.sess.account_id) if self.sess else 0
                        if left_uid and my_uid and left_uid != my_uid:
                            self.members = [m for m in self.members if int(m.get("account_id") or 0) != left_uid]
                        elif (time.monotonic() - self._last_squad_join_ts) < 2.0:
                            print("[SQUAD] Ignored stale SQUAD_LEFT right after join/accept", flush=True)
                        else:
                            await self.stop_voice_session()
                            self.current_room_id = None
                            self.current_squad_id = None
                            self.team_code = ""
                            self.members = []
        except asyncio.CancelledError:
            return
        except (asyncio.IncompleteReadError, asyncio.TimeoutError, ConnectionError, OSError) as exc:
            print(f"[LOBBY CLOSED] {exc}", flush=True)
        except Exception as exc:
            print(f"[LOBBY ERR] {exc}", flush=True)
        finally:
            self.is_online = False

    async def _accept_and_notify_friend(self, target_uid: int) -> bool:
        if not self.sess or target_uid in self._accepted_friends:
            return False
        ok, st = await asyncio.to_thread(api_accept_friend, self.sess, target_uid)
        if ok:
            self._accepted_friends.add(target_uid)
            await self._emit(f"🤝 Friend accepted: {target_uid}")
        else:
            print(f"[FRIEND] Failed to accept {target_uid} (HTTP {st})", flush=True)
        return ok

    async def accept_pending_friends(self, notify: bool = False) -> Tuple[int, int]:
        if not self.sess:
            return 0, 0
        now = time.monotonic()
        pending, st, raw = await asyncio.to_thread(api_get_friend_requests_diag, self.sess)
        self.last_friend_diag = f"HTTP {st}, {len(raw)}B, found={len(pending)}"
        if raw and not pending:
            self.last_friend_diag += f", hex={raw[:24].hex()}"
        accepted = 0
        for uid in pending:
            if uid in self._accepted_friends:
                continue
            if now < self._friend_retry_after.get(uid, 0.0):
                continue
            ok, _ = await asyncio.to_thread(api_accept_friend, self.sess, uid)
            if ok:
                self._accepted_friends.add(uid)
                self._friend_retry_after.pop(uid, None)
                accepted += 1
            else:
                self._friend_retry_after[uid] = now + 60.0
        if accepted and notify:
            await self._emit(f"🤝 Auto-accepted {accepted} pending friend request(s).")
        return accepted, len(pending)

    async def _friend_poll_loop(self) -> None:
        """Periodically poll /GetFriendRequestList so requests never get missed."""
        while self.is_online:
            try:
                if self.auto_accept_friends and self.sess:
                    await self.accept_pending_friends(notify=True)
                await asyncio.sleep(10.0)
            except asyncio.CancelledError:
                break
            except Exception as exc:
                print(f"[FRIEND POLL ERR] {exc}", flush=True)
                await asyncio.sleep(15.0)

    def _handle_friend_packet(self, body: bytes) -> bool:
        if not body or not self.sess:
            return False
        pb_map = decode_pb(body)
        f1 = _pb_int(pb_map, 1)
        f2 = _pb_int(pb_map, 2)
        f4 = _pb_int(pb_map, 4)
        f5_raw = bytes(pb_map[5]) if isinstance(pb_map.get(5), (bytes, bytearray)) else b""
        f5d = decode_pb(f5_raw) if f5_raw else {}
        t_uid = _pb_int(f5d, 1)
        f7 = _pb_int(f5d, 7)
        f12 = _pb_int(f5d, 12)
        print(f"[FRIEND PKT] f1={f1} f2={f2} f4={f4} uid={t_uid} f7={f7} f12={f12}", flush=True)
        if not t_uid or t_uid == self.sess.account_id:
            return False
        if f4 == 3:
            self._accepted_friends.discard(t_uid)
            self._friend_retry_after.pop(t_uid, None)
            print(f"[FRIEND] Removed by uid={t_uid}", flush=True)
            return True
        if f4 == 1 and t_uid >= 100000:
            if self.auto_accept_friends:
                asyncio.create_task(self._accept_and_notify_friend(t_uid))
            else:
                print(f"[FRIEND] Auto-accept OFF; skipped uid={t_uid}", flush=True)
            return True
        return False

    async def _chat_loop(self) -> None:
        try:
            while self.is_online and self.chat_reader:
                try:
                    frame = await self._read_chat_frame(self.chat_reader, timeout=60.0)
                except asyncio.TimeoutError:
                    continue
                if not frame:
                    continue
                msg_type, _flag, body = frame
                if msg_type == 0x06 and body:
                    self._handle_friend_packet(body)
                    continue
                if msg_type != 0x12 or not body:
                    if msg_type not in (0x02, 0x03, 0x1E) and msg_type < 0x80:
                        print(f"[CHAT RX] ignored msg_type=0x{msg_type:02X} len={len(body)}", flush=True)
                    continue

                def _on_chat_done(t: asyncio.Task) -> None:
                    self._chat_tasks.discard(t)
                    if not t.cancelled():
                        exc = t.exception()
                        if exc is not None:
                            print(f"[CHAT CMD ERR] {type(exc).__name__}: {exc}", flush=True)

                task = asyncio.create_task(self._handle_ingame_chat(body))
                self._chat_tasks.add(task)
                task.add_done_callback(_on_chat_done)
        except asyncio.CancelledError:
            for t in list(self._chat_tasks):
                t.cancel()
            return
        except (asyncio.IncompleteReadError, ConnectionError, OSError) as exc:
            print(f"[CHAT CLOSED] {exc}", flush=True)
        except Exception as exc:
            print(f"[CHAT ERR] {exc}", flush=True)

    async def _handle_ingame_chat(self, body: bytes) -> None:
        pb_map = decode_pb(body)
        f5_raw = bytes(pb_map[5]) if isinstance(pb_map.get(5), (bytes, bytearray)) else b""
        if not f5_raw or not self.sess:
            return
        f5 = decode_pb(f5_raw)
        sender_uid = _pb_int(f5, 1)
        chat_id = _pb_int(f5, 2)
        chat_type = _pb_int(f5, 3) or 0
        msg = _pb_str(f5, 4).strip()
        if not sender_uid or sender_uid == self.sess.account_id or not msg:
            return

        reply_id = sender_uid if chat_type == 2 else (chat_id or self.leader_id or self.sess.account_id or sender_uid)
        self.last_chat_id = reply_id
        self.last_chat_type = chat_type
        print(f"[CHAT IN] uid={sender_uid} chat_id={chat_id} type={chat_type} msg={msg}", flush=True)
        low = msg.lower()

        async def say(text: str) -> None:
            raw = str(text or "").strip()
            if not raw:
                return
            # Split long replies so Free Fire chat doesn't silently truncate/drop them
            chunks: List[str] = []
            cur = ""
            for line in raw.splitlines():
                if len(line) > 210:
                    while len(line) > 210:
                        if cur:
                            chunks.append(cur)
                            cur = ""
                        chunks.append(line[:210])
                        line = line[210:]
                if not cur:
                    cur = line
                elif len(cur) + 1 + len(line) <= 210:
                    cur = f"{cur}\n{line}"
                else:
                    chunks.append(cur)
                    cur = line
            if cur:
                chunks.append(cur)
            for idx_c, chunk in enumerate(chunks[:6]):
                ok_s = await self.send_team_chat(chunk, chat_id=reply_id, chat_type=chat_type)
                print(f"[CHAT OUT] to={reply_id} type={chat_type} ok={ok_s} msg={chunk.replace(chr(10), ' | ')[:90]}", flush=True)
                if not ok_s:
                    print("[CHAT SEND FAILED] chat_writer unavailable", flush=True)
                    break
                if idx_c + 1 < len(chunks):
                    await asyncio.sleep(0.25)

        parts = msg.split(None, 1)
        cmd = parts[0].lower()
        rest = parts[1].strip() if len(parts) > 1 else ""

        if cmd in ("/start", "/help", "/cmds"):
            await say(
                "[00FFFF]JXE Commands (1/2):\n"
                "/status | /create | /reconnect | /join <tc> | /leave\n"
                "/mic | /voicetest | /search <song> | /play [num|song|url]\n"
                "/playlist | /remove <num> | /clear | /stop | /tts <txt>"
            )
            await say(
                "[00FFFF]JXE Commands (2/2):\n"
                "/chat <msg> | /bio <txt> | /emote <id> | /friend <uid>\n"
                "/acceptall | /autoaccept [on|off] | /ai <msg|on|off>\n"
                "/accounts | /addaccount <uid> <pass> [reg] | /use <n|uid>\n"
                "/delaccount <n|uid> | /cookies [clear] | /updateyt"
            )
        elif cmd == "/addaccount":
            toks = rest.split()
            a_uid = a_pw = ""
            a_reg = self.region or "BD"
            if len(toks) >= 2 and ":" not in toks[0]:
                a_uid, a_pw = toks[0], toks[1]
                if len(toks) >= 3:
                    a_reg = toks[2].upper()
            elif toks and ":" in toks[0]:
                a_uid, a_pw = toks[0].split(":", 1)
                if len(toks) >= 2:
                    a_reg = toks[1].upper()
            if not a_uid.strip() or not a_pw.strip():
                await say("[FFFF00]Usage: /addaccount UID PASSWORD [REGION]")
                return
            _upsert_account(self.accounts_path, a_uid.strip(), a_pw.strip(), a_reg)
            await say(f"[00FFFF]Saved {a_uid.strip()} ({a_reg}). Switching...")
            ok, info = await self.switch_account(a_uid.strip(), a_pw.strip(), region=a_reg)
            await say(f"[00FF00]Switched! TC:{info}" if ok else f"[FF0000]Saved, login failed: {info[:80]}")
        elif cmd == "/accounts":
            accs = _load_all_accounts(self.accounts_path)
            if not accs:
                await say("[FFFF00]No saved accounts. Use /addaccount UID PASS")
                return
            lines = ["[FFFF00]Accounts:"]
            for i, a in enumerate(accs[:8]):
                mark = " *" if a["uid"] == self.uid else ""
                lines.append(f"{i+1}. {a['uid']} ({a.get('region','BD')}){mark}")
            lines.append("[00FF00]/use <num|uid> | /delaccount <num|uid>")
            await say("\n".join(lines))
        elif cmd == "/use":
            if not rest:
                await say("[FFFF00]Usage: /use <num|UID>")
                return
            target = rest.split()[0].strip()
            accs = _load_all_accounts(self.accounts_path)
            chosen: Optional[Dict[str, str]] = None
            if target.isdigit() and 1 <= int(target) <= len(accs):
                chosen = accs[int(target) - 1]
            if chosen is None:
                for a in accs:
                    if a["uid"] == target:
                        chosen = a
                        break
            if chosen is None:
                await say("[FF0000]Account not found. Check /accounts")
                return
            await say(f"[00FFFF]Switching to {chosen['uid']} ({chosen['region']})...")
            ok, info = await self.switch_account(chosen["uid"], chosen["password"], region=chosen["region"])
            await say(f"[00FF00]New TC: {info}" if ok else f"[FF0000]Switch failed: {info[:80]}")
        elif cmd == "/delaccount":
            if not rest:
                await say("[FFFF00]Usage: /delaccount <num|UID>")
                return
            removed, _ = _delete_account(self.accounts_path, rest.split()[0].strip())
            await say(f"[00FF00]Deleted: {removed}" if removed else "[FF0000]Account not found.")
        elif cmd == "/create":
            await say("[00FFFF]Creating new squad...")
            ok, info = await self.create_new_squad(reconnected=False)
            await say(f"[00FF00]New TC: {info}" if ok else f"[FF0000]Create failed: {info[:80]}")
        elif cmd == "/reconnect":
            await say("[00FFFF]Reconnecting...")
            ok, info = await self.connect_and_create_team(reconnected=True)
            await say(f"[00FF00]Reconnected! TC: {info}" if ok else f"[FF0000]Reconnect failed: {info[:80]}")
        elif cmd == "/join":
            if not rest:
                await say("[FFFF00]Usage: /join TEAMCODE")
                return
            tc = rest.split()[0].strip()
            await say(f"[00FFFF]Joining team {tc}...")
            ok, info = await self.join_squad_code(tc)
            await say(f"[00FF00]{info[:120]}" if ok else f"[FF0000]{info[:100]}")
        elif cmd == "/mic":
            ok = await self.open_voice_mic()
            if ok:
                await say("[00FF00]Voice mic reconnecting...")
            else:
                await say("[FF0000]Join/create a team first (/create or /join).")
        elif cmd == "/voicetest":
            if not self.current_room_id:
                await say("[FF0000]No team room yet! Use /create or /join.")
                return
            await say("[00FFFF]Running voice test beep...")
            wav = tempfile.mktemp(prefix="jxe_vtest_", suffix=".wav")
            _generate_test_beep_wav(wav, duration=2.0, freq=520.0)
            ok, info = await self.play_file_into_udp(wav, title="Voice Test Beep", cleanup=True)
            vc = self.voice_client
            rx = vc.rx_count if vc else 0
            prx = vc.peer_rx_count if vc else 0
            tx = vc.tx_audio_count if vc else 0
            acks = self._voice_acks
            verr = f" err={self.last_voice_error}" if self.last_voice_error else ""
            prefix = "[00FF00]" if ok else "[FF0000]"
            await say(
                f"{prefix}{info[:100]}\n"
                f"CID:{self._voice_chat_id or '-'} 1F={acks.get('0x1f')} 24={acks.get('0x24')} 38={acks.get('0x38')} RX={rx} PRX={prx} TX={tx}{verr}"
            )
        elif cmd == "/search":
            if not rest:
                await say("[FFFF00]Usage: /search <song name>")
                return
            await say(f"[00FFFF]Searching: {rest[:30]}...")
            res = await self.search_youtube(rest)
            if not res:
                await say("[FF0000]No results found.")
                return
            lines = [f"[FFFF00]Results: {rest[:20]}"]
            for i, item in enumerate(res[:5]):
                lines.append(f"[FFFFFF]{i+1}. [00FFFF]{_clean_track_title(item['title'], 22)} ({item['duration']})")
            lines.append("[00FF00]Reply 1-5 to play")
            await say("\n".join(lines))
        elif msg in ("1", "2", "3", "4", "5") and self.temp_search_results:
            idx = int(msg) - 1
            if 0 <= idx < len(self.temp_search_results):
                sel = self.temp_search_results[idx]
                self.music_playlist.append(sel)
                self.temp_search_results.clear()
                await say(f"[00FF00]Loading: [00FFFF]{_clean_track_title(sel['title'], 24)}")
                ok, info = await self.download_and_play_url(sel["url"], sel["title"])
                await say(f"[00FF00]{info[:150]}" if ok else f"[FF0000]{info[:140]}")
        elif cmd == "/play":
            if not rest:
                if not self.music_playlist:
                    def_track = self._resolve_default_audio()
                    if def_track:
                        await say(f"[00FFFF]Playing default: {os.path.basename(def_track)}")
                        ok, info = await self.play_file_into_udp(def_track, title="Default Track", cleanup=False)
                        await say(f"[00FF00]{info[:150]}" if ok else f"[FF0000]{info[:140]}")
                    else:
                        await say("[FFFF00]Playlist empty! Use /play <song> or /search <song>")
                else:
                    sel = self.music_playlist[0]
                    await say(f"[00FF00]Loading: [00FFFF]{_clean_track_title(sel['title'], 24)}")
                    ok, info = await self.download_and_play_url(sel["url"], sel["title"])
                    await say(f"[00FF00]{info[:150]}" if ok else f"[FF0000]{info[:140]}")
            elif rest.isdigit():
                idx = int(rest) - 1
                if 0 <= idx < len(self.music_playlist):
                    sel = self.music_playlist[idx]
                    await say(f"[00FF00]Loading: [00FFFF]{_clean_track_title(sel['title'], 24)}")
                    ok, info = await self.download_and_play_url(sel["url"], sel["title"])
                    await say(f"[00FF00]{info[:150]}" if ok else f"[FF0000]{info[:140]}")
                else:
                    await say(f"[FF0000]Invalid num (1-{len(self.music_playlist)}). Check /playlist")
            elif rest.startswith(("http://", "https://")):
                await say("[00FFFF]Loading URL...")
                ok, info = await self.download_and_play_url(rest, "Direct Link")
                await say(f"[00FF00]{info[:150]}" if ok else f"[FF0000]{info[:140]}")
            else:
                local_path = self._resolve_local_audio_arg(rest)
                if local_path:
                    await say(f"[00FFFF]Playing local: {os.path.basename(local_path)}")
                    ok, info = await self.play_file_into_udp(local_path, title=os.path.basename(local_path), cleanup=False)
                    await say(f"[00FF00]{info[:150]}" if ok else f"[FF0000]{info[:140]}")
                    return
                await say(f"[00FFFF]Searching: {rest[:28]}...")
                res = await self.search_youtube(rest)
                if not res:
                    await say("[FF0000]Song not found. Try /search <name>")
                    return
                sel = res[0]
                self.music_playlist.append(sel)
                await say(f"[00FF00]Loading: [00FFFF]{_clean_track_title(sel['title'], 24)}")
                ok, info = await self.download_and_play_url(sel["url"], sel["title"])
                await say(f"[00FF00]{info[:150]}" if ok else f"[FF0000]{info[:140]}")
        elif cmd == "/playlist":
            if not self.music_playlist:
                await say("[FFFF00]Playlist empty! Use /play <song> or /search <song>")
                return
            lines = ["[FFFF00]Playlist:"]
            for i, s in enumerate(self.music_playlist[:8]):
                lines.append(f"{i+1}. {_clean_track_title(s['title'], 22)} ({s.get('duration', '?')})")
            lines.append("[00FF00]/play <num> | /remove <num> | /clear")
            await say("\n".join(lines))
        elif cmd == "/remove":
            if not rest.isdigit():
                await say("[FFFF00]Usage: /remove <num>")
                return
            idx = int(rest) - 1
            if 0 <= idx < len(self.music_playlist):
                rem = self.music_playlist.pop(idx)
                await say(f"[00FF00]Removed: {_clean_track_title(rem['title'], 24)}")
            else:
                await say("[FF0000]Invalid num. Check /playlist")
        elif cmd == "/clear":
            self.music_playlist.clear()
            await say("[00FF00]Playlist cleared.")
        elif cmd == "/stop":
            if bot_stopped := self.stop_current_audio():
                await say("[FF0000]Music stopped.")
            else:
                await say("[FFFF00]Nothing playing right now.")
        elif cmd == "/tts":
            if not rest:
                await say("[FFFF00]Usage: /tts <text>")
                return
            ok, info = await self.speak_tts(rest)
            await say(f"[00FF00]{info[:120]}" if ok else f"[FF0000]{info[:120]}")
        elif cmd == "/chat":
            if not rest:
                await say("[FFFF00]Usage: /chat <message>")
                return
            await say(rest[:190])
        elif cmd == "/bio":
            if not rest:
                await say("[FFFF00]Usage: /bio <new bio>")
                return
            ok, st = await asyncio.to_thread(api_change_bio, self.sess, rest)
            await say("[00FF00]Bio updated!" if ok else f"[FF0000]Bio failed HTTP {st}")
        elif cmd == "/emote":
            if not rest.isdigit():
                await say("[FFFF00]Usage: /emote <EmoteID>")
                return
            ok, msg_em = await self.perform_emote(int(rest))
            await say(f"[00FF00]{msg_em}" if ok else f"[FF0000]Emote failed: {msg_em}")
        elif cmd == "/friend":
            if not rest.isdigit():
                await say("[FFFF00]Usage: /friend <AccountUID>")
                return
            t_uid = int(rest)
            ok, st = await asyncio.to_thread(api_accept_friend, self.sess, t_uid)
            if ok:
                self._accepted_friends.add(t_uid)
            await say(f"[00FF00]Friend accepted ({t_uid})!" if ok else f"[FF0000]Friend failed HTTP {st}")
        elif cmd == "/acceptall":
            accepted, total = await self.accept_pending_friends(notify=False)
            await say(f"[00FF00]Accepted {accepted}/{total} pending friend requests.")
        elif cmd == "/autoaccept":
            val = rest.lower()
            if val in ("on", "1", "true"):
                self.auto_accept_friends = True
                accepted, total = await self.accept_pending_friends(notify=False)
                await say(f"[00FF00]Auto-accept ON ({accepted}/{total} accepted)")
            elif val in ("off", "0", "false"):
                self.auto_accept_friends = False
                await say("[FFFF00]Auto-accept OFF")
            else:
                await say(f"[00FFFF]Auto-accept: {'ON' if self.auto_accept_friends else 'OFF'} (/autoaccept on|off)")
        elif cmd == "/aion":
            self.ai_chat_enabled = True
            await say("[00FF00]AI Chat ON!")
        elif cmd == "/aioff":
            self.ai_chat_enabled = False
            await say("[FFFF00]AI Chat OFF!")
        elif cmd == "/ai":
            low_rest = rest.lower()
            if not rest:
                await say("[FFFF00]Usage: /ai <question> | /ai on | /ai off")
            elif low_rest in ("on", "1", "true"):
                self.ai_chat_enabled = True
                await say("[00FF00]AI Chat ON!")
            elif low_rest in ("off", "0", "false"):
                self.ai_chat_enabled = False
                await say("[FFFF00]AI Chat OFF!")
            else:
                ans = await asyncio.to_thread(api_ai_reply, rest, str(sender_uid))
                await say(f"[00FFFF]{ans[:185]}" if ans else "[FF0000]AI failed (check GROQ_API_KEY).")
        elif cmd in ("/cookies", "/delcookies"):
            cpath = _find_yt_cookies_file(self.cookies_file)
            if cmd == "/delcookies" or rest.lower() in ("clear", "del", "delete", "remove"):
                if cpath and os.path.isfile(cpath):
                    try:
                        os.remove(cpath)
                        await say(f"[00FF00]Deleted cookies: {os.path.basename(cpath)}")
                    except Exception as exc:
                        await say(f"[FF0000]Delete err: {str(exc)[:80]}")
                else:
                    await say("[FFFF00]No cookies.txt saved.")
            elif cpath:
                await say(f"[00FF00]Cookies active: {os.path.basename(cpath)} ({os.path.getsize(cpath)}B)")
            else:
                await say("[FFFF00]No cookies.txt saved (using cookieless fallback).")
        elif cmd == "/updateyt":
            await say("[00FFFF]Updating yt-dlp...")
            ok, info = await asyncio.to_thread(_update_ytdlp_sync, True)
            await say(f"[00FF00]yt-dlp {info[:100]}" if ok else f"[FF0000]{info[:110]}")
        elif cmd == "/status":
            vc = self.voice_client
            if vc and vc.is_running:
                v_str = f"ON(rx={vc.rx_count},tx={vc.tx_audio_count})"
                playing = vc.current_title or "Idle"
            else:
                v_str = "OFF"
                playing = "Idle"
            acks = self._voice_acks
            verr = f" | Err:{self.last_voice_error[:40]}" if self.last_voice_error else ""
            await say(
                f"[00FF00]TC:{self.team_code or '-'} | Voice:{v_str} | "
                f"ACKs:1F={acks.get('0x1f')}/24={acks.get('0x24')}/38={acks.get('0x38')}\n"
                f"AI:{'ON' if self.ai_chat_enabled else 'OFF'} | AutoAcc:{'ON' if self.auto_accept_friends else 'OFF'} | {playing}{verr}"
            )
        elif cmd == "/leave":
            await say("[00FF00]Leaving team.")
            await self.leave_squad()
        elif msg.startswith("/"):
            await say("[FF0000]Unknown command! Use /help")
        elif self.ai_chat_enabled and os.environ.get("GROQ_API_KEY", "").strip():
            ans = await asyncio.to_thread(api_ai_reply, msg, str(sender_uid))
            if ans:
                await say(f"[00FF00]{ans[:190]}")
            else:
                await say("[FF0000]AI failed to reply. Check GROQ_API_KEY / log.")

    async def switch_account(self, uid: str, password: str, region: Optional[str] = None) -> Tuple[bool, str]:
        await self.stop_voice_session()
        await self._close_sockets()
        self.sess = None
        self.pgen = None
        self.team_code = ""
        self.current_room_id = None
        self.current_squad_id = None
        self.current_team_chat_id = None
        self.members = []
        self._accepted_friends.clear()
        self._friend_retry_after.clear()
        self.uid = uid.strip()
        self.password = password.strip()
        if region:
            self.region = region.strip().upper()
        return await self.connect_and_create_team(reconnected=False)

    async def supervise_forever(self) -> None:
        self.running = True
        if not getattr(self, "_ffmpeg_warmed", False):
            self._ffmpeg_warmed = True
            asyncio.create_task(asyncio.to_thread(_ensure_ffmpeg_available_sync))
        if not getattr(self, "_ytdlp_warmed", False):
            self._ytdlp_warmed = True
            asyncio.create_task(asyncio.to_thread(_ensure_ytdlp_installed_sync))
        while self.running:
            if not self.uid or not self.password:
                if self.auto_guest:
                    await self._emit(f"⏳ কোনো UID/Password নেই — অটোমেটিক নতুন {self.region} Guest অ্যাকাউন্ট তৈরি হচ্ছে...")
                    try:
                        acc = await asyncio.to_thread(auto_create_guest_account, self.region, "", True)
                        self.uid = acc["uid"]
                        self.password = acc["password"]
                        self.region = acc["region"]
                        _upsert_account(self.accounts_path, self.uid, self.password, self.region)
                        await self._emit(
                            f"🎉 Auto-Guest তৈরি হয়েছে!\n"
                            f"🆔 UID: {self.uid}\n"
                            f"👤 Nick: {acc['nickname']} ({self.region})\n"
                            f"⏳ লগইন করে টিম তৈরি হচ্ছে..."
                        )
                    except Exception as exc:
                        await self._emit(f"⚠️ Auto-Guest তৈরি ব্যর্থ ({exc}) — ৫ সেকেন্ড পর আবার চেষ্টা করা হচ্ছে...")
                        await asyncio.sleep(5.0)
                        continue
                else:
                    await asyncio.sleep(2.0)
                    continue
            if not self.is_online:
                try:
                    ok, info = await self.connect_and_create_team(reconnected=bool(self.sess))
                except Exception as exc:
                    ok, info = False, f"{type(exc).__name__}: {exc}"
                if not ok:
                    await self._emit(f"[RETRY] {info} — retrying in 5s ...")
                    await asyncio.sleep(5.0)
                    continue
            await asyncio.sleep(2.0)

    def status_text(self) -> str:
        voice_state = "OFF"
        now_playing = "None"
        if self.voice_client and self.voice_client.is_running:
            vc = self.voice_client
            if vc.rx_count > 0:
                voice_state = f"CONNECTED (rx={vc.rx_count}, peer_rx={vc.peer_rx_count}, tx={vc.tx_audio_count})"
            else:
                voice_state = f"NO UDP REPLY (rx=0, tx={vc.tx_audio_count}) ⚠️"
            now_playing = vc.current_title or "Idle (Silence)"
        return (
            f"🟢 Online: {'YES' if self.is_online else 'NO'}\n"
            f"🆔 Account ID: {self.sess.account_id if self.sess else '-'}\n"
            f"🌍 Region: {self.region}\n"
            f"🎟 Team Code: {self.team_code or 'None'}\n"
            f"🏠 Room ID: {self.current_room_id or '-'}\n"
            f"👥 Members: {len(self.members)}\n"
            f"🔊 Voice UDP: {voice_state}\n"
            f"✅ Voice ACKs: 1F={self._voice_acks.get('0x1f')} | 24={self._voice_acks.get('0x24')} | 38={self._voice_acks.get('0x38')}\n"
            f"🎵 Playing: {now_playing}\n"
            f"📃 Playlist: {len(self.music_playlist)} tracks\n"
            f"🤝 Auto Friend Accept: {'ON' if self.auto_accept_friends else 'OFF'} | Auto Squad Invite: {'ON' if self.auto_accept_invites else 'OFF'}"
        )


# ── Telegram Control Bot Integration ──────────────────────────────────────────
def _load_all_accounts(path: str) -> List[Dict[str, str]]:
    p = Path(path)
    if not p.is_file():
        return []
    out: List[Dict[str, str]] = []
    for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or ":" not in line:
            continue
        parts = line.split(":")
        if len(parts) >= 2 and parts[0].strip() and parts[1].strip():
            out.append({
                "uid": parts[0].strip(),
                "password": parts[1].strip(),
                "region": (parts[2].strip().upper() if len(parts) >= 3 and parts[2].strip() else "BD"),
            })
    return out


def _save_all_accounts(path: str, accounts: List[Dict[str, str]]) -> None:
    lines = ["# One account per line: UID:PASSWORD:REGION"]
    for a in accounts:
        reg = (a.get("region") or "BD").upper()
        lines.append(f"{a['uid']}:{a['password']}:{reg}")
    Path(path).write_text("\n".join(lines) + "\n", encoding="utf-8")


def _upsert_account(path: str, uid: str, password: str, region: str = "BD") -> List[Dict[str, str]]:
    uid = uid.strip()
    password = password.strip()
    region = (region or "BD").strip().upper()
    accounts = [a for a in _load_all_accounts(path) if a["uid"] != uid]
    accounts.append({"uid": uid, "password": password, "region": region})
    _save_all_accounts(path, accounts)
    return accounts


def _delete_account(path: str, target: str) -> Tuple[Optional[str], List[Dict[str, str]]]:
    accounts = _load_all_accounts(path)
    removed_uid: Optional[str] = None
    if target.isdigit():
        idx = int(target) - 1
        if 0 <= idx < len(accounts):
            removed_uid = accounts.pop(idx)["uid"]
    if removed_uid is None:
        new_list = [a for a in accounts if a["uid"] != target]
        if len(new_list) != len(accounts):
            removed_uid = target
            accounts = new_list
    if removed_uid is not None:
        _save_all_accounts(path, accounts)
    return removed_uid, accounts


def _load_accounts_file(path: str) -> Optional[Tuple[str, str]]:
    accs = _load_all_accounts(path)
    if not accs:
        return None
    return accs[0]["uid"], accs[0]["password"]


def _parse_admin_ids(raw: str) -> Set[int]:
    ids: Set[int] = set()
    for part in str(raw or "").split(","):
        s = part.strip()
        if s.isdigit():
            ids.add(int(s))
    return ids


def run_telegram_bot(bot: JxeTeamMusicBot, token: str, admin_ids: Set[int], accounts_path: str = "accounts.txt") -> None:
    if not _HAS_PTB:
        raise SystemExit(
            'python-telegram-bot is missing. Install: pip install "python-telegram-bot>=21,<23"'
        )
    if not token:
        raise SystemExit("TELEGRAM_BOT_TOKEN set করুন (.env বা environment variable বা --token)।")
    if not admin_ids:
        raise SystemExit("TELEGRAM_ADMIN_IDS set করুন (আপনার numeric Telegram ID)।")

    game_loop = asyncio.new_event_loop()
    search_cache: Dict[int, List[Dict[str, str]]] = {}

    def _game_thread() -> None:
        asyncio.set_event_loop(game_loop)
        game_loop.run_forever()

    threading.Thread(target=_game_thread, daemon=True).start()

    def game_call(coro: Coroutine[Any, Any, Any], timeout: float = 120.0) -> Any:
        return asyncio.run_coroutine_threadsafe(coro, game_loop).result(timeout=timeout)

    def _is_admin(update: Update) -> bool:
        user = update.effective_user
        return bool(user and user.id in admin_ids)

    import functools
    import logging

    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
    )
    logging.getLogger("httpx").setLevel(logging.WARNING)

    def admin_only(func):
        @functools.wraps(func)
        async def wrapper(update: Update, context: ContextTypes.DEFAULT_TYPE):
            user = update.effective_user
            if not _is_admin(update):
                uid_str = str(user.id) if user else "unknown"
                print(f"[TELEGRAM] Blocked non-admin user_id={uid_str} (allowed={sorted(admin_ids)})", flush=True)
                if update.effective_message:
                    await update.effective_message.reply_text(
                        f"⛔ আপনার Telegram ID ({uid_str}) অনুমোদিত নয়।\n"
                        f"TELEGRAM_ADMIN_IDS-এ {uid_str} বসিয়ে বটটি রিস্টার্ট করুন।"
                    )
                return
            return await func(update, context)
        return wrapper

    COMMUNITY_CHANNEL_URL = "https://t.me/FTCGamerCommunity"

    def main_menu_keyboard() -> InlineKeyboardMarkup:
        return InlineKeyboardMarkup([
            [
                InlineKeyboardButton("📢 Join FTC Gamer Community", url=COMMUNITY_CHANNEL_URL),
            ],
            [
                InlineKeyboardButton("📊 Status", callback_data="act:status"),
                InlineKeyboardButton("🆕 New Team", callback_data="act:create"),
            ],
            [
                InlineKeyboardButton("👤 Accounts", callback_data="act:accounts"),
                InlineKeyboardButton("🎲 Auto Guest", callback_data="act:newguest"),
            ],
            [
                InlineKeyboardButton("🔊 Mic Connect", callback_data="act:mic"),
                InlineKeyboardButton("⏹ Stop Music", callback_data="act:stop"),
            ],
            [
                InlineKeyboardButton("📃 Playlist", callback_data="act:playlist"),
                InlineKeyboardButton("🚪 Leave Team", callback_data="act:leave"),
            ],
        ])

    async def start_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        if not _is_admin(update):
            user = update.effective_user
            uid_str = str(user.id) if user else "unknown"
            print(f"[TELEGRAM] /start from non-admin user_id={uid_str} (allowed={sorted(admin_ids)})", flush=True)
            if update.effective_message:
                await update.effective_message.reply_text(
                    f"📢 Official Channel: {COMMUNITY_CHANNEL_URL}\n\n"
                    f"⛔ আপনার Telegram ID ({uid_str}) অনুমোদিত নয়।\n"
                    f"TELEGRAM_ADMIN_IDS-এ {uid_str} বসিয়ে বটটি রিস্টার্ট করুন।",
                    reply_markup=InlineKeyboardMarkup([
                        [InlineKeyboardButton("📢 Join FTC Gamer Community", url=COMMUNITY_CHANNEL_URL)],
                    ]),
                )
            return
        text = (
            "🎮 JXE OB56 Team + Music Telegram Bot\n"
            f"📢 Official Channel: {COMMUNITY_CHANNEL_URL}\n"
            "বট অটোমেটিক Guest অ্যাকাউন্ট + টিম ক্রিয়েট করে TEAM CODE পাঠাবে (UID/Password দেওয়ার ঝামেলা নেই)।\n\n"
            "অ্যাকাউন্ট কমান্ড:\n"
            "/newguest [REGION] — ১ ক্লিকে নতুন গেস্ট অ্যাকাউন্ট তৈরি ও লগইন\n"
            "/addaccount UID PASSWORD [REGION] — নিজের অ্যাকাউন্ট যোগ করুন\n"
            "/accounts — সেভ করা অ্যাকাউন্ট দেখুন ও সুইচ করুন\n"
            "/use নম্বর|UID — অ্যাকাউন্ট পরিবর্তন করুন\n"
            "/delaccount নম্বর|UID — অ্যাকাউন্ট মুছুন\n\n"
            "টিম ও মিউজিক কমান্ড:\n"
            "/status — বট ও ভয়েসের অবস্থা\n"
            "/create — নতুন টিম বানিয়ে Team Code নিন\n"
            "/join TEAMCODE — অন্য টিমে জয়েন\n"
            "/leave — টিম ছাড়ুন\n"
            "/mic — ভয়েস মাইক রিকানেক্ট\n"
            "/voicetest — গেমে টেস্ট বিপ সাউন্ড + UDP ডায়াগনস্টিক\n"
            "/search গানের নাম — YouTube সার্চ ও বাটন\n"
            "/play [num|গান/URL] — গান চালান\n"
            "/playlist — প্লেলিস্ট দেখুন\n"
            "/remove num — গান মুছুন | /clear — সব মুছুন\n"
            "/stop — গান বন্ধ\n"
            "/tts লেখা — ভয়েসে কথা বলান\n"
            "/chat মেসেজ — গেম টিম চ্যাটে পাঠান\n"
            "/bio লেখা — বায়ো পরিবর্তন\n"
            "/emote ID — ইমোট দিন\n"
            "/friend UID — ফ্রেন্ড রিকোয়েস্ট অ্যাকসেপ্ট\n"
            "/acceptall — পেন্ডিং সব ফ্রেন্ড রিকোয়েস্ট অ্যাকসেপ্ট\n"
            "/ai প্রশ্ন — Groq AI উত্তর\n"
            "/autoaccept on|off — অটো ফ্রেন্ড অ্যাকসেপ্ট\n"
            "/cookies — YouTube cookies.txt অবস্থা / মুছুন (/cookies clear)\n"
            "/updateyt — yt-dlp আপডেট করুন\n"
            "🍪 YouTube bot-check হলে সরাসরি cookies.txt ফাইল পাঠিয়ে দিন!\n"
            "📎 সরাসরি যেকোনো MP3/OGG/Voice ফাইল পাঠালেও স্কোয়াডে বাজবে!"
        )
        await update.effective_message.reply_text(text, reply_markup=main_menu_keyboard())

    def _build_accounts_view() -> Tuple[str, InlineKeyboardMarkup]:
        accs = _load_all_accounts(accounts_path)
        if not accs:
            return (
                "কোনো অ্যাকাউন্ট সেভ করা নেই।\n"
                "নতুন Guest অ্যাকাউন্ট অটো বানাতে লিখুন:\n"
                "/newguest BD (বা নিচের Auto Guest বাটন চাপুন)\n\n"
                "অথবা নিজে যোগ করুন:\n"
                "/addaccount UID:PASSWORD BD",
                InlineKeyboardMarkup([
                    [InlineKeyboardButton("🎲 Auto Guest তৈরি করুন", callback_data="act:newguest")],
                    [InlineKeyboardButton("📢 Join FTC Gamer Community", url=COMMUNITY_CHANNEL_URL)],
                ]),
            )
        lines = ["👤 সেভ করা অ্যাকাউন্টসমূহ:"]
        rows: List[List[InlineKeyboardButton]] = [
            [InlineKeyboardButton("🎲 নতুন Auto Guest বানান", callback_data="act:newguest")]
        ]
        for i, a in enumerate(accs[:15]):
            active = " ✅ (Active)" if a["uid"] == bot.uid else ""
            lines.append(f"{i+1}. {a['uid']} ({a.get('region','BD')}){active}")
            rows.append([
                InlineKeyboardButton(f"▶️ Use #{i+1} ({a['uid'][-4:]})", callback_data=f"accuse:{a['uid']}"),
                InlineKeyboardButton(f"🗑 Delete #{i+1}", callback_data=f"accdel:{a['uid']}"),
            ])
        return "\n".join(lines), InlineKeyboardMarkup(rows)

    @admin_only
    async def newguest_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        reg = (context.args[0].strip().upper() if context.args else (bot.region or "BD"))
        status_msg = await update.effective_message.reply_text(
            f"⏳ {reg} সার্ভারে নতুন Free Fire Guest অ্যাকাউন্ট তৈরি হচ্ছে (UID/Password ছাড়াই)..."
        )
        try:
            acc = await asyncio.to_thread(auto_create_guest_account, reg, "", True)
        except Exception as exc:
            await status_msg.edit_text(f"❌ Auto-Guest তৈরি ব্যর্থ: {exc}", reply_markup=main_menu_keyboard())
            return
        _upsert_account(accounts_path, acc["uid"], acc["password"], acc["region"])
        await status_msg.edit_text(
            f"🎉 নতুন Guest অ্যাকাউন্ট তৈরি হয়েছে!\n"
            f"🆔 UID: {acc['uid']}\n"
            f"👤 Nick: {acc['nickname']} ({acc['region']})\n"
            f"⏳ লগইন করে স্কোয়াড তৈরি হচ্ছে..."
        )
        ok, info = await asyncio.to_thread(
            game_call, bot.switch_account(acc["uid"], acc["password"], region=acc["region"]), 60.0
        )
        if ok:
            await status_msg.edit_text(
                f"✅ কানেক্টেড (Auto-Guest)!\n"
                f"🆔 UID: {acc['uid']} ({acc['region']})\n"
                f"👤 Nick: {acc['nickname']}\n"
                f"🎟 TEAM CODE: {info}",
                reply_markup=main_menu_keyboard(),
            )
        else:
            await status_msg.edit_text(f"⚠️ অ্যাকাউন্ট সেভ হয়েছে, তবে লগইন ব্যর্থ: {info}", reply_markup=main_menu_keyboard())

    @admin_only
    async def addaccount_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        msg = update.effective_message
        args = list(context.args or [])
        # Try deleting the message containing password for security
        try:
            await msg.delete()
        except Exception:
            pass
        if not args:
            await update.effective_chat.send_message(
                "ব্যবহার:\n/addaccount UID PASSWORD\nঅথবা:\n/addaccount UID:PASSWORD BD"
            )
            return
        region = bot.region or "BD"
        if ":" in args[0]:
            parts = args[0].split(":", 2)
            uid = parts[0].strip()
            pw = parts[1].strip() if len(parts) >= 2 else ""
            if len(parts) >= 3 and parts[2].strip():
                region = parts[2].strip().upper()
            elif len(args) >= 2:
                region = args[1].strip().upper()
        elif len(args) >= 2:
            uid = args[0].strip()
            pw = args[1].strip()
            if len(args) >= 3:
                region = args[2].strip().upper()
        else:
            await update.effective_chat.send_message("❌ UID এবং Password দুটিই দিন।\nউদাহরণ: /addaccount 123456789 MYPASS BD")
            return
        if not uid or not pw:
            await update.effective_chat.send_message("❌ সঠিক UID ও Password দিন।")
            return
        _upsert_account(accounts_path, uid, pw, region)
        status_msg = await update.effective_chat.send_message(
            f"✅ অ্যাকাউন্ট সেভ হয়েছে (UID: {uid}, Region: {region})।\n⏳ লগইন করে টিম তৈরি হচ্ছে..."
        )
        ok, info = await asyncio.to_thread(game_call, bot.switch_account(uid, pw, region=region), 60.0)
        if ok:
            await status_msg.edit_text(
                f"✅ কানেক্টেড!\n🆔 UID: {uid} ({region})\n🎟 TEAM CODE: {info}\n(ম্যাচ স্টার্ট বন্ধ আছে)",
                reply_markup=main_menu_keyboard(),
            )
        else:
            await status_msg.edit_text(f"⚠️ অ্যাকাউন্ট সেভ আছে, তবে লগইন ব্যর্থ: {info}", reply_markup=main_menu_keyboard())

    @admin_only
    async def accounts_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        text, kb = _build_accounts_view()
        await update.effective_message.reply_text(text, reply_markup=kb)

    @admin_only
    async def use_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        if not context.args:
            await update.effective_message.reply_text("ব্যবহার: /use নম্বর অথবা /use UID")
            return
        target = context.args[0].strip()
        accs = _load_all_accounts(accounts_path)
        chosen: Optional[Dict[str, str]] = None
        if target.isdigit() and 1 <= int(target) <= len(accs):
            chosen = accs[int(target) - 1]
        if chosen is None:
            for a in accs:
                if a["uid"] == target:
                    chosen = a
                    break
        if chosen is None:
            await update.effective_message.reply_text("❌ অ্যাকাউন্ট পাওয়া যায়নি। /accounts দেখুন।")
            return
        await update.effective_message.reply_text(f"🔄 সুইচ করা হচ্ছে: {chosen['uid']} ({chosen['region']})...")
        ok, info = await asyncio.to_thread(
            game_call, bot.switch_account(chosen["uid"], chosen["password"], region=chosen["region"]), 60.0
        )
        await update.effective_message.reply_text(
            f"✅ নতুন TEAM CODE: {info}" if ok else f"❌ লগইন ব্যর্থ: {info}",
            reply_markup=main_menu_keyboard(),
        )

    @admin_only
    async def delaccount_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        if not context.args:
            await update.effective_message.reply_text("ব্যবহার: /delaccount নম্বর অথবা /delaccount UID")
            return
        removed, _ = _delete_account(accounts_path, context.args[0].strip())
        if not removed:
            await update.effective_message.reply_text("❌ অ্যাকাউন্ট পাওয়া যায়নি।")
            return
        await update.effective_message.reply_text(f"🗑 মুছে ফেলা হয়েছে: {removed}")

    @admin_only
    async def status_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        await update.effective_message.reply_text(bot.status_text(), reply_markup=main_menu_keyboard())

    @admin_only
    async def create_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        await update.effective_message.reply_text("⏳ নতুন স্কোয়াড তৈরি হচ্ছে...")
        ok, info = await asyncio.to_thread(game_call, bot.create_new_squad(reconnected=False), 40.0)
        msg = f"✅ নতুন TEAM CODE: {info}\n(ম্যাচ স্টার্ট বন্ধ আছে)" if ok else f"❌ ব্যর্থ: {info}"
        await update.effective_message.reply_text(msg, reply_markup=main_menu_keyboard())

    @admin_only
    async def reconnect_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        await update.effective_message.reply_text("🔄 রিকানেক্ট করে নতুন টিম তৈরি হচ্ছে...")
        ok, info = await asyncio.to_thread(game_call, bot.connect_and_create_team(reconnected=True), 60.0)
        await update.effective_message.reply_text(
            (f"✅ নতুন TEAM CODE: {info}" if ok else f"❌ রিকানেক্ট ব্যর্থ: {info}"),
            reply_markup=main_menu_keyboard(),
        )

    @admin_only
    async def join_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        if not context.args:
            await update.effective_message.reply_text("ব্যবহার: /join TEAMCODE")
            return
        ok, info = await asyncio.to_thread(game_call, bot.join_squad_code(context.args[0]), 30.0)
        await update.effective_message.reply_text(("✅ " if ok else "❌ ") + info)

    @admin_only
    async def leave_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        await asyncio.to_thread(game_call, bot.leave_squad(), 20.0)
        await update.effective_message.reply_text("🚪 টিম ছেড়ে দেওয়া হয়েছে।")

    @admin_only
    async def mic_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        ok = await asyncio.to_thread(game_call, bot.open_voice_mic(), 25.0)
        await update.effective_message.reply_text("🔊 ভয়েস মাইক কানেক্ট হচ্ছে!" if ok else "❌ আগে একটি টিমে থাকুন (/create বা /join)।")

    @admin_only
    async def voicetest_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        if not bot.current_room_id:
            await update.effective_message.reply_text("❌ বট এখনো কোনো টিমে নেই। আগে /create বা /join দিন।")
            return
        msg = await update.effective_message.reply_text("🔊 ২ সেকেন্ডের টেস্ট বিপ সাউন্ড পাঠানো হচ্ছে...")
        wav = tempfile.mktemp(prefix="jxe_beep_", suffix=".wav")
        try:
            await asyncio.to_thread(_generate_test_beep_wav, wav, 2.0, 520.0)
            ok, info = await asyncio.to_thread(game_call, bot.play_file_into_udp(wav, title="Voice Test Beep", cleanup=True), 40.0)
        except Exception as exc:
            if os.path.exists(wav):
                try:
                    os.remove(wav)
                except Exception:
                    pass
            await msg.edit_text(f"❌ টেস্ট ব্যর্থ: {exc}")
            return
        vc = bot.voice_client
        acks = bot._voice_acks
        diag = (
            f"Room ID: {bot.current_room_id}\n"
            f"Chat ID: {bot._voice_chat_id or _normalize_voice_chat_id(bot.current_room_id or '', bot.region)}\n"
            f"Region Code: 0x{int(getattr(bot.sess, 'region_code', 0x19) or 0x19):02X}\n"
            f"Voice Server: {f'{vc.ip}:{vc.port}' if vc else 'Disconnected'}\n"
            f"Session: {vc.session if vc else '-'}\n"
            f"GRTC ACKs: 1F={acks.get('0x1f')} | 24={acks.get('0x24')} | 38={acks.get('0x38')}\n"
            f"UDP RX (ACK): {vc.rx_count if vc else 0} | Peer Audio RX: {vc.peer_rx_count if vc else 0}\n"
            f"TX Audio: {vc.tx_audio_count if vc else 0}"
        )
        if vc and vc.rx_count == 0:
            tip = (
                "\n\n⚠️ UDP RX = 0 মানে ভয়েস সার্ভার থেকে কোনো উত্তর আসেনি! "
                "Pella/ফ্রি হোস্টে প্রায়ই আউটবাউন্ড UDP ব্লক থাকে — সে ক্ষেত্রে অন্য VPS/Termux ব্যবহার করুন।"
            )
        else:
            tip = (
                "\n\nগেমে আপনার **Squad Speaker ON** রাখুন এবং বটের পাশে মাইক/স্পিকার আইকন জ্বলছে কি না দেখুন।"
            )
        await msg.edit_text((("✅ " if ok else "❌ ") + info) + "\n\n" + diag + tip)

    @admin_only
    async def search_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        query = " ".join(context.args).strip()
        if not query:
            await update.effective_message.reply_text("ব্যবহার: /search গানের নাম")
            return
        await update.effective_message.reply_text(f"🔎 খোঁজা হচ্ছে: {query}")
        results = await asyncio.to_thread(game_call, bot.search_youtube(query), 45.0)
        if not results:
            await update.effective_message.reply_text("কোনো ফলাফল পাওয়া যায়নি।")
            return
        search_cache[update.effective_user.id] = results
        rows = [
            [InlineKeyboardButton(f"{i+1}. {r['title'][:46]} ({r['duration']})", callback_data=f"pick:{i}")]
            for i, r in enumerate(results[:5])
        ]
        await update.effective_message.reply_text("একটি গান নির্বাচন করুন:", reply_markup=InlineKeyboardMarkup(rows))

    @admin_only
    async def play_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        arg = " ".join(context.args).strip()
        if not arg:
            if not bot.music_playlist:
                def_track = bot._resolve_default_audio()
                if def_track:
                    ok, info = await asyncio.to_thread(
                        game_call, bot.play_file_into_udp(def_track, title="Default Track", cleanup=False), 60.0
                    )
                    await update.effective_message.reply_text(("▶️ " if ok else "❌ ") + info)
                else:
                    await update.effective_message.reply_text("প্লেলিস্ট খালি। আগে /search গানের নাম অথবা /play গানের নাম দিন (অথবা বটের পাশে s1.mp3 রাখুন)।")
                return
            item = bot.music_playlist[0]
            await update.effective_message.reply_text(f"⏳ চালু হচ্ছে: {item['title']}")
            ok, info = await asyncio.to_thread(game_call, bot.download_and_play_url(item["url"], item["title"]), 240.0)
            await update.effective_message.reply_text(("▶️ " if ok else "❌ ") + info)
            return

        if arg.isdigit():
            idx = int(arg) - 1
            if 0 <= idx < len(bot.music_playlist):
                item = bot.music_playlist[idx]
                await update.effective_message.reply_text(f"⏳ চালু হচ্ছে: {item['title']}")
                ok, info = await asyncio.to_thread(game_call, bot.download_and_play_url(item["url"], item["title"]), 240.0)
                await update.effective_message.reply_text(("▶️ " if ok else "❌ ") + info)
            else:
                await update.effective_message.reply_text("ভুল নম্বর। /playlist দেখুন।")
            return

        if arg.startswith("http://") or arg.startswith("https://"):
            await update.effective_message.reply_text("⏳ লিংক থেকে গান ডাউনলোড হচ্ছে...")
            ok, info = await asyncio.to_thread(game_call, bot.download_and_play_url(arg, "URL Track"), 240.0)
            await update.effective_message.reply_text(("▶️ " if ok else "❌ ") + info)
            return

        local_path = bot._resolve_local_audio_arg(arg)
        if local_path:
            ok, info = await asyncio.to_thread(
                game_call, bot.play_file_into_udp(local_path, title=os.path.basename(local_path), cleanup=False), 120.0
            )
            await update.effective_message.reply_text(("▶️ " if ok else "❌ ") + info)
            return

        await update.effective_message.reply_text(f"🔎 '{arg}' খুঁজে সরাসরি চালানো হচ্ছে...")
        results = await asyncio.to_thread(game_call, bot.search_youtube(arg), 45.0)
        if not results:
            await update.effective_message.reply_text("গান পাওয়া যায়নি।")
            return
        sel = results[0]
        bot.music_playlist.append(sel)
        ok, info = await asyncio.to_thread(game_call, bot.download_and_play_url(sel["url"], sel["title"]), 240.0)
        await update.effective_message.reply_text(("▶️ " if ok else "❌ ") + info)

    @admin_only
    async def playlist_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        if not bot.music_playlist:
            await update.effective_message.reply_text("প্লেলিস্ট খালি।")
            return
        lines = [f"{i+1}. {x['title'][:65]} ({x.get('duration','?')})" for i, x in enumerate(bot.music_playlist[:20])]
        await update.effective_message.reply_text("🎶 Playlist:\n" + "\n".join(lines) + "\n\n/play নম্বর | /remove নম্বর | /clear")

    @admin_only
    async def remove_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        if not context.args or not context.args[0].isdigit():
            await update.effective_message.reply_text("ব্যবহার: /remove নম্বর")
            return
        idx = int(context.args[0]) - 1
        if 0 <= idx < len(bot.music_playlist):
            rem = bot.music_playlist.pop(idx)
            await update.effective_message.reply_text(f"🗑 মুছে ফেলা হয়েছে: {rem['title']}")
        else:
            await update.effective_message.reply_text("ভুল নম্বর।")

    @admin_only
    async def clear_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        bot.music_playlist.clear()
        await update.effective_message.reply_text("🧹 প্লেলিস্ট পরিষ্কার করা হয়েছে।")

    @admin_only
    async def stop_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        if bot.stop_current_audio():
            await update.effective_message.reply_text("⏹ গান বন্ধ করা হয়েছে।")
        else:
            await update.effective_message.reply_text("এখন কোনো গান চলছে না।")

    @admin_only
    async def tts_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        text = " ".join(context.args).strip()
        if not text:
            await update.effective_message.reply_text("ব্যবহার: /tts লেখা")
            return
        ok, info = await asyncio.to_thread(game_call, bot.speak_tts(text), 60.0)
        await update.effective_message.reply_text(("🗣 " if ok else "❌ ") + info)

    @admin_only
    async def chat_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        text = " ".join(context.args).strip()
        if not text:
            await update.effective_message.reply_text("ব্যবহার: /chat মেসেজ")
            return
        ok = await asyncio.to_thread(game_call, bot.send_team_chat(text), 15.0)
        await update.effective_message.reply_text("✅ চ্যাটে পাঠানো হয়েছে।" if ok else "❌ চ্যাট কানেকশন নেই।")

    @admin_only
    async def bio_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        text = " ".join(context.args).strip()
        if not text or not bot.sess:
            await update.effective_message.reply_text("ব্যবহার: /bio নতুন বায়ো")
            return
        ok, st = await asyncio.to_thread(api_change_bio, bot.sess, text)
        await update.effective_message.reply_text("✅ বায়ো আপডেট হয়েছে!" if ok else f"❌ বায়ো আপডেট ব্যর্থ (HTTP {st})")

    @admin_only
    async def emote_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        if not context.args or not context.args[0].isdigit() or not bot.sess:
            await update.effective_message.reply_text("ব্যবহার: /emote EmoteID")
            return
        eid = int(context.args[0])
        ok, msg_em = await asyncio.to_thread(game_call, bot.perform_emote(eid), 20.0)
        await update.effective_message.reply_text(f"✅ {msg_em}" if ok else f"❌ ব্যর্থ: {msg_em}")

    @admin_only
    async def friend_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        if not context.args or not context.args[0].isdigit() or not bot.sess:
            await update.effective_message.reply_text("ব্যবহার: /friend AccountUID")
            return
        t_uid = int(context.args[0])
        ok, st = await asyncio.to_thread(api_accept_friend, bot.sess, t_uid)
        if ok:
            bot._accepted_friends.add(t_uid)
        await update.effective_message.reply_text(f"✅ ফ্রেন্ড অ্যাকসেপ্ট ({t_uid})!" if ok else f"❌ ব্যর্থ (HTTP {st})")

    @admin_only
    async def acceptall_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        if not bot.sess:
            await update.effective_message.reply_text("❌ বট এখনো অফলাইন।")
            return
        accepted, total = await asyncio.to_thread(game_call, bot.accept_pending_friends(notify=False), 30.0)
        await update.effective_message.reply_text(
            f"🤝 পেন্ডিং {total} টি রিকোয়েস্টের মধ্যে {accepted} টি অ্যাকসেপ্ট হয়েছে।\n({bot.last_friend_diag})"
        )

    @admin_only
    async def ai_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        prompt = " ".join(context.args).strip()
        if not prompt:
            await update.effective_message.reply_text("ব্যবহার: /ai প্রশ্ন")
            return
        ans = await asyncio.to_thread(api_ai_reply, prompt, update.effective_user.first_name or "Admin")
        await update.effective_message.reply_text(ans or "❌ GROQ_API_KEY সেট করা নেই বা উত্তর পাওয়া যায়নি।")

    @admin_only
    async def autoaccept_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        val = (context.args[0].lower() if context.args else "")
        if val in ("on", "1", "true"):
            bot.auto_accept_friends = True
            if bot.sess:
                accepted, total = await asyncio.to_thread(game_call, bot.accept_pending_friends(notify=False), 30.0)
                await update.effective_message.reply_text(
                    f"🤝 Auto Friend Accept: ON (পেন্ডিং {accepted}/{total} টি অ্যাকসেপ্ট হয়েছে)"
                )
                return
        elif val in ("off", "0", "false"):
            bot.auto_accept_friends = False
        await update.effective_message.reply_text(
            f"🤝 Auto Friend Accept: {'ON' if bot.auto_accept_friends else 'OFF'}"
        )

    @admin_only
    async def cookies_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        args = list(context.args or [])
        cpath = _find_yt_cookies_file(bot.cookies_file)
        if args and args[0].lower() in ("clear", "del", "delete", "remove"):
            if cpath and os.path.isfile(cpath):
                try:
                    os.remove(cpath)
                    await update.effective_message.reply_text(f"🗑 cookies ফাইল মুছে ফেলা হয়েছে: {cpath}")
                except Exception as exc:
                    await update.effective_message.reply_text(f"❌ মুছতে সমস্যা: {exc}")
            else:
                await update.effective_message.reply_text("কোনো cookies.txt ফাইল সেভ করা নেই।")
            return
        browser = os.environ.get("YT_COOKIES_BROWSER", "").strip()
        if cpath:
            try:
                content = Path(cpath).read_text(encoding="utf-8", errors="ignore")
                count = sum(1 for ln in content.splitlines() if ln.strip() and not ln.strip().startswith("#"))
                size = os.path.getsize(cpath)
                await update.effective_message.reply_text(
                    f"🍪 YouTube Cookies Active!\n"
                    f"ফাইল: {cpath}\n"
                    f"সাইজ: {size} bytes | লাইন: {count}\n"
                    f"নতুন আপলোড করতে cookies.txt পাঠান অথবা মুছতে /cookies clear দিন।"
                )
            except Exception as exc:
                await update.effective_message.reply_text(f"🍪 cookies.txt পাওয়া গেছে ({cpath}), কিন্তু পড়তে সমস্যা: {exc}")
        else:
            extra = f"\nBrowser Cookies: {browser}" if browser else ""
            await update.effective_message.reply_text(
                "🍪 কোনো cookies.txt ফাইল পাওয়া যায়নি।"
                f"{extra}\n\n"
                "বট এখনো cookieless YouTube clients (android_vr/ios/tv_embedded) ও SoundCloud fallback চেষ্টা করবে।\n"
                "তবুও YouTube bot-check হলে ব্রাউজার থেকে Netscape ফরম্যাটে cookies.txt এক্সপোর্ট করে সরাসরি এই চ্যাটে ফাইল হিসেবে পাঠান!"
            )

    @admin_only
    async def updateyt_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
        msg = await update.effective_message.reply_text("⏳ yt-dlp আপডেট হচ্ছে...")
        ok, info = await asyncio.to_thread(_update_ytdlp_sync, True)
        bot._yt_bot_blocked_until = 0.0
        await msg.edit_text(f"✅ yt-dlp {info}" if ok else f"❌ {info}")

    @admin_only
    async def audio_upload_handler(update: Update, context: ContextTypes.DEFAULT_TYPE):
        msg = update.effective_message
        media = msg.audio or msg.voice or msg.document
        if not media:
            return
        tg_file = await media.get_file()
        suffix = os.path.splitext(getattr(media, "file_name", "") or ".ogg")[1] or ".ogg"
        tmp = tempfile.mktemp(prefix="jxe_tg_upload_", suffix=suffix)
        await tg_file.download_to_drive(tmp)
        title = getattr(media, "title", None) or getattr(media, "file_name", None) or "Telegram Audio"
        await msg.reply_text(f"⏳ অডিও প্লে হচ্ছে: {title}")
        ok, info = await asyncio.to_thread(game_call, bot.play_file_into_udp(tmp, title=title, cleanup=True), 120.0)
        await msg.reply_text(("▶️ " if ok else "❌ ") + info)

    @admin_only
    async def document_upload_handler(update: Update, context: ContextTypes.DEFAULT_TYPE):
        msg = update.effective_message
        doc = msg.document
        if not doc:
            return
        fname = (doc.file_name or "").strip()
        low_name = fname.lower()
        ext = os.path.splitext(low_name)[1]

        if ext in (".mp3", ".ogg", ".m4a", ".wav", ".opus", ".flac", ".aac", ".webm"):
            await audio_upload_handler(update, context)
            return

        if ext == ".txt" or "cookie" in low_name:
            tg_file = await doc.get_file()
            tmp = tempfile.mktemp(prefix="jxe_cookies_", suffix=".txt")
            try:
                await tg_file.download_to_drive(tmp)
                text = Path(tmp).read_text(encoding="utf-8", errors="ignore")
                if not _is_netscape_cookies_text(text):
                    await msg.reply_text(
                        "❌ এটি সঠিক Netscape HTTP cookies.txt ফরম্যাট মনে হচ্ছে না।\n"
                        "ব্রাউজার এক্সটেনশন ('Get cookies.txt LOCALLY') দিয়ে Netscape ফরম্যাটে এক্সপোর্ট করে পাঠান।"
                    )
                    return
                save_path = Path(bot.cookies_file) if bot.cookies_file else _default_cookies_save_path()
                save_path.parent.mkdir(parents=True, exist_ok=True)
                save_path.write_text(text, encoding="utf-8")
                bot.cookies_file = str(save_path)
                bot._yt_bot_blocked_until = 0.0
                count = sum(1 for ln in text.splitlines() if ln.strip() and not ln.strip().startswith("#"))
                await msg.reply_text(
                    f"✅ YouTube cookies.txt সেভ হয়েছে!\n"
                    f"ফাইল: {save_path}\n"
                    f"মোট কুকি লাইন: {count}\n"
                    f"এখন /play বা /search দিয়ে গান চালান!"
                )
            except Exception as exc:
                await msg.reply_text(f"❌ cookies.txt সেভ করতে সমস্যা: {exc}")
            finally:
                if os.path.exists(tmp):
                    try:
                        os.remove(tmp)
                    except Exception:
                        pass

    async def callback_handler(update: Update, context: ContextTypes.DEFAULT_TYPE):
        q = update.callback_query
        if not q or q.from_user.id not in admin_ids:
            if q:
                await q.answer("Unauthorized", show_alert=True)
            return
        await q.answer()
        data = q.data or ""
        if data.startswith("pick:"):
            results = search_cache.get(q.from_user.id) or []
            try:
                idx = int(data.split(":")[1])
                sel = results[idx]
            except (ValueError, IndexError):
                await q.edit_message_text("সার্চ রেজাল্ট মেয়াদোত্তীর্ণ। আবার /search দিন।")
                return
            bot.music_playlist.append(sel)
            await q.edit_message_text(f"⏳ প্লেলিস্টে যোগ ও চালু হচ্ছে:\n{sel['title']}")
            ok, info = await asyncio.to_thread(game_call, bot.download_and_play_url(sel["url"], sel["title"]), 240.0)
            await q.message.reply_text(("▶️ " if ok else "❌ ") + info)
        elif data == "act:status":
            await q.message.reply_text(bot.status_text(), reply_markup=main_menu_keyboard())
        elif data == "act:create":
            ok, info = await asyncio.to_thread(game_call, bot.create_new_squad(reconnected=False), 40.0)
            await q.message.reply_text(f"✅ নতুন TEAM CODE: {info}" if ok else f"❌ {info}")
        elif data == "act:mic":
            ok = await asyncio.to_thread(game_call, bot.open_voice_mic(), 25.0)
            await q.message.reply_text("🔊 ভয়েস মাইক কানেক্ট হচ্ছে!" if ok else "❌ আগে একটি টিমে থাকুন।")
        elif data == "act:stop":
            bot.stop_current_audio()
            await q.message.reply_text("⏹ গান বন্ধ করা হয়েছে।")
        elif data == "act:playlist":
            if not bot.music_playlist:
                await q.message.reply_text("প্লেলিস্ট খালি।")
            else:
                lines = [f"{i+1}. {x['title'][:65]}" for i, x in enumerate(bot.music_playlist[:20])]
                await q.message.reply_text("🎶 Playlist:\n" + "\n".join(lines))
        elif data == "act:leave":
            await asyncio.to_thread(game_call, bot.leave_squad(), 20.0)
            await q.message.reply_text("🚪 টিম ছেড়ে দেওয়া হয়েছে।")
        elif data == "act:accounts":
            text, kb = _build_accounts_view()
            await q.message.reply_text(text, reply_markup=kb)
        elif data == "act:newguest":
            reg = bot.region or "BD"
            status_msg = await q.message.reply_text(
                f"⏳ {reg} সার্ভারে অটোমেটিক নতুন Free Fire Guest অ্যাকাউন্ট তৈরি হচ্ছে..."
            )
            try:
                acc = await asyncio.to_thread(auto_create_guest_account, reg, "", True)
                _upsert_account(accounts_path, acc["uid"], acc["password"], acc["region"])
                await status_msg.edit_text(
                    f"🎉 নতুন Guest তৈরি হয়েছে!\n"
                    f"🆔 UID: {acc['uid']} ({acc['region']})\n"
                    f"👤 Nick: {acc['nickname']}\n"
                    f"⏳ লগইন করে টিম তৈরি হচ্ছে..."
                )
                ok, info = await asyncio.to_thread(
                    game_call, bot.switch_account(acc["uid"], acc["password"], region=acc["region"]), 60.0
                )
                await status_msg.edit_text(
                    f"✅ কানেক্টেড (Auto-Guest)!\n🆔 UID: {acc['uid']} ({acc['region']})\n👤 Nick: {acc['nickname']}\n🎟 TEAM CODE: {info}"
                    if ok else f"⚠️ অ্যাকাউন্ট সেভ আছে, লগইন ব্যর্থ: {info}",
                    reply_markup=main_menu_keyboard(),
                )
            except Exception as exc:
                await status_msg.edit_text(f"❌ Auto-Guest তৈরি ব্যর্থ: {exc}", reply_markup=main_menu_keyboard())
        elif data == "act:addhelp":
            await q.message.reply_text(
                "UID/Password ছাড়াই চালাতে /newguest দিন।\n\n"
                "অথবা নিজের অ্যাকাউন্ট যোগ করতে লিখুন:\n"
                "/addaccount UID PASSWORD\n"
                "অথবা রিজিয়ন সহ:\n"
                "/addaccount UID:PASSWORD BD"
            )
        elif data.startswith("accuse:"):
            t_uid = data.split(":", 1)[1]
            accs = _load_all_accounts(accounts_path)
            chosen = next((a for a in accs if a["uid"] == t_uid), None)
            if not chosen:
                await q.message.reply_text("❌ অ্যাকাউন্ট পাওয়া যায়নি।")
                return
            await q.message.reply_text(f"🔄 সুইচ করা হচ্ছে: {chosen['uid']} ({chosen['region']})...")
            ok, info = await asyncio.to_thread(
                game_call, bot.switch_account(chosen["uid"], chosen["password"], region=chosen["region"]), 60.0
            )
            await q.message.reply_text(
                f"✅ নতুন TEAM CODE: {info}" if ok else f"❌ লগইন ব্যর্থ: {info}",
                reply_markup=main_menu_keyboard(),
            )
        elif data.startswith("accdel:"):
            t_uid = data.split(":", 1)[1]
            removed, _ = _delete_account(accounts_path, t_uid)
            text, kb = _build_accounts_view()
            await q.message.reply_text((f"🗑 মুছে ফেলা হয়েছে: {removed}\n\n" if removed else "") + text, reply_markup=kb)

    tg_loop_holder: Dict[str, Optional[asyncio.AbstractEventLoop]] = {"loop": None}

    async def post_init(application: Application) -> None:
        tg_loop_holder["loop"] = asyncio.get_running_loop()
        try:
            me = await application.bot.get_me()
            print(f"[TELEGRAM] Connected as @{me.username} (id={me.id}) | Admins={sorted(admin_ids)}", flush=True)
        except Exception as exc:
            print(f"[TELEGRAM ERROR] Bot token check failed: {exc}", flush=True)
        for aid in admin_ids:
            try:
                await application.bot.send_message(
                    chat_id=aid,
                    text=(
                        "🤖 JXE OB56 Telegram Bot চালু হয়েছে!\n"
                        + (
                            "⏳ অ্যাকাউন্ট লগইন করে টিম তৈরি হচ্ছে..."
                            if (bot.uid and bot.password)
                            else (
                                f"🎲 কোনো UID/Password নেই — অটোমেটিক {bot.region} Guest অ্যাকাউন্ট তৈরি করে লগইন করা হচ্ছে..."
                                if bot.auto_guest
                                else "⚠️ কোনো অ্যাকাউন্ট সেট করা নেই। /newguest বা /addaccount UID PASSWORD দিন।"
                            )
                        )
                    ),
                )
            except Exception as exc:
                print(f"[TELEGRAM WARN] Could not message admin {aid} (press /start on the bot first!): {exc}", flush=True)
        asyncio.run_coroutine_threadsafe(bot.supervise_forever(), game_loop)

    async def tg_error_handler(update: object, context: ContextTypes.DEFAULT_TYPE) -> None:
        print(f"[TELEGRAM ERROR] {context.error}", flush=True)

    app = Application.builder().token(token).post_init(post_init).build()
    app.add_error_handler(tg_error_handler)

    async def tg_notify(text: str) -> None:
        tg_loop = tg_loop_holder.get("loop")
        if tg_loop is None or tg_loop.is_closed():
            return
        for aid in admin_ids:
            try:
                asyncio.run_coroutine_threadsafe(app.bot.send_message(chat_id=aid, text=text), tg_loop)
            except Exception:
                pass

    bot.on_event = tg_notify

    app.add_handler(CommandHandler(["start", "help"], start_cmd))
    app.add_handler(CommandHandler("newguest", newguest_cmd))
    app.add_handler(CommandHandler("addaccount", addaccount_cmd))
    app.add_handler(CommandHandler("accounts", accounts_cmd))
    app.add_handler(CommandHandler("use", use_cmd))
    app.add_handler(CommandHandler("delaccount", delaccount_cmd))
    app.add_handler(CommandHandler("status", status_cmd))
    app.add_handler(CommandHandler("create", create_cmd))
    app.add_handler(CommandHandler("reconnect", reconnect_cmd))
    app.add_handler(CommandHandler("join", join_cmd))
    app.add_handler(CommandHandler("leave", leave_cmd))
    app.add_handler(CommandHandler("mic", mic_cmd))
    app.add_handler(CommandHandler("voicetest", voicetest_cmd))
    app.add_handler(CommandHandler("search", search_cmd))
    app.add_handler(CommandHandler("play", play_cmd))
    app.add_handler(CommandHandler("playlist", playlist_cmd))
    app.add_handler(CommandHandler("remove", remove_cmd))
    app.add_handler(CommandHandler("clear", clear_cmd))
    app.add_handler(CommandHandler("stop", stop_cmd))
    app.add_handler(CommandHandler("tts", tts_cmd))
    app.add_handler(CommandHandler("chat", chat_cmd))
    app.add_handler(CommandHandler("bio", bio_cmd))
    app.add_handler(CommandHandler("emote", emote_cmd))
    app.add_handler(CommandHandler("friend", friend_cmd))
    app.add_handler(CommandHandler("acceptall", acceptall_cmd))
    app.add_handler(CommandHandler("ai", ai_cmd))
    app.add_handler(CommandHandler("autoaccept", autoaccept_cmd))
    app.add_handler(CommandHandler(["cookies", "delcookies"], cookies_cmd))
    app.add_handler(CommandHandler("updateyt", updateyt_cmd))
    app.add_handler(CallbackQueryHandler(callback_handler))
    app.add_handler(MessageHandler(filters.AUDIO | filters.VOICE, audio_upload_handler))
    app.add_handler(MessageHandler(filters.Document.ALL, document_upload_handler))

    print("[TELEGRAM] JXE OB56 Team + Music Bot is running ...", flush=True)
    run_kw: Dict[str, Any] = {"drop_pending_updates": True}
    if threading.current_thread() is not threading.main_thread():
        run_kw["stop_signals"] = None
    app.run_polling(**run_kw)


def main() -> int:
    load_dotenv_file(".env")
    parser = argparse.ArgumentParser(
        description="Free Fire OB56 — Single-File Team Creator (No Match Start) + JXE MusicBOT (Telegram)"
    )
    parser.add_argument("--uid", default=os.environ.get("FF_UID", ""), help="Guest UID (optional; auto-generated if omitted)")
    parser.add_argument("--password", default=os.environ.get("FF_PASSWORD", ""), help="Guest Password")
    parser.add_argument("--accounts", default="accounts.txt", help="Fallback accounts.txt (UID:PASSWORD)")
    parser.add_argument("--region", default=os.environ.get("FF_REGION", "BD"), help="Region code (default: BD)")
    parser.add_argument("--squad-mode", type=int, default=3, help="Squad size mode (3=Squad, 2=Duo)")
    parser.add_argument("--token", default=os.environ.get("TELEGRAM_BOT_TOKEN", ""), help="Telegram Bot Token")
    parser.add_argument("--admin", default=os.environ.get("TELEGRAM_ADMIN_IDS", ""), help="Comma-separated Telegram Admin User IDs")
    parser.add_argument("--audio", default=os.environ.get("DEFAULT_AUDIO", "s1.mp3"), help="Default MP3 path for /play")
    parser.add_argument("--cookies", default=os.environ.get("YT_COOKIES_FILE", ""), help="Path to Netscape YouTube cookies.txt for yt-dlp")
    parser.add_argument("--no-auto-guest", action="store_true", help="Disable automatic guest account generation when no UID/Password is provided")
    parser.add_argument("--no-auto-accept-invites", action="store_true", help="Disable auto-accepting incoming squad invites")
    parser.add_argument("--auto-accept-invites", action="store_true", help="Auto-accept incoming squad invites (enabled by default)")
    parser.add_argument("--no-telegram", action="store_true", help="Run standalone (create team + console/in-game chat commands only)")
    args = parser.parse_args()

    accounts_file = args.accounts
    if not Path(accounts_file).is_file():
        script_acc = Path(__file__).resolve().parent / accounts_file
        if script_acc.is_file():
            accounts_file = str(script_acc)

    uid, pw = args.uid.strip(), args.password.strip()
    region = args.region.strip().upper() or "BD"
    if not uid or not pw:
        accs = _load_all_accounts(accounts_file)
        if accs:
            uid, pw = accs[0]["uid"], accs[0]["password"]
            if accs[0].get("region"):
                region = accs[0]["region"]

    auto_guest_env = os.environ.get("AUTO_GUEST", "1").strip().lower() not in ("0", "false", "off", "no")
    auto_guest = (not args.no_auto_guest) and auto_guest_env

    if args.no_telegram and (not uid or not pw) and not auto_guest:
        raise SystemExit("FF_UID / FF_PASSWORD set করুন, অথবা --no-auto-guest ছাড়াই রান করুন।")

    bot = JxeTeamMusicBot(
        uid=uid,
        password=pw,
        region=region,
        squad_mode=args.squad_mode,
        default_audio=args.audio,
        cookies_file=args.cookies,
        accounts_path=accounts_file,
        auto_accept_invites=(False if args.no_auto_accept_invites else True),
        auto_guest=auto_guest,
    )

    if args.no_telegram:
        asyncio.run(bot.supervise_forever())
        return 0

    if not uid or not pw:
        print(f"[INFO] No UID/Password configured — Auto-Guest will create a {region} Guest account automatically!", flush=True)
    run_telegram_bot(bot, args.token.strip(), _parse_admin_ids(args.admin), accounts_path=accounts_file)
    return 0


if __name__ == "__main__":
    sys.exit(main())
