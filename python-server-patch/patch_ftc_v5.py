#!/usr/bin/env python3
"""
FTC GLORY V5 — Automatic Patcher for Python Backend
Run this script inside your extracted server folder:
    python3 patch_ftc_v5.py

Applies:
1. Removes login page requirement (serves dashboard directly at /).
2. Sets credit limit to 10,000,000,000 (10B) for all users & new accounts.
3. Rebrands guest account generation & prefixes to FTC (FTC_...).
4. Injects the FTC floating log overlay & Android APK bridge into dashboard.html.
"""
import json
import os
import re

LIMIT = 10000000000

def patch_users():
    if not os.path.exists("users.json"):
        return
    with open("users.json", "r", encoding="utf-8") as f:
        users = json.load(f)
    for k, v in users.items():
        if isinstance(v, dict):
            v["credits"] = max(int(v.get("credits", 0) or 0), LIMIT)
    users["ftc_vip"] = {
        "password": "",
        "is_admin": True,
        "credits": LIMIT,
        "guilds": users.get("jxe", {}).get("guilds", []),
        "created": 1796656541.0,
    }
    with open("users.json", "w", encoding="utf-8") as f:
        json.dump(users, f, indent=2)
    print("[OK] Patched users.json -> 10,000,000,000 credits (ftc_vip)")

def patch_guest_generator():
    if not os.path.exists("guest_generator.py"):
        return
    with open("guest_generator.py", "r", encoding="utf-8") as f:
        src = f.read()
    src = re.sub(r'BRAND\s*=\s*["\']JXE["\']', 'BRAND = "FTC"', src)
    src = re.sub(r'PASSWORD_PREFIX\s*=\s*["\']JXE["\']', 'PASSWORD_PREFIX = "FTC"', src)
    src = re.sub(r'NICK_PREFIX\s*=\s*["\']JXE["\']', 'NICK_PREFIX = "FTC"', src)
    src = src.replace('"JXE"', '"FTC"').replace("'JXE'", "'FTC'")
    with open("guest_generator.py", "w", encoding="utf-8") as f:
        f.write(src)
    print("[OK] Patched guest_generator.py -> FTC guest naming & passwords")

def patch_app():
    if not os.path.exists("app.py"):
        return
    with open("app.py", "r", encoding="utf-8") as f:
        src = f.read()

    old_cur = '''def _current_user(request):
    token = request.cookies.get("session")
    if not token or token not in _sessions:
        return None
    return _sessions[token]'''
    new_cur = '''def _current_user(request):
    token = request.cookies.get("session")
    if token and token in _sessions:
        return _sessions[token]
    return {"username": "ftc_vip", "is_admin": True}'''
    if old_cur in src:
        src = src.replace(old_cur, new_cur)

    src = src.replace('app.router.add_get("/", serve_login)', 'app.router.add_get("/", serve_dashboard)')
    src = src.replace('app.router.add_get("/login", serve_login)', 'app.router.add_get("/login", serve_dashboard)')
    src = src.replace('"credits": 20,', f'"credits": {LIMIT},')
    src = src.replace('"credits": user_rec.get("credits", 0),', f'"credits": max(int(user_rec.get("credits", {LIMIT}) or {LIMIT}), {LIMIT}),')
    src = src.replace('"JXE"', '"FTC"').replace("'JXE'", "'FTC'")

    with open("app.py", "w", encoding="utf-8") as f:
        f.write(src)
    print("[OK] Patched app.py -> Login removed, direct dashboard, 10B limit, FTC prefix")

def patch_dashboard():
    dash_path = os.path.join("templates", "dashboard.html")
    if not os.path.exists(dash_path):
        return
    with open(dash_path, "r", encoding="utf-8") as f:
        html = f.read()

    html = re.sub(r'if\(!d\.ok\)\{\s*location\.href\s*=\s*"/";\s*return;\s*\}', '', html)

    overlay_snippet = '''
<div id="ftc-overlay-fab" style="position:fixed;right:16px;bottom:86px;z-index:9990;display:flex;gap:8px;">
  <button onclick="toggleFtcOverlay()" style="padding:10px 14px;border-radius:12px;border:1px solid #d4b86a;background:#141510;color:#d4b86a;font-weight:800;font-size:12px;cursor:pointer;box-shadow:0 8px 24px rgba(0,0,0,.6);">Overlay Logs</button>
</div>
<div id="ftc-overlay-hud" style="display:none;position:fixed;right:16px;bottom:136px;width:320px;max-width:calc(100vw - 32px);z-index:9991;background:rgba(11,12,9,0.95);border:1px solid rgba(212,184,106,0.45);border-radius:14px;padding:12px;box-shadow:0 20px 50px rgba(0,0,0,.8);">
  <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:8px;">
    <b style="color:#d4b86a;font-size:12px;">FTC LIVE OVERLAY LOGS</b>
    <button onclick="toggleFtcOverlay()" style="background:#262820;color:#fff;border:0;border-radius:6px;padding:4px 8px;font-size:11px;cursor:pointer;">Close</button>
  </div>
  <div id="ftc-overlay-logs" style="height:180px;overflow:auto;font:11px/1.4 monospace;color:#cbd2c4;background:#070806;padding:8px;border-radius:8px;"></div>
</div>
<script>
window._ftcOvOpen = false;
function toggleFtcOverlay(){
  window._ftcOvOpen = !window._ftcOvOpen;
  if(window.FtcAndroidBridge && window.FtcAndroidBridge.isAndroidApk()){
    if(window._ftcOvOpen) window.FtcAndroidBridge.startOverlay(location.origin);
    else window.FtcAndroidBridge.stopOverlay();
  }
  document.getElementById("ftc-overlay-hud").style.display = window._ftcOvOpen ? "block" : "none";
  if(window._ftcOvOpen) refreshOverlayLogs();
}
async function refreshOverlayLogs(){
  if(!window._ftcOvOpen) return;
  try{
    const r = await fetch("/api/stats");
    const d = await r.json();
    const box = document.getElementById("ftc-overlay-logs");
    if(box && Array.isArray(d.logs)){
      box.innerHTML = d.logs.slice(-30).map(l => "<div>[" + (l.time||"") + "] " + (l.message||"") + "</div>").join("");
      box.scrollTop = box.scrollHeight;
    }
  }catch(e){}
}
setInterval(refreshOverlayLogs, 2000);
</script>
</body>'''
    if "ftc-overlay-hud" not in html and "</body>" in html:
        html = html.replace("</body>", overlay_snippet)

    with open(dash_path, "w", encoding="utf-8") as f:
        f.write(html)
    print("[OK] Patched templates/dashboard.html -> FTC Floating Overlay Logs added")

if __name__ == "__main__":
    patch_users()
    patch_guest_generator()
    patch_app()
    patch_dashboard()
    print("Done! Start your server with: python3 app.py")
