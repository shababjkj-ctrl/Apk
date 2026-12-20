package com.nettrace.vpncapture.shizuku;

interface IShizukuShellService {
    void destroy() = 16777114;
    String runScript(String script, long timeoutMs) = 1;
    int getUid() = 2;
}
