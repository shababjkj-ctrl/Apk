import asyncio
import json
import os
import re
import sys
import threading
from collections import deque

_LOG_LOCK = threading.Lock()
_LOGS = deque(maxlen=160)
_BOT = None
_LOOP = None
_BOT_THREAD_LOCK = threading.Lock()

_STATE = {
    "running": False,
    "online": False,
    "teamCode": "-",
    "uid": "",
    "nickname": "",
    "region": "BD",
    "membersCount": 0,
    "voiceState": "OFF",
    "nowPlaying": "",
}


class _AndroidLogPipe:
    def __init__(self, orig):
        self._orig = orig
        self._buf = ""

    def write(self, s):
        if self._orig:
            try:
                self._orig.write(s)
            except Exception:
                pass
        self._buf += s
        while "\n" in self._buf:
            line, self._buf = self._buf.split("\n", 1)
            append_log(line)

    def flush(self):
        if self._orig:
            try:
                self._orig.flush()
            except Exception:
                pass


def append_log(line: str) -> None:
    line = str(line or "").rstrip()
    if not line:
        return
    with _LOG_LOCK:
        _LOGS.append(line)
        m = re.search(r"TEAM CODE:\s*([A-Za-z0-9]+)", line)
        if m:
            _STATE["teamCode"] = m.group(1)
        m_uid = re.search(r"UID[=:]\s*(\d+)", line)
        if m_uid:
            _STATE["uid"] = m_uid.group(1)
        m_nick = re.search(r"Nick:\s*([^(\n]+)", line)
        if m_nick:
            _STATE["nickname"] = m_nick.group(1).strip()


def get_state_json() -> str:
    bot = _BOT
    with _LOG_LOCK:
        if bot is not None:
            _STATE["online"] = bool(getattr(bot, "is_online", False))
            if getattr(bot, "team_code", ""):
                _STATE["teamCode"] = bot.team_code
            if getattr(bot, "uid", ""):
                _STATE["uid"] = bot.uid
            if getattr(bot, "region", ""):
                _STATE["region"] = bot.region
            _STATE["membersCount"] = len(getattr(bot, "members", []) or [])
            vc = getattr(bot, "voice_client", None)
            if vc and getattr(vc, "is_running", False):
                _STATE["voiceState"] = f"ON (rx={vc.rx_count})"
                _STATE["nowPlaying"] = vc.current_title or ""
            else:
                _STATE["voiceState"] = "OFF"
                _STATE["nowPlaying"] = ""
        return json.dumps({
            "running": _STATE["running"],
            "online": _STATE["online"],
            "teamCode": _STATE["teamCode"],
            "uid": _STATE["uid"],
            "nickname": _STATE["nickname"],
            "region": _STATE["region"],
            "membersCount": _STATE["membersCount"],
            "voiceState": _STATE["voiceState"],
            "nowPlaying": _STATE["nowPlaying"],
            "logs": "\n".join(_LOGS),
        })


def _call_bot(coro, timeout: float = 40.0):
    if _BOT is None or _LOOP is None or _LOOP.is_closed():
        raise RuntimeError("বট এখনো চালু হয়নি! আগে 'বট চালু করুন' চাপুন।")
    fut = asyncio.run_coroutine_threadsafe(coro, _LOOP)
    return fut.result(timeout=timeout)


def create_squad_json() -> str:
    try:
        ok, info = _call_bot(_BOT.create_new_squad(reconnected=False), timeout=35.0)
        return json.dumps({"ok": ok, "target": "home", "message": f"TEAM CODE: {info}" if ok else str(info)})
    except Exception as exc:
        return json.dumps({"ok": False, "target": "home", "message": str(exc)})


def join_squad_json(code: str) -> str:
    try:
        ok, info = _call_bot(_BOT.join_squad_code(code), timeout=25.0)
        return json.dumps({"ok": ok, "target": "home", "message": str(info)})
    except Exception as exc:
        return json.dumps({"ok": False, "target": "home", "message": str(exc)})


def open_mic_json() -> str:
    try:
        ok = _call_bot(_BOT.open_voice_mic(), timeout=20.0)
        return json.dumps({
            "ok": bool(ok),
            "target": "home",
            "message": "ভয়েস মাইক কানেক্ট হচ্ছে!" if ok else "আগে স্কোয়াডে থাকুন।",
        })
    except Exception as exc:
        return json.dumps({"ok": False, "target": "home", "message": str(exc)})


