package com.example.chat.infra.security

import android.content.Context
import java.io.File

/**
 * 高风险环境检测工具
 *
 * 检测：
 * - Frida
 * - Xposed/LSPosed
 * - Root
 * - 调试器
 *
 * 注意：检测结果仅用于风险提示，不阻止用户使用
 */
object HookDetector {

    private const val TAG = "HookDetector"

    /**
     * 检测是否为高风险环境
     */
    fun isHighRiskEnvironment(context: Context): Boolean {
        return detectFrida() || detectXposed() || detectLSPosed() || isDebuggable()
    }

    /**
     * 获取风险详情
     */
    fun getRiskDetails(context: Context): List<String> {
        val risks = mutableListOf<String>()

        if (detectFrida()) {
            risks.add("检测到 Frida 注入")
        }
        if (detectXposed()) {
            risks.add("检测到 Xposed 框架")
        }
        if (detectLSPosed()) {
            risks.add("检测到 LSPosed 框架")
        }
        if (detectMagisk()) {
            risks.add("检测到 Magisk")
        }
        if (isDebuggable()) {
            risks.add("应用处于可调试状态")
        }
        if (isRooted()) {
            risks.add("检测到 Root 权限")
        }

        return risks
    }

    // ==================== Frida 检测 ====================

    /**
     * 检测 Frida
     */
    fun detectFrida(): Boolean {
        return checkFridaPorts() || checkFridaMaps() || checkFridaThreads() || checkFridaFiles()
    }

