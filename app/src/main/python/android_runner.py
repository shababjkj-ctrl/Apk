# -*- coding: utf-8 -*-
"""Android Chaquopy bootstrapper for FTC GAMER GLORY premium bot."""

import asyncio
import os
import sys
import traceback


def _emit_log(cb, msg, level):
    if cb is None:
        return
    try:
        if hasattr(cb, "onLog"):
            cb.onLog(str(msg), str(level or "info"))
        else:
            cb(str(msg), str(level or "info"))
    except Exception:
        pass


class _LogForwarder:
    def __init__(self, orig_stream, level, callback):
        self._orig = orig_stream
        self._level = level
        self._cb = callback
        self._buf = ""

    def write(self, s):
        if self._orig is not None:
            try:
                self._orig.write(s)
            except Exception:
                pass
        if not s:
            return
        self._buf += str(s)
        while "\n" in self._buf:
            line, self._buf = self._buf.split("\n", 1)
            clean = line.strip()
            if clean:
                _emit_log(self._cb, clean, self._level)

    def flush(self):
        if self._orig is not None:
            try:
                self._orig.flush()
            except Exception:
                pass

    def isatty(self):
        return False


def _patch_protobuf_runtime_check():
    try:
        from google.protobuf import runtime_version as _rv
        _rv.ValidateProtobufRuntimeVersion = lambda *args, **kwargs: None
    except Exception:
        pass


def start_bot_server(data_dir: str, log_callback=None):
    os.makedirs(data_dir, exist_ok=True)
    os.environ["FTC_DATA_DIR"] = data_dir
    os.environ["PORT"] = "20000"
    os.environ.setdefault("PROTOCOL_BUFFERS_PYTHON_IMPLEMENTATION", "python")

    base_dir = os.path.dirname(os.path.abspath(__file__))
    if base_dir not in sys.path:
        sys.path.insert(0, base_dir)

    if log_callback is not None:
        sys.stdout = _LogForwarder(sys.stdout, "info", log_callback)
        sys.stderr = _LogForwarder(sys.stderr, "error", log_callback)

    _patch_protobuf_runtime_check()

    # Guard os.makedirs during module import in case AssetFinder base_dir is read-only
    _orig_makedirs = os.makedirs

    def _safe_makedirs(name, mode=0o777, exist_ok=False):
        try:
            return _orig_makedirs(name, mode=mode, exist_ok=exist_ok)
        except OSError:
            return None

    os.makedirs = _safe_makedirs
    try:
        try:
            import app
            import br_engine
        except BaseException:
            # Chaquopy forwards stderr to Android LogStore through _LogForwarder.
            print("[FTC][PYTHON] Runtime initialization failed; full traceback follows:", file=sys.stderr)
            traceback.print_exc(file=sys.stderr)
            raise
    finally:
        os.makedirs = _orig_makedirs

    # Redirect mutable runtime files to Android app's writable filesDir
    teams_dir = os.path.join(data_dir, "teams")
    os.makedirs(teams_dir, exist_ok=True)

    app.ACCOUNTS_FILE = os.path.join(data_dir, "accounts.json")
    app.TOKEN_CACHE_FILE = os.path.join(data_dir, "token_cache.json")
    app.DEVICES_FILE = os.path.join(data_dir, "devices.json")
    app.GLORY_FILE = os.path.join(data_dir, "glory.json")
    app.CLAN_HISTORY_FILE = os.path.join(data_dir, "clan_history.json")
    app.USERS_FILE = os.path.join(data_dir, "users.json")
    app.COUPONS_FILE = os.path.join(data_dir, "coupons.json")
    app.NOTICES_FILE = os.path.join(data_dir, "notices.json")
    app.TEAMS_DIR = teams_dir
    app.TEMPLATES_DIR = os.path.join(base_dir, "templates")
    app.ASSETS_DIR = os.path.join(base_dir, "assets")

    for attr, fname in (
        ("TOKEN_CACHE_FILE", "token_cache.json"),
        ("DEVICES_FILE", "devices.json"),
        ("ACCOUNTS_FILE", "accounts.json"),
    ):
        if hasattr(br_engine, attr):
            setattr(br_engine, attr, os.path.join(data_dir, fname))

    # Forward BotState.log entries directly into Android LogStore
    if log_callback is not None and hasattr(app, "bot_state"):
        _orig_bot_log = app.bot_state.log

        def _hooked_log(msg, level="info"):
            _orig_bot_log(msg, level)
            _emit_log(log_callback, msg, level)

        app.bot_state.log = _hooked_log

    # Ensure 10,000,000 credits for default, existing, and newly registered users
    DEFAULT_CREDITS = 10000000
    try:
        users = app.load_users()
        changed = False
        for uname, rec in users.items():
            if int(rec.get("credits", 0) or 0) < DEFAULT_CREDITS:
                rec["credits"] = DEFAULT_CREDITS
                changed = True
        if changed:
            app.save_users(users)
    except Exception:
        pass

    _orig_api_register = app.api_register

    async def _api_register_10m(request):
        resp = await _orig_api_register(request)
        try:
            body_text = getattr(resp, "text", None)
            if body_text and '"ok": true' in body_text.lower():
                users = app.load_users()
                changed = False
                for uname, rec in users.items():
                    if int(rec.get("credits", 0) or 0) < DEFAULT_CREDITS:
                        rec["credits"] = DEFAULT_CREDITS
                        changed = True
                if changed:
                    app.save_users(users)
        except Exception:
            pass
        return resp

    app.api_register = _api_register_10m

    loop = asyncio.new_event_loop()
    asyncio.set_event_loop(loop)
    loop.run_until_complete(app.main())
