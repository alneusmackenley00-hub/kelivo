package com.psyche.kelivo.neck.workspace

import android.content.Context
import android.content.pm.PackageManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * Shizuku (ADB shell) bridge implemented with pure reflection so the app does
 * not need a compile-time dependency on the Shizuku library.
 */
object ShizukuBridge {
    private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    private const val REQUEST_CODE = 9002

    private val shizukuClass: Class<*>? by lazy {
        try {
            Class.forName("rikka.shizuku.Shizuku")
        } catch (_: Throwable) {
            null
        }
    }

    private fun call(name: String, vararg types: Class<*>): Method? {
        val cls = shizukuClass ?: return null
        return try {
            cls.getDeclaredMethod(name, *types).apply { isAccessible = true }
        } catch (_: Throwable) {
            null
        }
    }

    fun isInstalled(context: Context?): Boolean {
        if (shizukuClass == null) return false
        if (context == null) return true
        return try {
            context.packageManager.getPackageInfo(SHIZUKU_PKG, 0) != null ||
                context.packageManager.getPackageInfo("moe.shizuku.manager", 0) != null
        } catch (_: Throwable) {
            false
        }
    }

    fun isRunning(): Boolean {
        val m = call("pingBinder") ?: return false
        return try {
            m.invoke(null) as? Boolean ?: false
        } catch (_: Throwable) {
            false
        }
    }

    fun isGranted(): Boolean {
        val m = call("checkSelfPermission") ?: return false
        return try {
            (m.invoke(null) as? Int) == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    /** Requests the Shizuku permission and polls for the result (max ~20s). */
    fun requestPermission(blocking: Boolean = true): Boolean {
        if (!isRunning()) return false
        if (isGranted()) return true
        val m = call("requestPermission", Int::class.javaPrimitiveType!!) ?: return false
        try {
            m.invoke(null, REQUEST_CODE)
        } catch (_: Throwable) {
            return false
        }
        if (!blocking) return false
        repeat(40) {
            Thread.sleep(500)
            if (isGranted()) return true
        }
        return false
    }

    private fun newProcess(command: String): Process? {
        val cmd = arrayOf("sh", "-c", command)
        val candidates = listOf(
            arrayOf<Class<*>>(Array<String>::class.java, Array<String>::class.java, String::class.java),
            arrayOf<Class<*>>(Array<String>::class.java, Array<String>::class.java),
        )
        val names = listOf("newProcess", "newProcess", "newProcess")
        val cls = shizukuClass ?: return null
        for ((idx, types) in candidates.withIndex()) {
            try {
                val m = cls.getDeclaredMethod(names[idx], *types)
                m.isAccessible = true
                val proc = if (idx == 0) {
                    m.invoke(null, cmd, null, null)
                } else {
                    m.invoke(null, cmd, null)
                }
                return proc as? Process
            } catch (_: Throwable) {
            }
        }
        // Last resort: bind the user service and call exec.
        return try {
            val m = cls.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
                Array<String>::class.java,
                Array<IntArray>::class.java,
            )
            m.isAccessible = true
            m.invoke(null, cmd, null, null, null, null) as? Process
        } catch (_: Throwable) {
            null
        }
    }

    fun shell(command: String, timeoutMs: Long): String {
        val out = JSONObject()
        try {
            if (!isRunning()) {
                return out.put("ok", false).put("error", "shizuku_not_running").toString()
            }
            if (!isGranted()) {
                return out.put("ok", false).put("error", "permission_not_granted").toString()
            }
            val proc = newProcess(command)
                ?: return out.put("ok", false).put("error", "new_process_unavailable").toString()

            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val t1 = Thread {
                try {
                    proc.inputStream.use { s ->
                        BufferedReader(InputStreamReader(s)).use { r -> stdout.append(r.readText()) }
                    }
                } catch (_: Throwable) {
                }
            }
            val t2 = Thread {
                try {
                    proc.errorStream.use { s ->
                        BufferedReader(InputStreamReader(s)).use { r -> stderr.append(r.readText()) }
                    }
                } catch (_: Throwable) {
                }
            }
            t1.start()
            t2.start()
            val finished = try {
                proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
                false
            }
            if (!finished) {
                try {
                    proc.destroy()
                } catch (_: Throwable) {
                }
            }
            try {
                t1.join(5000)
            } catch (_: Throwable) {
            }
            try {
                t2.join(5000)
            } catch (_: Throwable) {
            }
            val code = try {
                proc.exitValue()
            } catch (_: Throwable) {
                -1
            }
            val cap = 120000
            val o = stdout.toString().let { if (it.length > cap) it.substring(0, cap) + "\n...[truncated]" else it }
            val e = stderr.toString().let { if (it.length > cap) it.substring(0, cap) + "\n...[truncated]" else it }
            out.put("ok", true).put("code", code).put("out", o).put("err", e)
        } catch (t: Throwable) {
            out.put("ok", false).put("error", t.toString())
        }
        return out.toString()
    }
}
