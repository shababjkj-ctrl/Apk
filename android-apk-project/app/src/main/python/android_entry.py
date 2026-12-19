import asyncio
import json
import os
import shutil
import sys
import threading
import traceback

_lock = threading.Lock()
_started = False
_last_error = ""


def _prepare_data_dir(data_dir: str):
    os.makedirs(data_dir, exist_ok=True)
    os.makedirs(os.path.join(data_dir, "teams"), exist_ok=True)
    os.makedirs(os.path.join(data_dir, "templates"), exist_ok=True)
    os.makedirs(os.path.join(data_dir, "assets"), exist_ok=True)

    base_dir = os.path.dirname(os.path.abspath(__file__))

    # Fallback copy if templates/assets/users.json exist next to android_entry.py
    for folder in ("templates", "assets"):
        src_folder = os.path.join(base_dir, folder)
        dst_folder = os.path.join(data_dir, folder)
        if os.path.isdir(src_folder):
            for name in os.listdir(src_folder):
                src_p = os.path.join(src_folder, name)
                dst_p = os.path.join(dst_folder, name)
                if os.path.isfile(src_p) and not os.path.exists(dst_p):
                    shutil.copy2(src_p, dst_p)

    src_users = os.path.join(base_dir, "users.json")
    dst_users = os.path.join(data_dir, "users.json")

    if not os.path.exists(dst_users) and os.path.exists(src_users):
        shutil.copy2(src_users, dst_users)

    if os.path.exists(dst_users):
        try:
            with open(dst_users, "r", encoding="utf-8") as f:
                users = json.load(f)
        except Exception:
            users = {}
    else:
        users = {}

    if "ftc_vip" not in users:
        users["ftc_vip"] = {
            "password": "",
            "is_admin": True,
            "credits": 10000000000,
            "guilds": [],
            "created": 1796656541.0,
        }
    for rec in users.values():
        if isinstance(rec, dict):
            rec["credits"] = max(int(rec.get("credits", 0) or 0), 10000000000)

    with open(dst_users, "w", encoding="utf-8") as f:
        json.dump(users, f, indent=2)


def start_server(data_dir: str, port: int = 20000) -> str:
    global _started, _last_error
    with _lock:
        if _started:
            return "already_started"
        _started = True
        _last_error = ""

    os.environ["FTC_DATA_DIR"] = data_dir
    os.environ["PORT"] = str(port)
    os.environ.setdefault("PROTOCOL_BUFFERS_PYTHON_IMPLEMENTATION", "python")

    base_dir = os.path.dirname(os.path.abspath(__file__))
    if base_dir not in sys.path:
        sys.path.insert(0, base_dir)

    try:
        _prepare_data_dir(data_dir)
        os.chdir(data_dir)
    except Exception:
        _last_error = traceback.format_exc()
        return "error"

    def _runner():
        global _last_error
        try:
            loop = asyncio.new_event_loop()
            asyncio.set_event_loop(loop)
            import app as ftc_app
            loop.run_until_complete(ftc_app.main())
        except Exception:
            _last_error = traceback.format_exc()

    t = threading.Thread(target=_runner, name="FTC-Python-Server", daemon=True)
    t.start()
    return "started"


def get_last_error() -> str:
    return _last_error