    private fun checkFridaPorts(): Boolean {
        val fridaPorts = listOf(27042, 27043, 27044)
        return try {
            val tcpFile = File("/proc/net/tcp")
            if (!tcpFile.exists()) return false
            val content = tcpFile.readText()
            fridaPorts.any { port ->
                // 端口号的十六进制表示
                content.contains(port.toString(16), ignoreCase = true)
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun checkFridaMaps(): Boolean {
        return try {
            val mapsFile = File("/proc/self/maps")
            if (!mapsFile.exists()) return false
            val content = mapsFile.readText()
            content.contains("frida", ignoreCase = true) ||
                    content.contains("gum-js-loop", ignoreCase = true) ||
                    content.contains("gmain", ignoreCase = true) ||
                    content.contains("linjector", ignoreCase = true)
        } catch (e: Exception) {
            false
        }
    }

    private fun checkFridaThreads(): Boolean {
        return try {
            val taskDir = File("/proc/self/task")
            if (!taskDir.exists()) return false
            taskDir.listFiles()?.any { taskFolder ->
                try {
                    val commFile = File(taskFolder, "comm")
                    if (commFile.exists()) {
                        val comm = commFile.readText()
                        comm.contains("gum-js-loop") || comm.contains("gmain")
                    } else {
                        false
                    }
                } catch (e: Exception) {
                    false
                }
            } ?: false
        } catch (e: Exception) {
            false
        }
    }

    private fun checkFridaFiles(): Boolean {
        val fridaFiles = listOf(
            "/data/local/tmp/frida-server",
            "/data/local/tmp/frida-server-64",
            "/data/local/tmp/frida-server-32",
            "/data/local/tmp/frida",
            "/data/local/tmp/re.frida.server"
        )
        return fridaFiles.any { File(it).exists() }
    }

    // ==================== Xposed 检测 ====================

    /**
     * 检测 Xposed
     */
    fun detectXposed(): Boolean {
        return checkXposedClass() || checkXposedFiles() || checkXposedStack()
    }

    private fun checkXposedClass(): Boolean {
        return try {
            Class.forName("de.robv.android.xposed.XposedBridge")
            true
        } catch (e: ClassNotFoundException) {
            false
        }
    }

    private fun checkXposedFiles(): Boolean {
        val xposedFiles = listOf(
            "/system/framework/XposedBridge.jar",
            "/system/framework/xposed.jar",
            "/system/lib/libxposed.so",
            "/system/lib64/libxposed.so",
            "/system/app/XposedInstaller",
            "/data/data/de.robv.android.xposed.installer"
        )
        return xposedFiles.any { File(it).exists() }
    }

    private fun checkXposedStack(): Boolean {
        return try {
            throw Exception("Xposed check")
        } catch (e: Exception) {
            e.stackTrace.any { element ->
                element.className.contains("xposed", ignoreCase = true)
            }
        }
    }

    // ==================== LSPosed 检测 ====================

    /**
     * 检测 LSPosed
     */
    fun detectLSPosed(): Boolean {
        return checkLSPosedClass() || checkLSPosedFiles()
    }

    private fun checkLSPosedClass(): Boolean {
        return try {
            Class.forName("org.lsposed.lspd.core.Main")
            true
        } catch (e: ClassNotFoundException) {
            false
        }
    }

    private fun checkLSPosedFiles(): Boolean {
        val lsposedFiles = listOf(
            "/data/adb/lspd",
            "/data/adb/lspd_config",
            "/system/framework/lspd.jar"
        )
        return lsposedFiles.any { File(it).exists() }
    }

    // ==================== Magisk 检测 ====================

    /**
     * 检测 Magisk
     */
    fun detectMagisk(): Boolean {
        return checkMagiskFiles() || checkMagiskPaths()
    }

    private fun checkMagiskFiles(): Boolean {
        val magiskFiles = listOf(
            "/sbin/magisk",
            "/data/adb/magisk",
            "/data/adb/magisk.db",
            "/data/adb/ksu"
        )
        return magiskFiles.any { File(it).exists() }
    }

    private fun checkMagiskPaths(): Boolean {
        return try {
            val path = System.getenv("PATH") ?: ""
            path.contains("magisk", ignoreCase = true)
        } catch (e: Exception) {
            false
        }
    }

    // ==================== Root 检测 ====================

    /**
     * 检测 Root
     */
    fun isRooted(): Boolean {
        return checkRootPaths() || checkSuBinary() || checkRootApps()
    }

    private fun checkRootPaths(): Boolean {
        val rootPaths = listOf(
            "/system/app/Superuser.apk",
            "/sbin/su",
            "/system/bin/su",
            "/system/xbin/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/system/sd/xbin/su",
            "/system/bin/failsafe/su",
            "/data/local/su",
            "/su/bin/su",
            "/su/bin",
            "/magisk/.core/bin/su"
        )
        return rootPaths.any { File(it).exists() }
    }

    private fun checkSuBinary(): Boolean {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("which", "su"))
            val result = process.inputStream.bufferedReader().readText()
            result.isNotEmpty()
        } catch (e: Exception) {
            false
        }
    }

    private fun checkRootApps(): Boolean {
        val rootApps = listOf(
            "com.koushikdutta.superuser",
            "eu.chainfire.supersu",
            "com.noshufou.android.su",
            "com.thirdparty.superuser",
            "com.yellowes.su",
            "com.topjohnwu.magisk",
            "me.phh.superuser"
        )
        return rootApps.any { packageName ->
            try {
                // 这里需要 Context，暂时返回 false
                false
            } catch (e: Exception) {
                false
            }
        }
    }

    // ==================== 调试检测 ====================

    /**
     * 检测是否可调试
     */
    fun isDebuggable(): Boolean {
        return try {
            // 检测是否被调试
            val debugFlags = android.os.Debug.isDebuggerConnected()
            debugFlags
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 检测是否连接了调试器
     */
    fun isDebuggerConnected(): Boolean {
        return android.os.Debug.isDebuggerConnected()
    }

    // ==================== ptrace 检测 ====================

    /**
     * 检测 ptrace 附加
     * 通过检查 TracerPid 来判断
     */
    fun detectPtrace(): Boolean {
        return try {
            val statusFile = File("/proc/self/status")
            if (!statusFile.exists()) return false
            val content = statusFile.readText()
            // TracerPid: 0 表示未被 ptrace
            val tracerPidMatch = Regex("TracerPid:\\s*(\\d+)").find(content)
            val tracerPid = tracerPidMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
            tracerPid != 0
        } catch (e: Exception) {
            false
        }
    }

    // ==================== 模拟器检测 ====================

    /**
     * 检测是否运行在模拟器
     */
    fun isEmulator(): Boolean {
        return checkEmulatorProperties() || checkEmulatorFiles() || checkEmulatorDevices()
    }

    private fun checkEmulatorProperties(): Boolean {
        val emulatorIndicators = listOf(
            "goldfish",
            "sdk",
            "emulator",
            "simulator",
            "vbox86",
            "genymotion",
            "nox",
            "bluestacks"
        )
        val productModel = android.os.Build.MODEL.lowercase()
        val productDevice = android.os.Build.DEVICE.lowercase()
        val productBoard = android.os.Build.BOARD.lowercase()
        val productBrand = android.os.Build.BRAND.lowercase()

        return emulatorIndicators.any { indicator ->
            productModel.contains(indicator) ||
                    productDevice.contains(indicator) ||
                    productBoard.contains(indicator) ||
                    productBrand.contains(indicator)
        }
    }

    private fun checkEmulatorFiles(): Boolean {
        val emulatorFiles = listOf(
            "/dev/socket/qemud",
            "/dev/qemu_pipe",
            "/system/lib/libc_malloc_debug_qemu.so",
            "/sys/qemu_trace",
            "/system/bin/qemu-props"
        )
        return emulatorFiles.any { File(it).exists() }
    }

    private fun checkEmulatorDevices(): Boolean {
        return try {
            val qemuFile = File("/dev/socket/qemud")
            qemuFile.exists()
        } catch (e: Exception) {
            false
        }
    }
}
