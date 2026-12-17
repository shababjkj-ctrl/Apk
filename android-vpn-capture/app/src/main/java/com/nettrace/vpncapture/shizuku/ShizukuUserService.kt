package com.nettrace.vpncapture.shizuku

import android.os.Process
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

class ShizukuUserService : IShizukuShellService.Stub() {

    override fun getUid(): Int = Process.myUid()

    override fun runScript(script: String?, timeoutMs: Long): String {
        if (script.isNullOrBlank()) {
            return formatResult(0, ByteArray(0), ByteArray(0))
        }
        var proc: java.lang.Process? = null
        return try {
            proc = ProcessBuilder("sh").start()
            val outBuf = ByteArrayOutputStream()
            val errBuf = ByteArrayOutputStream()

            val tOut = drainAsync(proc.inputStream, outBuf)
            val tErr = drainAsync(proc.errorStream, errBuf)

            proc.outputStream.bufferedWriter(Charsets.UTF_8).use { w ->
                w.write(script)
                w.newLine()
                w.write("exit")
                w.newLine()
                w.flush()
            }

            val safeTimeout = timeoutMs.coerceIn(1000L, 60_000L)
            val finished = proc.waitFor(safeTimeout, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                tOut.join(300)
                tErr.join(300)
                return formatResult(
                    -1,
                    outBuf.toByteArray(),
                    "Shizuku script timed out after ${safeTimeout}ms".toByteArray(Charsets.UTF_8)
                )
            }

            tOut.join(500)
            tErr.join(500)
            formatResult(proc.exitValue(), outBuf.toByteArray(), errBuf.toByteArray())
        } catch (t: Throwable) {
            try {
                proc?.destroyForcibly()
            } catch (_: Throwable) {
            }
            formatResult(
                -1,
                ByteArray(0),
                (t.message ?: t.javaClass.simpleName).toByteArray(Charsets.UTF_8)
            )
        }
    }

    override fun destroy() {
        Thread {
            try {
                Thread.sleep(80L)
            } catch (_: Throwable) {
            }
            exitProcess(0)
        }.start()
    }

    private fun drainAsync(stream: InputStream, sink: ByteArrayOutputStream): Thread {
        return Thread({
            val buf = ByteArray(4096)
            try {
                while (true) {
                    val n = stream.read(buf)
                    if (n <= 0) break
                    sink.write(buf, 0, n)
                }
            } catch (_: Throwable) {
            }
        }, "ShizukuDrain").apply {
            isDaemon = true
            start()
        }
    }

    private fun formatResult(exitCode: Int, stdout: ByteArray, stderr: ByteArray): String {
        val outB64 = Base64.encodeToString(stdout, Base64.NO_WRAP)
        val errB64 = Base64.encodeToString(stderr, Base64.NO_WRAP)
        return "EXIT=$exitCode\nSTDOUT=$outB64\nSTDERR=$errB64"
    }
}
