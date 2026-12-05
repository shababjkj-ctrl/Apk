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

        # ==================== PARALLEL MATCHMAKING + SQUAD SELF-HEAL ====================
        import time as _time
        parallel_cfg_file = os.path.join(data_dir, "parallel_settings.json")

        def _load_parallel_cfg():
            cfg = {
                "max_concurrent_matches": 0,   # 0 = Unlimited parallel matches
                "match_idle_timeout": 15.0,    # Fast match slot release without losing glory
                "match_search_timeout": 16.0,  # Fast queue restart instead of waiting 45s
            }
            try:
                if os.path.exists(parallel_cfg_file):
                    import json as _json
                    with open(parallel_cfg_file, "r", encoding="utf-8") as _f:
                        raw = _json.load(_f)
                    if isinstance(raw, dict):
                        if "max_concurrent_matches" in raw:
                            cfg["max_concurrent_matches"] = max(0, min(100, int(raw["max_concurrent_matches"])))
                        if "match_idle_timeout" in raw:
                            cfg["match_idle_timeout"] = max(8.0, min(60.0, float(raw["match_idle_timeout"])))
                        if "match_search_timeout" in raw:
                            cfg["match_search_timeout"] = max(10.0, min(90.0, float(raw["match_search_timeout"])))
            except Exception:
                pass
            return cfg

        def _apply_parallel_cfg(cfg):
            try:
                br_engine.MAX_CONCURRENT_MATCHES = int(cfg["max_concurrent_matches"])
                br_engine.MATCH_IDLE_TIMEOUT = float(cfg["match_idle_timeout"])
                br_engine.MATCH_SEARCH_TIMEOUT = float(cfg["match_search_timeout"])
                br_engine.MATCH_WATCHDOG_CHECK = 5.0
                # Squad formation pacing + anti-stuck recovery (prevents 1/4 leader-only stalls)
                br_engine.TEAM_READY_DELAY = 0.45
                br_engine.TEAM_CREATE_WAIT = 0.40
                br_engine.TEAM_FINAL_WAIT = 0.05
                br_engine.TEAM_INVITE_CYCLE_WAIT = 0.30
                br_engine.TEAM_INVITE_MAX_TIME = 8.0
                br_engine.TEAM_PEER_WAIT_TIMEOUT = 8.0
                br_engine.START_MATCH_INTERVAL = 0.12
                br_engine.NEW_MATCH_DELAY = 0.005
                br_engine.NON_MATCH_RECONNECT_DELAY = 0.10
            except Exception:
                pass
            try:
                app.MATCH_IDLE_TIMEOUT = float(cfg["match_idle_timeout"])
                app.TEAM_PEER_WAIT_TIMEOUT = 8.0
                app.TEAM_READY_DELAY = 0.45
                app.TEAM_CREATE_WAIT = 0.40
                app.START_MATCH_INTERVAL = 0.12
                app.NEW_MATCH_DELAY = 0.005
            except Exception:
                pass

        _apply_parallel_cfg(_load_parallel_cfg())

        if hasattr(br_engine, "_team_member_reset"):
            _orig_tm_reset = br_engine._team_member_reset

            async def _ftc_team_member_reset(keep_leader=True, ts=None):
                res = await _orig_tm_reset(keep_leader=keep_leader, ts=ts)
                target = ts if isinstance(ts, dict) else getattr(br_engine, "_team_state", None)
                if isinstance(target, dict):
                    target["_ftc_form_at"] = _time.time()
                    target["_ftc_heal_stage"] = 0
                    la = target.get("last_accept")
                    if isinstance(la, dict) and not keep_leader:
                        la.clear()
                return res

            br_engine._team_member_reset = _ftc_team_member_reset

        if hasattr(br_engine, "_trigger_squad_restart"):
            _orig_trig_restart = br_engine._trigger_squad_restart

            async def _ftc_trigger_squad_restart(ts, reason="Squad restart"):
                if isinstance(ts, dict):
                    ts["_ftc_form_at"] = _time.time()
                    ts["_ftc_heal_stage"] = 0
                    la = ts.get("last_accept")
                    if isinstance(la, dict):
                        la.clear()
                return await _orig_trig_restart(ts, reason)

            br_engine._trigger_squad_restart = _ftc_trigger_squad_restart

        async def _squad_self_heal_loop():
            await asyncio.sleep(2.0)
            while True:
                try:
                    now = _time.time()
                    states = getattr(br_engine, "_team_states", None)
                    if isinstance(states, dict):
                        team_bots = int(getattr(br_engine, "TEAM_BOTS", 4) or 4)
                        team_size = int(getattr(br_engine, "TEAM_SIZE", 4) or 4)
                        for gid, ts in list(states.items()):
                            if not isinstance(ts, dict) or ts.get("searching"):
                                continue
                            peers = ts.get("peers") or {}
                            members = ts.get("members") or set()
                            leader_uid = ts.get("leader_uid")
                            if len(peers) < team_bots or not leader_uid or leader_uid not in peers:
                                ts["_ftc_form_at"] = 0.0
                                ts["_ftc_heal_stage"] = 0
                                continue
                            if len(members) >= team_size:
                                ts["_ftc_form_at"] = 0.0
                                ts["_ftc_heal_stage"] = 0
                                continue
                            form_at = float(ts.get("_ftc_form_at") or 0.0)
                            if form_at <= 0.0:
                                ts["_ftc_form_at"] = now
                                continue
                            age = now - form_at
                            stage = int(ts.get("_ftc_heal_stage") or 0)
                            has_team_code = bool(ts.get("team_code"))

                            if len(members) <= 1 and not has_team_code and stage == 0 and age >= 2.2:
                                ts["_ftc_heal_stage"] = 1
                                try:
                                    pinfo = peers.get(leader_uid) or {}
                                    w = pinfo.get("writer")
                                    ad = pinfo.get("data") or {}
                                    key = pinfo.get("key") or ad.get("aes_ak") or getattr(br_engine, "AES_KEY", None)
                                    iv = pinfo.get("iv") or ad.get("iv_i") or getattr(br_engine, "AES_IV", None)
                                    reg = str(ad.get("region") or "BD").upper()
                                    oid = ad.get("account_id") or leader_uid
                                    if w and not w.is_closing() and key and iv:
                                        if hasattr(br_engine, "team_fresh"):
                                            tf_pkt = br_engine.team_fresh(int(oid), key, iv, region=reg)
                                            w.write(tf_pkt)
                                            await w.drain()
                                            await asyncio.sleep(0.25)
                                        ct_pkt = br_engine.create_team(key, iv, region=reg, game_version="1.132.21")
                                        if not w.is_closing():
                                            w.write(ct_pkt)
                                            await w.drain()
                                        la = ts.get("last_accept")
                                        if isinstance(la, dict):
                                            la.clear()
                                        if hasattr(app, "bot_state"):
                                            app.bot_state.log(
                                                f"[SQUAD-FIX] [{gid}] Leader {leader_uid} missing team_code -> refreshed & re-created 4/4 squad",
                                                "info",
                                            )
                                except Exception:
                                    pass
                            elif len(members) <= 1 and stage < 2 and age >= 4.8:
                                ts["_ftc_heal_stage"] = 2
                                ts["_ftc_form_at"] = now
                                if hasattr(app, "bot_state"):
                                    app.bot_state.log(
                                        f"[SQUAD-FIX] [{gid}] Stuck at 1/{team_size} (Leader only) -> fast squad rebuild",
                                        "warning",
                                    )
                                if hasattr(br_engine, "_trigger_squad_restart"):
                                    await br_engine._trigger_squad_restart(
                                        ts,
                                        f"Leader-only stuck (1/{team_size}) -> fast rebuild",
                                    )
                except Exception:
                    pass
                await asyncio.sleep(0.8)

        _parallel_launching = False

        async def _launch_parallel_squads(region, clan_id, total_bots, owner_username=None):
            nonlocal _parallel_launching
            _parallel_launching = True
            try:
                remaining = max(1, min(20, int(total_bots)))
                chunks = []
                while remaining > 0:
                    take = min(4, remaining)
                    chunks.append(take)
                    remaining -= take

                total_squads = len(chunks)
                if total_squads > 1 and hasattr(app, "bot_state"):
                    app.bot_state.log(
                        f"[PARALLEL] Queued {total_squads} parallel squads ({sum(chunks)} FTC bots) for Guild {clan_id} ({region})",
                        "info",
                    )
                for idx, chunk_size in enumerate(chunks, start=1):
                    if total_squads > 1 and hasattr(app, "bot_state"):
                        app.bot_state.log(
                            f"[PARALLEL {idx}/{total_squads}] Deploying Squad #{idx} ({chunk_size} FTC bots)...",
                            "info",
                        )
                    await app.create_four_accounts(
                        region,
                        clan_id,
                        chunk_size,
                        "FTC",
                        owner_username=owner_username,
                    )
                    if idx < total_squads:
                        await asyncio.sleep(0.25)
            finally:
                _parallel_launching = False

        if hasattr(app, "api_create_team"):
            async def _parallel_api_create_team(request):
                import aiohttp.web
                try:
                    body = await request.json()
                    region = str(body.get("region", "BD")).upper()
                    clan_id = str(body.get("clan_id", "")).strip() or "3101807266"
                    count = max(1, min(20, int(body.get("count", 4))))
                    if _parallel_launching or getattr(app.bot_state, "creating", False):
                        return aiohttp.web.json_response({"ok": False, "error": "Creation already in progress"})
                    asyncio.create_task(_launch_parallel_squads(region, clan_id, count))
                    return aiohttp.web.json_response({"ok": True, "msg": f"Deploying {count} FTC bots in parallel for {region}..."})
                except Exception as exc:
                    return aiohttp.web.json_response({"ok": False, "error": str(exc)})

            app.api_create_team = _parallel_api_create_team

        if hasattr(app, "api_start_guild"):
            async def _parallel_api_start_guild(request):
                import aiohttp.web
                s = app._current_user(request)
                if not s:
                    return aiohttp.web.json_response({"ok": False, "error": "Not logged in"})
                body = await request.json()
                guild_id = str(body.get("clan_id") or body.get("guild_id", "")).strip()
                count = max(1, min(20, int(body.get("count", 4))))
                region = str(body.get("region", "BD")).upper()
                if not guild_id:
                    return aiohttp.web.json_response({"ok": False, "error": "Guild / Clan ID is required"})
                if _parallel_launching or getattr(app.bot_state, "creating", False):
                    return aiohttp.web.json_response({"ok": False, "error": "Another squad launch is already in progress. Wait a moment and retry."})
                _ensure_all_users_credits()
                users = app.load_users()
                u = users.get(s["username"])
                if not u or int(u.get("credits", 0) or 0) < count:
                    return aiohttp.web.json_response({"ok": False, "error": f"Insufficient credits (Need {count})"})
                u["credits"] = int(u.get("credits", 0)) - count
                u.setdefault("guilds", []).append({
                    "guild_id": guild_id,
                    "clan_id": guild_id,
                    "count": count,
                    "region": region,
                    "at": _time.time(),
                })
                app.save_users(users)
                asyncio.create_task(_launch_parallel_squads(region, guild_id, count, owner_username=s["username"]))
                return aiohttp.web.json_response({"ok": True, "credits_left": u["credits"], "bots": count})

            app.api_start_guild = _parallel_api_start_guild

        async def _api_parallel_settings(request):
            import aiohttp.web
            import json as _json
            if request.method == "POST":
                try:
                    body = await request.json()
                except Exception:
                    body = {}
                cfg = _load_parallel_cfg()
                if "max_concurrent_matches" in body:
                    cfg["max_concurrent_matches"] = max(0, min(100, int(body["max_concurrent_matches"])))
                if "match_idle_timeout" in body:
                    cfg["match_idle_timeout"] = max(8.0, min(60.0, float(body["match_idle_timeout"])))
                if "match_search_timeout" in body:
                    cfg["match_search_timeout"] = max(10.0, min(90.0, float(body["match_search_timeout"])))
                try:
                    with open(parallel_cfg_file, "w", encoding="utf-8") as _f:
                        _json.dump(cfg, _f, indent=2)
                except Exception:
                    pass
                _apply_parallel_cfg(cfg)
                if hasattr(app, "bot_state"):
                    mode_txt = "UNLIMITED" if cfg["max_concurrent_matches"] == 0 else str(cfg["max_concurrent_matches"])
                    app.bot_state.log(
                        f"[PARALLEL] Matchmaking speed: {mode_txt} | Idle {cfg['match_idle_timeout']}s | Search {cfg['match_search_timeout']}s | Auto-Heal ON",
                        "success",
                    )
                return aiohttp.web.json_response({"ok": True, **cfg})

            cfg = _load_parallel_cfg()
            return aiohttp.web.json_response({
                "ok": True,
                "max_concurrent_matches": int(getattr(br_engine, "MAX_CONCURRENT_MATCHES", cfg["max_concurrent_matches"])),
                "match_idle_timeout": float(getattr(br_engine, "MATCH_IDLE_TIMEOUT", cfg["match_idle_timeout"])),
                "match_search_timeout": float(getattr(br_engine, "MATCH_SEARCH_TIMEOUT", cfg["match_search_timeout"])),
            })

        if hasattr(app, "create_web_app"):
            _orig_create_web_app = app.create_web_app

            def _wrapped_create_web_app():
                web_app = _orig_create_web_app()
                web_app.router.add_get("/api/parallel/settings", _api_parallel_settings)
                web_app.router.add_post("/api/parallel/settings", _api_parallel_settings)
                return web_app

            app.create_web_app = _wrapped_create_web_app

        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        loop.create_task(_squad_self_heal_loop())
        loop.run_until_complete(app.main())
    except Exception:
        tb = traceback.format_exc()
        for line in tb.splitlines():
            if line.strip():
                _emit_log(log_callback, line, "error")
        raise
