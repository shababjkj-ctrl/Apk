import asyncio
import glob
import json
import os
import re
import threading

_LOCK = threading.Lock()
_BOT = None
_LOOP = None
_BOT_THREAD_LOCK = threading.Lock()
_AUTO_LOOP_SONG = True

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
    "defaultSongName": "",
}


def _find_default_song(files_dir: str):
    if not files_dir or not os.path.isdir(files_dir):
        return "", ""
    name_file = os.path.join(files_dir, "default_song_name.txt")
    display_name = ""
    if os.path.isfile(name_file):
        try:
            display_name = open(name_file, "r", encoding="utf-8", errors="ignore").read().strip()
        except Exception:
            display_name = ""
    matches = sorted(
        p for p in glob.glob(os.path.join(files_dir, "default_song.*"))
        if not p.endswith(".txt") and os.path.isfile(p) and os.path.getsize(p) > 0
    )
    if matches:
        return matches[0], (display_name or os.path.basename(matches[0]))
    legacy = os.path.join(files_dir, "s1.mp3")
    if os.path.isfile(legacy) and os.path.getsize(legacy) > 0:
        return legacy, (display_name or "s1.mp3")
    return "", ""


def get_state_json(files_dir: str = "") -> str:
    bot = _BOT
    song_path, song_name = _find_default_song(files_dir)
    with _LOCK:
        if song_name:
            _STATE["defaultSongName"] = song_name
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
                _STATE["voiceState"] = "ON"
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
            "defaultSongName": _STATE["defaultSongName"],
        })


def _call_bot(coro, timeout: float = 40.0):
    if _BOT is None or _LOOP is None or _LOOP.is_closed():
        raise RuntimeError("Bot is not running. Tap Start Bot first.")
    fut = asyncio.run_coroutine_threadsafe(coro, _LOOP)
    return fut.result(timeout=timeout)


def set_default_song(song_path: str, display_name: str = "") -> str:
    global _AUTO_LOOP_SONG
    _AUTO_LOOP_SONG = True
    clean_name = display_name or os.path.basename(song_path)
    with _LOCK:
        _STATE["defaultSongName"] = clean_name
    bot = _BOT
    if bot is not None:
        bot.default_audio = song_path
        bot._user_stopped = False
        try:
            bot._opus_cache.clear()
        except Exception:
            pass
        if _LOOP and not _LOOP.is_closed() and getattr(bot, "is_online", False):
            try:
                _call_bot(bot.play_file_into_udp(song_path, title=clean_name), timeout=60.0)
                return json.dumps({
                    "ok": True,
                    "songName": clean_name,
                    "message": f"Saved & playing: {clean_name} (old song deleted)",
                })
            except Exception as exc:
                return json.dumps({
                    "ok": False,
                    "songName": clean_name,
                    "message": f"Saved {clean_name}, play error: {exc}",
                })
    return json.dumps({
        "ok": True,
        "songName": clean_name,
        "message": f"Saved: {clean_name}. Tap Start Bot to loop in game.",
    })


def create_squad_json() -> str:
    try:
        ok, info = _call_bot(_BOT.create_new_squad(reconnected=False), timeout=35.0)
        return json.dumps({"ok": ok, "target": "home", "message": f"Team Code: {info}" if ok else str(info)})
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
            "message": "Voice mic connecting." if ok else "Join or create a team first.",
        })
    except Exception as exc:
        return json.dumps({"ok": False, "target": "home", "message": str(exc)})


def switch_new_guest_json(files_dir: str, region: str = "BD") -> str:
    try:
        import ff_jxe_telegram_bot as bmod
        reg = (region or "BD").strip().upper() or "BD"
        acc = bmod.auto_create_guest_account(reg, "", True)
        bmod._upsert_account(os.path.join(files_dir, "accounts.txt"), acc["uid"], acc["password"], acc["region"])
        with _LOCK:
            _STATE["uid"] = acc["uid"]
            _STATE["nickname"] = acc.get("nickname", "")
            _STATE["region"] = acc.get("region", reg)
        ok, info = _call_bot(_BOT.switch_account(acc["uid"], acc["password"], region=acc["region"]), timeout=50.0)
        return json.dumps({
            "ok": ok,
            "target": "home",
            "message": f"Logged in Guest {acc['uid']} | Team: {info}" if ok else f"Login failed: {info}",
        })
    except Exception as exc:
        return json.dumps({"ok": False, "target": "home", "message": str(exc)})


