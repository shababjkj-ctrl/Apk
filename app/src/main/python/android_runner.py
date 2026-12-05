# -*- coding: utf-8 -*-
"""Android Chaquopy bootstrapper for FTC GAMER GLORY premium bot."""

import asyncio
import builtins
import io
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

        _orig_validate = getattr(_rv, "ValidateProtobufRuntimeVersion", None)

        def _compat_validate(domain, major, minor, patch, suffix, location):
            # All 7.35.1 generated modules and reqClan_pb2 (6.30.0) share PUBLIC wire schema.
            if domain == getattr(_rv.Domain, "PUBLIC", domain) and major in (6, 7):
                return None
            if callable(_orig_validate):
                return _orig_validate(domain, major, minor, patch, suffix, location)
            return None

        _rv.ValidateProtobufRuntimeVersion = _compat_validate
    except Exception:
        pass


def _safe_import_bot_modules():
    """Import app and br_engine safely inside Chaquopy's Android runtime."""
    _orig_makedirs = os.makedirs
    _orig_open = builtins.open
    _orig_gettrace = getattr(sys, "gettrace", None)
    _stashed_mods = {}

    for _dbg_mod in ("pydevd", "debugpy", "pdb", "bdb"):
        if _dbg_mod in sys.modules:
            _stashed_mods[_dbg_mod] = sys.modules.pop(_dbg_mod)

    def _safe_makedirs(name, mode=0o777, exist_ok=False):
        try:
            return _orig_makedirs(name, mode=mode, exist_ok=exist_ok)
        except OSError:
            return None

    def _safe_open(file, mode="r", *args, **kwargs):
        try:
            path_str = os.fspath(file)
        except Exception:
            path_str = str(file)
        if (
            isinstance(mode, str)
            and "w" not in mode
            and "a" not in mode
            and "x" not in mode
            and "b" not in mode
            and path_str.endswith(("br_engine.py", "br_engine.pyc"))
        ):
            return io.StringIO("# [ ENCRYPTED BY @ITZ_JAHID_X ]\n")
        return _orig_open(file, mode, *args, **kwargs)

    os.makedirs = _safe_makedirs
    builtins.open = _safe_open
    if _orig_gettrace is not None:
        sys.gettrace = lambda: None
    try:
        import app
        import br_engine
        return app, br_engine
    finally:
        os.makedirs = _orig_makedirs
        builtins.open = _orig_open
        if _orig_gettrace is not None:
            sys.gettrace = _orig_gettrace
        sys.modules.update(_stashed_mods)


def start_bot_server(data_dir: str, log_callback=None):
    try:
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
        app, br_engine = _safe_import_bot_modules()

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

        try:
            import guest_generator
            guest_generator.DEVICES_FILE = os.path.join(data_dir, "devices.json")
            guest_generator.ACCOUNTS_FILE = os.path.join(data_dir, "accounts.json")
            guest_generator.Config.ACCOUNTS_FILE = os.path.join(data_dir, "accounts.json")
        except Exception:
            pass

        # Forward BotState.log entries directly into Android LogStore
        if log_callback is not None and hasattr(app, "bot_state"):
            _orig_bot_log = app.bot_state.log

            def _hooked_log(msg, level="info"):
                _orig_bot_log(msg, level)
                _emit_log(log_callback, msg, level)

            app.bot_state.log = _hooked_log

        # Ensure 100,000,000 credits for default, existing, and newly registered users
        DEFAULT_CREDITS = 100000000

        def _ensure_all_users_credits():
            try:
                users = app.load_users()
                changed = False
                for _uname, rec in users.items():
                    if int(rec.get("credits", 0) or 0) < DEFAULT_CREDITS:
                        rec["credits"] = DEFAULT_CREDITS
                        changed = True
                if changed:
                    app.save_users(users)
            except Exception:
                pass

        _ensure_all_users_credits()

        _orig_api_register = app.api_register

        async def _api_register_100m(request):
            resp = await _orig_api_register(request)
            _ensure_all_users_credits()
            return resp

        app.api_register = _api_register_100m

        if hasattr(app, "api_me"):
            _orig_api_me = app.api_me

            async def _api_me_100m(request):
                _ensure_all_users_credits()
                return await _orig_api_me(request)

            app.api_me = _api_me_100m

        # Bypass login/account creation: every APK user directly enters dashboard with 100M credits
        if hasattr(app, "_current_user"):
            _orig_current_user = app._current_user

            def _direct_user(request):
                user = _orig_current_user(request)
                if user:
                    return user
                return {"username": "admin", "is_admin": False}

            app._current_user = _direct_user

        if hasattr(app, "serve_dashboard") and hasattr(app, "serve_login"):
            app.serve_login = app.serve_dashboard

        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        loop.run_until_complete(app.main())
    except Exception:
        tb = traceback.format_exc()
        for line in tb.splitlines():
            if line.strip():
                _emit_log(log_callback, line, "error")
        raise
