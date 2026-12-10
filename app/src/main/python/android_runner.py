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
            guest_generator.DATA_DIR = data_dir
            guest_generator.DEVICES_FILE = os.path.join(data_dir, "devices.json")
            guest_generator.ACCOUNTS_FILE = os.path.join(data_dir, "accounts.json")
            guest_generator.Config.ACCOUNTS_FILE = os.path.join(data_dir, "accounts.json")
        except Exception:
            pass

        # Forward BotState.log entries into Android LogStore
        if hasattr(app, "bot_state"):
            _orig_bot_log = app.bot_state.log

            def _hooked_log(msg, level="info"):
                _orig_bot_log(msg, level)
                if log_callback is not None:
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

        # Support launching 1-20 bots (1-5 parallel squads of 4)
        import time as _time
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

        # Clean match counter & per-bot live tracking
        if hasattr(app, "bot_state"):
            _bs = app.bot_state
            if hasattr(_bs, "increment_match"):
                _orig_inc_match = _bs.increment_match

                def _ftc_increment_match(uid):
                    key = _bs._resolve_uid(uid)
                    if key not in _bs.accounts:
                        return None
                    return _orig_inc_match(uid)

                _bs.increment_match = _ftc_increment_match

            if hasattr(_bs, "update_status"):
                _orig_upd_status = _bs.update_status

                def _ftc_update_status(uid, status, matches=None):
                    res = _orig_upd_status(uid, status, matches=matches)
                    key = _bs._resolve_uid(uid)
                    st_u = str(status or "").upper()
                    if key in _bs.accounts:
                        if matches is not None:
                            _bs.accounts[key]["active_matches"] = max(0, int(matches))
                        elif st_u in ("OFFLINE", "PAUSED", "ERROR"):
                            _bs.accounts[key]["active_matches"] = 0
                        elif "IN_MATCH" in st_u and int(_bs.accounts[key].get("active_matches", 0) or 0) == 0:
                            _bs.accounts[key]["active_matches"] = 1
                    return res

                _bs.update_status = _ftc_update_status

        def _recompute_active_match_totals():
            if not hasattr(app, "bot_state"):
                return
            bs = app.bot_state
            accs = list(bs.accounts.values())
            bs.total_matches = sum(
                int(a.get("matches_played", a.get("matches", 0)) or 0) for a in accs
            )
            bs.total_exp_gained = sum(
                int(a.get("gained_exp", 0) or 0) for a in accs
            )
            has_teams = False
            try:
                has_teams = bool(app.load_all_team_files())
            except Exception:
                has_teams = False
            if not accs and not has_teams:
                bs.total_matches = 0
                bs.matches_started = 0
                bs.total_exp_gained = 0

        if hasattr(app, "api_team_delete"):
            _orig_api_team_delete = app.api_team_delete

            async def _ftc_api_team_delete(request):
                import json as _json
                removed_keys = set()
                try:
                    body = await request.json()
                    group_id = str(body.get("group_id") or "").strip()
                    clan_id = str(body.get("clan_id") or "").strip()
                    tdir = getattr(app, "TEAMS_DIR", "")
                    if tdir and os.path.exists(tdir) and (group_id or clan_id):
                        for fname in os.listdir(tdir):
                            if not (fname.startswith("group_") and fname.endswith(".json")):
                                continue
                            fp = os.path.join(tdir, fname)
                            try:
                                with open(fp, "r", encoding="utf-8") as _f:
                                    td = _json.load(_f)
                                tgid = str(td.get("group_id") or td.get("clan_id") or "")
                                tcid = str(td.get("clan_id") or "")
                                match = (group_id and (tgid == group_id or fname == f"group_{group_id}.json")) or (
                                    not group_id and clan_id and tcid == clan_id
                                )
                                if match:
                                    for a in td.get("accounts", []):
                                        u = str(a.get("uid") or "")
                                        aid = str(a.get("account_id") or "")
                                        if u:
                                            removed_keys.add(u)
                                        if aid:
                                            removed_keys.add(aid)
                            except Exception:
                                pass
                except Exception:
                    pass

                resp = await _orig_api_team_delete(request)

                if hasattr(app, "bot_state"):
                    bs = app.bot_state
                    expanded_keys = set(removed_keys)
                    for k in list(removed_keys):
                        for mapped in (bs.auth_to_game_id.get(k), bs.game_to_auth_id.get(k)):
                            if mapped:
                                expanded_keys.add(mapped)
                    for k in expanded_keys:
                        bs.accounts.pop(k, None)
                        bs.paused.discard(k)
                        bs.writers.pop(k, None)
                        bs.auth_to_game_id.pop(k, None)
                        bs.game_to_auth_id.pop(k, None)
                _recompute_active_match_totals()
                return resp

            app.api_team_delete = _ftc_api_team_delete

        if hasattr(app, "api_account_delete"):
            _orig_api_account_delete = app.api_account_delete

            async def _ftc_api_account_delete(request):
                resp = await _orig_api_account_delete(request)
                _recompute_active_match_totals()
                return resp

            app.api_account_delete = _ftc_api_account_delete

        if hasattr(app, "api_stats"):
            _orig_api_stats = app.api_stats

            async def _ftc_api_stats(request):
                import json as _json
                import aiohttp.web
                _recompute_active_match_totals()
                resp = await _orig_api_stats(request)
                try:
                    raw = getattr(resp, "text", None)
                    if raw:
                        data = _json.loads(raw)
                        accs = data.get("accounts") or []
                        for a in accs:
                            st_u = str(a.get("status") or "").upper()
                            am = int(a.get("active_matches", 0) or 0)
                            if st_u in ("OFFLINE", "PAUSED", "ERROR"):
                                am = 0
                            elif "IN_MATCH" in st_u and am <= 0:
                                am = 1
                            a["active_matches"] = am
                        data["total_active_matches"] = sum(int(a.get("active_matches", 0) or 0) for a in accs)
                        data["total_matches"] = sum(
                            int(a.get("matches_played", a.get("matches", 0)) or 0) for a in accs
                        )
                        if hasattr(app, "bot_state"):
                            app.bot_state.total_matches = int(data["total_matches"])
                        return aiohttp.web.Response(
                            text=_json.dumps(data, default=str, ensure_ascii=False),
                            content_type="application/json",
                            charset="utf-8",
                        )
                except Exception:
                    pass
                return resp

            app.api_stats = _ftc_api_stats

        if hasattr(app, "api_teams"):
            _orig_api_teams = app.api_teams

            async def _ftc_api_teams(request):
                import json as _json
                import aiohttp.web
                resp = await _orig_api_teams(request)
                try:
                    raw = getattr(resp, "text", None)
                    if raw:
                        data = _json.loads(raw)
                        for t in data.get("teams") or []:
                            bots = t.get("bots_live") or []
                            for b in bots:
                                st_u = str(b.get("status") or "").upper()
                                am = int(b.get("active_matches", 0) or 0)
                                if st_u in ("OFFLINE", "PAUSED", "ERROR"):
                                    am = 0
                                elif "IN_MATCH" in st_u and am <= 0:
                                    am = 1
                                b["active_matches"] = am
                            t["active_matches"] = max((int(b.get("active_matches", 0) or 0) for b in bots), default=0)
                            t["total_bot_live_matches"] = sum(int(b.get("active_matches", 0) or 0) for b in bots)
                        return aiohttp.web.json_response(data)
                except Exception:
                    pass
                return resp

            app.api_teams = _ftc_api_teams

        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        loop.run_until_complete(app.main())
    except Exception:
        tb = traceback.format_exc()
        for line in tb.splitlines():
            if line.strip():
                _emit_log(log_callback, line, "error")
        raise