def switch_new_guest_json(files_dir: str, region: str = "BD") -> str:
    try:
        import ff_jxe_telegram_bot as bmod
        reg = (region or "BD").strip().upper() or "BD"
        acc = bmod.auto_create_guest_account(reg, "", True)
        bmod._upsert_account(os.path.join(files_dir, "accounts.txt"), acc["uid"], acc["password"], acc["region"])
        with _LOG_LOCK:
            _STATE["uid"] = acc["uid"]
            _STATE["nickname"] = acc.get("nickname", "")
            _STATE["region"] = acc.get("region", reg)
        ok, info = _call_bot(_BOT.switch_account(acc["uid"], acc["password"], region=acc["region"]), timeout=50.0)
        return json.dumps({
            "ok": ok,
            "target": "home",
            "message": f"নতুন Guest ({acc['uid']}) লগইন ও টিম তৈরি: {info}" if ok else f"লগইন ব্যর্থ: {info}",
        })
    except Exception as exc:
        return json.dumps({"ok": False, "target": "home", "message": str(exc)})


def send_chat_json(msg: str) -> str:
    try:
        ok = _call_bot(_BOT.send_team_chat(msg), timeout=15.0)
        return json.dumps({"ok": bool(ok), "target": "home", "message": "মেসেজ পাঠানো হয়েছে!" if ok else "টিমে নেই।"})
    except Exception as exc:
        return json.dumps({"ok": False, "target": "home", "message": str(exc)})


def send_emote_json(emote_id: str) -> str:
    try:
        ok, info = _call_bot(_BOT.perform_emote(int(emote_id)), timeout=15.0)
        return json.dumps({"ok": ok, "target": "home", "message": info})
    except Exception as exc:
        return json.dumps({"ok": False, "target": "home", "message": str(exc)})


def speak_tts_json(text: str) -> str:
    try:
        ok, info = _call_bot(_BOT.speak_tts(text), timeout=35.0)
        return json.dumps({"ok": ok, "target": "music", "message": info})
    except Exception as exc:
        return json.dumps({"ok": False, "target": "music", "message": str(exc)})


def search_songs_json(query: str) -> str:
    try:
        results = _call_bot(_BOT.search_youtube(query), timeout=25.0)
        return json.dumps({"results": results})
    except Exception as exc:
        return json.dumps({"error": str(exc)})


def play_song_url_json(url: str, title: str = "Track") -> str:
    try:
        ok, info = _call_bot(_BOT.download_and_play_url(url, title), timeout=180.0)
        return json.dumps({"ok": ok, "target": "music", "message": info})
    except Exception as exc:
        return json.dumps({"ok": False, "target": "music", "message": str(exc)})


def play_default_json() -> str:
    try:
        if _BOT is None or _LOOP is None:
            raise RuntimeError("বট আগে চালু করুন!")
        audio_path = _BOT.default_audio
        if not os.path.isfile(audio_path):
            return json.dumps({
                "ok": False,
                "target": "music",
                "message": "ডিফল্ট s1.mp3 নেই! 'ফোন থেকে MP3 নিন' বা মিউজিক সার্চ ব্যবহার করুন।",
            })
        ok, info = _call_bot(_BOT.play_file_into_udp(audio_path, title=os.path.basename(audio_path)), timeout=60.0)
        return json.dumps({"ok": ok, "target": "music", "message": info})
    except Exception as exc:
        return json.dumps({"ok": False, "target": "music", "message": str(exc)})


def stop_audio_json() -> str:
    try:
        if _BOT is not None:
            _BOT.stop_current_audio()
        return json.dumps({"ok": True, "target": "music", "message": "মিউজিক বন্ধ করা হয়েছে।"})
    except Exception as exc:
        return json.dumps({"ok": False, "target": "music", "message": str(exc)})


def stop_bot() -> None:
    global _BOT, _LOOP
    bot = _BOT
    loop = _LOOP
    with _LOG_LOCK:
        _STATE["running"] = False
        _STATE["online"] = False
    if bot is not None:
        bot.running = False
        try:
            if loop and not loop.is_closed():
                async def _shutdown():
                    try:
                        await bot.stop_voice_session()
                    except Exception:
                        pass
                    try:
                        await bot._close_sockets()
                    except Exception:
                        pass
                asyncio.run_coroutine_threadsafe(_shutdown(), loop)
        except Exception:
            pass
    append_log("[ANDROID] FTC music bot stopped.")


