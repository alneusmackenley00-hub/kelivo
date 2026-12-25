package com.psyche.kelivo.neck.workspace

import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import dev.rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit
import org.json.JSONObject

object ShizukuBridge {
    private const val REQUEST_CODE = 9002
    private var permissionCallback: ((Boolean) -> Unit)? = null

    fun isInstalled(): Boolean = try {
        Shizuku.pingBinder(); true
    } catch (_: Exception) {
        false
    }

    fun isRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Exception) {
        false
    }

    fun isGranted(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) {
        false
    }

    fun requestPermission(callback: (Boolean) -> Unit) {
        permissionCallback = callback
        Shizuku.addRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE) {
                permissionCallback?.invoke(grantResult == PackageManager.PERMISSION_GRANTED)
                permissionCallback = null
            }
        }, null
        Shizuku.requestPermission(REQUEST_CODE)
    }

    fun shell(command: String, timeoutMs: Long): String {
        val out = JSONObject()
        try {
            if (!isRunning()) { out.put("ok", false).put("error", "shizuku_not_running"); return out.toString() }
            if (!isGranted()) { out.put("ok", false).put("error", "permission_not_granted"); return out.toString() }
            val method: Method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                arrayOf<String>()::class.java,
                arrayOf<String>()::class.java,
                String::class.java,
            ).apply { isAccessible = true }
            val proc = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val t1 = Thread {
                try { proc.inputStream.use { s -> BufferedReader(InputStreamReader(s)).use { r -> stdout.append(r.readText()) } } }
                catch (_: Exception) {}
            }
            val t2 = Thread {
                try { proc.errorStream.use { s -> BufferedReader(InputStreamReader(s)).use { r -> stderr.append(r.readText()) } } }
                catch (_: Exception) {}
            }
            t1.start(); t2.start()
            var finished = false
            try {
                finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {}
            if (!finished) {
                try { proc.destroy() } catch (_: Exception) {}
            }
            try { t1.join(5000) } catch (_: Exception) {}
            try { t2.join(5000) } catch (_: Exception) {}
            val code = try { proc.exitValue() } catch (_: Exception) { -1 }
            val cap = 120000
            val outStr = stdout.toString().let { if (it.length > cap) it.substring(0, cap) + "\n...[truncated]" else it }
            val errStr = stderr.toString().let { if (it.length > cap) it.substring(0, cap) + "\n...[truncated]" else it }
            out.put("ok", true).put("code", code).put("out", outStr).put("err", errStr)
        } catch (e: Exception) {
            out.put("ok", false).put("error", e.toString())
        }
        return out.toString()
    }
}