def play_default_json(files_dir: str = "") -> str:
    global _AUTO_LOOP_SONG
    try:
        if _BOT is None or _LOOP is None:
            raise RuntimeError("Start the bot first.")
        song_path, song_name = _find_default_song(files_dir)
        if not song_path:
            return json.dumps({
                "ok": False,
                "target": "music",
                "message": "No audio file added yet. Tap Add Song From Device first.",
            })
        _BOT.default_audio = song_path
        _AUTO_LOOP_SONG = True
        _BOT._user_stopped = False
        ok, info = _call_bot(_BOT.play_file_into_udp(song_path, title=song_name), timeout=60.0)
        return json.dumps({"ok": ok, "target": "music", "message": info})
    except Exception as exc:
        return json.dumps({"ok": False, "target": "music", "message": str(exc)})


def stop_audio_json() -> str:
    global _AUTO_LOOP_SONG
    _AUTO_LOOP_SONG = False
    try:
        if _BOT is not None:
            _BOT.stop_current_audio()
        return json.dumps({"ok": True, "target": "music", "message": "Song stopped."})
    except Exception as exc:
        return json.dumps({"ok": False, "target": "music", "message": str(exc)})


def stop_bot() -> None:
    bot = _BOT
    loop = _LOOP
    with _LOCK:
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
    global _BOT, _LOOP, _AUTO_LOOP_SONG
    if _BOT is not None:
        stop_bot()
    with _BOT_THREAD_LOCK:
        os.makedirs(files_dir, exist_ok=True)
        os.chdir(files_dir)
        cfg = json.loads(config_json or "{}")

        region = str(cfg.get("region") or "BD").strip().upper() or "BD"
        uid = str(cfg.get("uid") or "").strip()
        pw = str(cfg.get("password") or "").strip()
        auto_guest = bool(cfg.get("autoGuest", True))
        accounts_path = os.path.join(files_dir, "accounts.txt")
        song_path, song_name = _find_default_song(files_dir)
        _AUTO_LOOP_SONG = True

        os.environ["JXE_ANDROID_MODE"] = "1"
        os.environ["FF_REGION"] = region
        os.environ["AUTO_GUEST"] = "1" if auto_guest else "0"

        import ff_jxe_telegram_bot as bmod

        with _LOCK:
            _STATE["running"] = True
            _STATE["online"] = False
            _STATE["teamCode"] = "-"
            _STATE["uid"] = uid
            _STATE["region"] = region
            if song_name:
                _STATE["defaultSongName"] = song_name

        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        _LOOP = loop

        bot = bmod.JxeTeamMusicBot(
            uid=uid,
            password=pw,
            region=region,
            squad_mode=3,
            default_audio=song_path or os.path.join(files_dir, "default_song.mp3"),
            accounts_path=accounts_path,
            auto_accept_invites=True,
            auto_guest=auto_guest,
        )
        _BOT = bot

        async def _ui_emit(text: str) -> None:
            m = re.search(r"TEAM CODE:\s*([A-Za-z0-9]+)", text or "")
            if m:
                with _LOCK:
                    _STATE["teamCode"] = m.group(1)
            m_nick = re.search(r"Nick:\s*([^(\n]+)", text or "")
            if m_nick:
                with _LOCK:
                    _STATE["nickname"] = m_nick.group(1).strip()

        bot.on_event = _ui_emit

        async def _default_song_loop_task() -> None:
            while bot.running:
                await asyncio.sleep(1.5)
                if not (_AUTO_LOOP_SONG and bot.is_online and bot.current_room_id):
                    continue
                cur_path, cur_name = _find_default_song(files_dir)
                if not cur_path:
                    continue
                bot.default_audio = cur_path
                vc = getattr(bot, "voice_client", None)
                if vc is None or not getattr(vc, "is_running", False):
                    try:
                        await bot.open_voice_mic(audio_file=cur_path)
                    except Exception:
                        pass
                elif getattr(bot, "_voice_ready", False) and not vc.has_audio() and not bot._user_stopped:
                    try:
                        await bot.play_file_into_udp(cur_path, title=cur_name, is_auto=True)
                    except Exception:
                        pass

        async def _runner() -> None:
            loop_task = asyncio.create_task(_default_song_loop_task())
            try:
                await bot.supervise_forever()
            finally:
                loop_task.cancel()

        try:
            loop.run_until_complete(_runner())
        except Exception:
            pass
        finally:
            with _LOCK:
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