def create_guests_json(files_dir: str, region: str = "BD", count: int = 1, custom_nick: str = "") -> str:
    os.makedirs(files_dir, exist_ok=True)
    os.chdir(files_dir)
    import ff_account_creator
    ff_account_creator.COUNTRY_CODE = (region or "BD").strip().upper() or "BD"
    accounts, failed, _ = ff_account_creator.create_accounts_batch(
        max(1, min(int(count), 10)),
        out_json=os.path.join(files_dir, "created_accounts.json"),
        workers=min(4, max(1, int(count))),
        custom_nick=custom_nick or "",
        fast=True,
        quiet=True,
    )
    if not accounts:
        return json.dumps({"error": f"Failed to create account (failed={failed})"})
    return json.dumps({"accounts": accounts})


def run_bot_blocking(files_dir: str, config_json: str) -> None:
    global _BOT, _LOOP
    if _BOT is not None:
        stop_bot()
    with _BOT_THREAD_LOCK:
        os.makedirs(files_dir, exist_ok=True)
        os.chdir(files_dir)
        cfg = json.loads(config_json or "{}")

        if not isinstance(sys.stdout, _AndroidLogPipe):
            sys.stdout = _AndroidLogPipe(sys.stdout)
            sys.stderr = _AndroidLogPipe(sys.stderr)

        region = str(cfg.get("region") or "BD").strip().upper() or "BD"
        squad_mode = int(cfg.get("squadMode") or 3)
        uid = str(cfg.get("uid") or "").strip()
        pw = str(cfg.get("password") or "").strip()
        auto_guest = bool(cfg.get("autoGuest", True))
        accounts_path = os.path.join(files_dir, "accounts.txt")

        if cfg.get("botToken"):
            os.environ["TELEGRAM_BOT_TOKEN"] = str(cfg["botToken"]).strip()
        else:
            os.environ.pop("TELEGRAM_BOT_TOKEN", None)
        if cfg.get("adminId"):
            os.environ["TELEGRAM_ADMIN_IDS"] = str(cfg["adminId"]).strip()
        else:
            os.environ.pop("TELEGRAM_ADMIN_IDS", None)

        os.environ["JXE_ANDROID_MODE"] = "1"
        os.environ["FF_REGION"] = region
        os.environ["AUTO_GUEST"] = "1" if auto_guest else "0"

        import ff_jxe_telegram_bot as bmod

        if (not uid or not pw) and not auto_guest:
            accs = bmod._load_all_accounts(accounts_path)
            if accs:
                uid, pw = accs[0]["uid"], accs[0]["password"]
                if accs[0].get("region"):
                    region = accs[0]["region"]

        with _LOG_LOCK:
            _STATE["running"] = True
            _STATE["online"] = False
            _STATE["teamCode"] = "-"
            _STATE["uid"] = uid
            _STATE["region"] = region

        append_log(f"[FTC music bot] Starting Standalone APK Mode | Region={region} | AutoGuest={auto_guest}")

        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        _LOOP = loop

        bot = bmod.JxeTeamMusicBot(
            uid=uid,
            password=pw,
            region=region,
            squad_mode=squad_mode,
            default_audio=os.path.join(files_dir, "s1.mp3"),
            cookies_file=os.path.join(files_dir, "cookies.txt") if os.path.isfile(os.path.join(files_dir, "cookies.txt")) else "",
            accounts_path=accounts_path,
            auto_accept_invites=True,
            auto_guest=auto_guest,
        )
        _BOT = bot

        async def _ui_emit(text: str) -> None:
            append_log(text)

        bot.on_event = _ui_emit

        try:
            token = os.environ.get("TELEGRAM_BOT_TOKEN", "").strip()
            admins = bmod._parse_admin_ids(os.environ.get("TELEGRAM_ADMIN_IDS", ""))
            if token and admins:
                append_log("[FTC music bot] Optional Telegram remote also active.")
                tg_thread = threading.Thread(
                    target=lambda: bmod.run_telegram_bot(bot, token, admins, accounts_path=accounts_path),
                    daemon=True,
                )
                tg_thread.start()
            loop.run_until_complete(bot.supervise_forever())
        except Exception as exc:
            append_log(f"[FTC ERR] {exc}")
        finally:
            with _LOG_LOCK:
                _STATE["running"] = False
                _STATE["online"] = False
            try:
                loop.run_until_complete(bot.stop_voice_session())
            except Exception:
                pass
            try:
                loop.run_until_complete(bot._close_sockets())
            except Exception:
                pass
            try:
                loop.close()
            except Exception:
                pass
            _BOT = None
            _LOOP = None
