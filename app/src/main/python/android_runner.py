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

        # Apply updated BD capture _sync_build_player_state_sync_2001 into br_engine namespace
        try:
            _patch_2001_src = """
def _sync_build_player_state_sync_2001(key_bytes, mask, msg_key, slot, pos, stick, move_input, vel, physx_state, physx_pose, facing, net_tick, counter_ms, ack_order=None):
    body = bytearray()
    # BD capture slot header: (1 << 24) | slot -> 81 80 80 08
    body += _sync_uleb_encode((1 << 24) | int(slot))
    for value in (*pos, *stick, *move_input, *vel):
        body += _sync_zigzag_encode(int(round(value)))
    body += _sync_uleb_encode(int(physx_state))
    body += _sync_uleb_encode(int(physx_pose))
    # 3-axis facing ULEB128 varint + 2x 0x00 bytes (CMD_2001_Data.json)
    body += _sync_uleb_encode(float_to_u32(facing[0]))
    body += _sync_uleb_encode(float_to_u32(facing[1]))
    body += _sync_uleb_encode(float_to_u32(facing[2]))
    body += b'\\x00\\x00'
    body += _sync_uleb_encode(int(net_tick))
    body += b'\\x00\\x00\\x00'
    body += _sync_uleb_encode(int(counter_ms))
    k = key_bytes[0]
    v80 = (k << 8 | k) & 65535
    flags = 4 if ack_order is not None else 0
    nr = _sync_layouts_from_mask(mask)[1]
    hdr = bytearray([msg_key & 255, 0])
    hdr += _sync_encode_header(nr, 0, MSG_PLAYER_STATE_SYNC, None, flags, len(body), k, v80)
    if ack_order is not None:
        a = (int(ack_order) & 65535 ^ v80) & 65535
        hdr += bytes([a & 255, a >> 8, k])
    packet = bytearray(hdr) + body
    packet[1] = _sync_crc7_buff(0, memoryview(packet)[2:]) & 127
    return bytes(packet)
"""
            exec(compile(_patch_2001_src, "br_engine_2001_patch.py", "exec"), br_engine.__dict__)
        except Exception:
            pass

        try:
            import guest_generator
            guest_generator.DATA_DIR = data_dir
            guest_generator.DEVICES_FILE = os.path.join(data_dir, "devices.json")
            guest_generator.ACCOUNTS_FILE = os.path.join(data_dir, "accounts.json")
            guest_generator.Config.ACCOUNTS_FILE = os.path.join(data_dir, "accounts.json")
        except Exception:
            pass

        # Forward BotState.log entries into Android LogStore and track squad matchmaking progress
        _squad_progress_ts = {}
        _uid_to_gid = {}
        _global_match_progress_ts = 0.0

        if hasattr(app, "bot_state"):
            _orig_bot_log = app.bot_state.log

            def _hooked_log(msg, level="info"):
                nonlocal _global_match_progress_ts
                _orig_bot_log(msg, level)
                if log_callback is not None:
                    _emit_log(log_callback, msg, level)
                try:
                    txt = str(msg or "")
                    if any(tag in txt for tag in ("[SEARCH]", "[MATCH FOUND]", "[SQUAD] Full team", "[TEAM]  In team", "Match Search Started")):
                        import time as _tlog
                        now_t = _tlog.time()
                        _global_match_progress_ts = now_t
                        matched_gid = False
                        for _gid_k in list(_squad_progress_ts.keys()):
                            if _gid_k in txt:
                                _squad_progress_ts[_gid_k] = now_t
                                matched_gid = True
                        if not matched_gid:
                            for _uid_k, _gid_v in list(_uid_to_gid.items()):
                                if _uid_k and _uid_k in txt:
                                    _squad_progress_ts[_gid_v] = now_t
                except Exception:
                    pass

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
                "match_idle_timeout": 18.0,    # Safe UDP idle completion for GLORY +1
                "match_search_timeout": 45.0,  # Full 45s BD matchmaking window (prevents 16s cycle aborts)
                "launch_delay": 1.0,           # 1s fast match-launch interval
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
                            cfg["match_idle_timeout"] = max(12.0, min(60.0, float(raw["match_idle_timeout"])))
                        if "match_search_timeout" in raw:
                            cfg["match_search_timeout"] = max(25.0, min(90.0, float(raw["match_search_timeout"])))
                        if "launch_delay" in raw:
                            cfg["launch_delay"] = max(0.25, min(15.0, float(raw["launch_delay"])))
            except Exception:
                pass
            return cfg

        def _apply_parallel_cfg(cfg):
            ld = max(0.25, min(15.0, float(cfg.get("launch_delay", 1.0))))
            is_fast = ld <= 1.2
            try:
                br_engine.MAX_CONCURRENT_MATCHES = int(cfg["max_concurrent_matches"])
                br_engine.MATCH_IDLE_TIMEOUT = float(cfg["match_idle_timeout"])
                br_engine.MATCH_SEARCH_TIMEOUT = max(25.0, float(cfg["match_search_timeout"]))
                br_engine.MATCH_WATCHDOG_CHECK = 6.0
                br_engine.MAX_SEARCH_ATTEMPTS = 999
                # Fast launch pacing without starving BD server matchmaking
                br_engine.TEAM_READY_DELAY = 0.20 if is_fast else 0.45
                br_engine.TEAM_CREATE_WAIT = 0.25 if is_fast else 0.45
                br_engine.TEAM_FINAL_WAIT = 0.08 if is_fast else 0.10
                br_engine.TEAM_INVITE_CYCLE_WAIT = 0.22 if is_fast else 0.35
                br_engine.TEAM_INVITE_MAX_TIME = 12.0
                br_engine.TEAM_PEER_WAIT_TIMEOUT = 10.0
                br_engine.START_MATCH_INTERVAL = ld
                br_engine.NEW_MATCH_DELAY = 0.05 if is_fast else 0.20
                br_engine.NON_MATCH_RECONNECT_DELAY = 0.20 if is_fast else 0.30
            except Exception:
                pass
            try:
                app.MATCH_IDLE_TIMEOUT = float(cfg["match_idle_timeout"])
                app.MATCH_SEARCH_TIMEOUT = max(25.0, float(cfg["match_search_timeout"]))
                app.TEAM_PEER_WAIT_TIMEOUT = 10.0
                app.TEAM_READY_DELAY = 0.20 if is_fast else 0.45
                app.TEAM_CREATE_WAIT = 0.25 if is_fast else 0.45
                app.START_MATCH_INTERVAL = ld
                app.NEW_MATCH_DELAY = 0.05 if is_fast else 0.20
            except Exception:
                pass

        _apply_parallel_cfg(_load_parallel_cfg())

        if hasattr(app, "bot_state") and hasattr(app.bot_state, "increment_match_started"):
            _orig_inc_started = app.bot_state.increment_match_started

            def _ftc_inc_match_started():
                nonlocal _global_match_progress_ts
                _global_match_progress_ts = _time.time()
                for _gid_k in list(_squad_progress_ts.keys()):
                    _squad_progress_ts[_gid_k] = _global_match_progress_ts
                return _orig_inc_started()

            app.bot_state.increment_match_started = _ftc_inc_match_started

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
                    ts["_ftc_search_at"] = 0.0
                    la = ts.get("last_accept")
                    if isinstance(la, dict):
                        la.clear()
                return await _orig_trig_restart(ts, reason)

            br_engine._trigger_squad_restart = _ftc_trigger_squad_restart

        async def _send_leader_team_create(gid, ts, peers, leader_uid):
            pinfo = peers.get(leader_uid) or {}
            w = pinfo.get("writer")
            ad = pinfo.get("data") or {}
            key = pinfo.get("key") or ad.get("aes_ak") or getattr(br_engine, "AES_KEY", None)
            iv = pinfo.get("iv") or ad.get("iv_i") or getattr(br_engine, "AES_IV", None)
            reg = str(ad.get("region") or "BD").upper()
            oid = ad.get("account_id") or leader_uid
            if not (w and not w.is_closing() and key and iv):
                return False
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
            return True

        async def _squad_self_heal_loop():
            nonlocal _global_match_progress_ts
            await asyncio.sleep(2.5)
            _worker_respawn_ts = {}
            _squad_idle_action_ts = {}
            _squad_idle_stage = {}
            while True:
                try:
                    now = _time.time()
                    if getattr(app.bot_state, "creating", False) or _parallel_launching:
                        await asyncio.sleep(1.0)
                        continue

                    states = getattr(br_engine, "_team_states", None)
                    if not isinstance(states, dict):
                        states = {}
                    team_bots = int(getattr(br_engine, "TEAM_BOTS", 4) or 4)
                    team_size = int(getattr(br_engine, "TEAM_SIZE", 4) or 4)
                    search_limit = max(48.0, float(getattr(br_engine, "MATCH_SEARCH_TIMEOUT", 45.0)) + 8.0)

                    # 1) Fast anti-stuck heal for active _team_states
                    for gid, ts in list(states.items()):
                        if not isinstance(ts, dict):
                            continue
                        peers = ts.get("peers") or {}
                        members = ts.get("members") or set()
                        leader_uid = ts.get("leader_uid")

                        if gid not in _squad_progress_ts:
                            _squad_progress_ts[gid] = now

                        if ts.get("searching"):
                            sat = float(ts.get("_ftc_search_at") or 0.0)
                            if sat <= 0.0:
                                ts["_ftc_search_at"] = now
                                ts["_ftc_nudged"] = False
                                _squad_progress_ts[gid] = now
                            elif (now - sat) >= 22.0 and not ts.get("_ftc_nudged") and len(members) >= team_size and leader_uid in peers and hasattr(br_engine, "start_match_team"):
                                # Gentle queue re-nudge without tearing down the 4/4 squad
                                ts["_ftc_nudged"] = True
                                try:
                                    lp = peers.get(leader_uid) or {}
                                    lw = lp.get("writer")
                                    lad = lp.get("data") or {}
                                    lkey = lp.get("key") or lad.get("aes_ak") or getattr(br_engine, "AES_KEY", None)
                                    liv = lp.get("iv") or lad.get("iv_i") or getattr(br_engine, "AES_IV", None)
                                    lreg = str(lad.get("region") or "BD").upper()
                                    loid = lad.get("account_id") or leader_uid
                                    if lw and not lw.is_closing() and lkey and liv:
                                        sm_pkt = br_engine.start_match_team(int(loid), lkey, liv, region=lreg)
                                        lw.write(sm_pkt)
                                        await lw.drain()
                                except Exception:
                                    pass
                            elif (now - sat) >= search_limit:
                                ts["searching"] = False
                                ts["_ftc_search_at"] = 0.0
                                ts["_ftc_nudged"] = False
                                ts["_ftc_form_at"] = now
                                la = ts.get("last_accept")
                                if isinstance(la, dict):
                                    la.clear()
                                if hasattr(app, "bot_state"):
                                    app.bot_state.log(
                                        f"[SQUAD-FIX] [{gid}] Search stalled > {int(search_limit)}s -> rebuilding team & restarting queue",
                                        "warning",
                                    )
                                if hasattr(br_engine, "_trigger_squad_restart"):
                                    await br_engine._trigger_squad_restart(ts, "Stuck search timeout -> fresh team")
                            continue
                        else:
                            ts["_ftc_search_at"] = 0.0
                            ts["_ftc_nudged"] = False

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
                                if await _send_leader_team_create(gid, ts, peers, leader_uid):
                                    if hasattr(app, "bot_state"):
                                        app.bot_state.log(
                                            f"[SQUAD-FIX] [{gid}] Leader {leader_uid} missing team_code -> refreshed & re-created {team_size}/{team_size} squad",
                                            "info",
                                        )
                            except Exception:
                                pass
                        elif ((len(members) <= 1 and age >= 4.8) or age >= 8.5) and stage < 2:
                            ts["_ftc_heal_stage"] = 2
                            ts["_ftc_form_at"] = now
                            if hasattr(app, "bot_state"):
                                app.bot_state.log(
                                    f"[SQUAD-FIX] [{gid}] Stuck at {len(members)}/{team_size} -> fast squad rebuild",
                                    "warning",
                                )
                            if hasattr(br_engine, "_trigger_squad_restart"):
                                await br_engine._trigger_squad_restart(
                                    ts,
                                    f"Incomplete squad stuck ({len(members)}/{team_size}) -> fast rebuild",
                                )

                    # 2) Post-match continuity & dropped-worker recovery across all active team files
                    teams_list = []
                    try:
                        teams_list = app.load_all_team_files()
                    except Exception:
                        teams_list = []

                    bs = getattr(app, "bot_state", None)
                    for t in teams_list:
                        reg = str(t.get("region") or "BD").upper()
                        clan = str(t.get("clan_id") or "")
                        gid = str(t.get("group_id") or clan or "default")
                        accs = t.get("accounts") or []
                        if not accs:
                            continue

                        ts = states.get(gid) if isinstance(states.get(gid), dict) else None
                        peers = (ts.get("peers") or {}) if ts else {}

                        active_accs = []
                        squad_live_matches = 0
                        for a in accs:
                            u = str(a.get("uid") or "")
                            aid = str(a.get("account_id") or "")
                            resolved = bs._resolve_uid(u or aid) if bs else (aid or u)
                            for _id_k in (u, aid, resolved):
                                if _id_k:
                                    _uid_to_gid[_id_k] = gid
                            if bs and (bs.is_paused(u) or (aid and bs.is_paused(aid)) or (resolved and bs.is_paused(resolved))):
                                continue
                            active_accs.append((a, u, aid, resolved))
                            if bs:
                                live_rec = bs.get_account(resolved) or bs.get_account(u) or bs.get_account(aid)
                                squad_live_matches += int(live_rec.get("active_matches", 0) or 0)

                        if not active_accs:
                            continue

                        # Revive any individual bot worker that died/disconnected (keeps squad 4/4 without killing other bots' live UDP matches)
                        for a, u, aid, resolved in active_accs:
                            pwd = str(a.get("password") or "")
                            if not (u and pwd and bs):
                                continue
                            task = (
                                bs.account_workers.get(u)
                                or bs.account_workers.get(aid)
                                or bs.account_workers.get(resolved)
                            )
                            in_peers = (u in peers) or (aid in peers) or (resolved in peers)
                            last_respawn = float(_worker_respawn_ts.get(u, 0.0))
                            if (task is None or task.done()) and not in_peers and (now - last_respawn) >= 8.0:
                                _worker_respawn_ts[u] = now
                                try:
                                    new_task = asyncio.create_task(
                                        br_engine.account_loop_guest(
                                            u, pwd, region_override=reg, clan_override=clan, group_id=gid
                                        )
                                    )
                                    bs.account_workers[u] = new_task
                                    bs.update_status(resolved, "CONNECTING", 0)
                                    bs.log(
                                        f"[SQUAD-FIX] [{gid}] Reconnected dropped bot {u} to restore {len(active_accs)}/{team_size} squad",
                                        "info",
                                    )
                                except Exception:
                                    pass

                        # Do NOT cancel/rebuild squad while it is actively searching in Free Fire's queue
                        if ts and ts.get("searching"):
                            _squad_idle_stage[gid] = 0
                            _squad_progress_ts[gid] = now
                            continue

                        # Check if squad stopped starting new matches after completion
                        last_prog = max(
                            float(_squad_progress_ts.get(gid, 0.0)),
                            float(t.get("created_at") or 0.0),
                        )
                        if _global_match_progress_ts > last_prog and len(teams_list) == 1:
                            last_prog = _global_match_progress_ts
                        if last_prog <= 0.0:
                            _squad_progress_ts[gid] = now
                            continue

                        idle_age = now - last_prog
                        last_act = float(_squad_idle_action_ts.get(gid, 0.0))
                        act_stage = int(_squad_idle_stage.get(gid, 0))

                        if idle_age < 10.0:
                            _squad_idle_stage[gid] = 0
                            continue

                        # Stage A (>= 12s no new search/match): softly clear stuck flags & recreate team on leader TCP
                        if idle_age >= 12.0 and act_stage < 1 and (now - last_act) >= 10.0 and ts and peers:
                            _squad_idle_stage[gid] = 1
                            _squad_idle_action_ts[gid] = now
                            leader_uid = ts.get("leader_uid")
                            if leader_uid and leader_uid in peers:
                                try:
                                    ts["searching"] = False
                                    ts["_ftc_search_at"] = 0.0
                                    ts["_ftc_form_at"] = now
                                    ts["_ftc_heal_stage"] = 0
                                    ts["team_code"] = None
                                    if isinstance(ts.get("members"), set):
                                        ts["members"].clear()
                                    await _send_leader_team_create(gid, ts, peers, leader_uid)
                                    if bs:
                                        bs.log(
                                            f"[SQUAD-FIX] [{gid}] Post-match idle {int(idle_age)}s -> triggered fresh team create & next match search",
                                            "info",
                                        )
                                except Exception:
                                    pass
                        # Stage B (>= 18s still no new search/match): full lobby reset via _trigger_squad_restart
                        elif idle_age >= 18.0 and act_stage < 2 and (now - last_act) >= 8.0 and ts and hasattr(br_engine, "_trigger_squad_restart"):
                            _squad_idle_stage[gid] = 2
                            _squad_idle_action_ts[gid] = now
                            try:
                                ts["searching"] = False
                                ts["_ftc_search_at"] = 0.0
                                if bs:
                                    bs.log(
                                        f"[SQUAD-FIX] [{gid}] No new match started after completion -> rebuilding squad lobby",
                                        "warning",
                                    )
                                await br_engine._trigger_squad_restart(ts, "Post-match stall -> rebuild lobby & search")
                            except Exception:
                                pass
                        # Stage C (>= 28s & 0 active live matches left on this squad): respawn all 4 squad workers cleanly
                        elif idle_age >= 28.0 and squad_live_matches == 0 and (now - last_act) >= 15.0 and hasattr(app, "_restart_team_accounts"):
                            _squad_idle_stage[gid] = 0
                            _squad_idle_action_ts[gid] = now
                            _squad_progress_ts[gid] = now
                            try:
                                if bs:
                                    bs.log(
                                        f"[SQUAD-FIX] [{gid}] Squad idle (0 live) for {int(idle_age)}s -> restarting {len(active_accs)} workers for new matches",
                                        "warning",
                                    )
                                app._restart_team_accounts(t)
                            except Exception:
                                pass
                except Exception:
                    pass
                await asyncio.sleep(1.0)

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
                    cfg["match_idle_timeout"] = max(12.0, min(60.0, float(body["match_idle_timeout"])))
                if "match_search_timeout" in body:
                    cfg["match_search_timeout"] = max(25.0, min(90.0, float(body["match_search_timeout"])))
                if "launch_delay" in body:
                    cfg["launch_delay"] = max(0.25, min(15.0, float(body["launch_delay"])))
                try:
                    with open(parallel_cfg_file, "w", encoding="utf-8") as _f:
                        _json.dump(cfg, _f, indent=2)
                except Exception:
                    pass
                _apply_parallel_cfg(cfg)
                if hasattr(app, "bot_state"):
                    mode_txt = "UNLIMITED" if cfg["max_concurrent_matches"] == 0 else str(cfg["max_concurrent_matches"])
                    app.bot_state.log(
                        f"[PARALLEL] Speed: {mode_txt} | Launch {cfg['launch_delay']}s | Idle {cfg['match_idle_timeout']}s | Search {cfg['match_search_timeout']}s",
                        "success",
                    )
                return aiohttp.web.json_response({"ok": True, **cfg})

            cfg = _load_parallel_cfg()
            return aiohttp.web.json_response({
                "ok": True,
                "max_concurrent_matches": int(getattr(br_engine, "MAX_CONCURRENT_MATCHES", cfg["max_concurrent_matches"])),
                "match_idle_timeout": float(getattr(br_engine, "MATCH_IDLE_TIMEOUT", cfg["match_idle_timeout"])),
                "match_search_timeout": float(getattr(br_engine, "MATCH_SEARCH_TIMEOUT", cfg["match_search_timeout"])),
                "launch_delay": float(cfg.get("launch_delay", 1.0)),
            })

        # ==================== MATCH COUNTERS & PER-BOT LIVE TRACKING ====================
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
                    nonlocal _global_match_progress_ts
                    res = _orig_upd_status(uid, status, matches=matches)
                    key = _bs._resolve_uid(uid)
                    st_u = str(status or "").upper()
                    if any(tok in st_u for tok in ("SEARCHING", "IN_MATCH", "IN_TEAM")):
                        now_u = _time.time()
                        _global_match_progress_ts = now_u
                        for _lookup in (str(uid or ""), str(key or "")):
                            if _lookup and _lookup in _uid_to_gid:
                                _squad_progress_ts[_uid_to_gid[_lookup]] = now_u
                    if key in _bs.accounts:
                        if matches is not None:
                            _bs.accounts[key]["active_matches"] = max(0, int(matches))
                        elif st_u in ("OFFLINE", "PAUSED", "ERROR", "IDLE", "CONNECTING"):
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
                            if st_u in ("OFFLINE", "PAUSED", "ERROR", "IDLE", "CONNECTING"):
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
                                if st_u in ("OFFLINE", "PAUSED", "ERROR", "IDLE", "CONNECTING"):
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
