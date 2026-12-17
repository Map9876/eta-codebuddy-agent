package io.github.mangi.eta.wbcheckin

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 在 App 进程内直接执行 arm64 adb，完成无线调试的 pair / connect / forward。
 *
 * 为什么必须自带 adb：
 * - 手机浏览器的远程调试端点是抽象 Unix socket `@chrome_devtools_remote`，不是 TCP 端口；
 * - 普通 App 直接连它会被 SELinux `connectto` + Chrome 的 root/shell uid 白名单双重拒绝；
 * - adbd 以 shell 身份连该 socket，所以只有 `adb forward tcp:9222 localabstract:chrome_devtools_remote`
 *   能把浏览器 CDP 转成 App 可连的 127.0.0.1:9222。
 *
 * adb 可执行与依赖 so 以 lib*.so 名字放进 jniLibs，安装后位于 nativeLibraryDir。
 * 执行时 LD_LIBRARY_PATH 指向该目录，HOME/TMPDIR 指向 App 私有目录（adb 要写 adbkey）。
 */
internal class WbAdbBridge(private val context: Context) {
    sealed class Result {
        data class Ok(val output: String) : Result()
        data class Err(val message: String) : Result()
    }

    private val nativeDir: File? get() = context.applicationInfo?.nativeLibraryDir?.let(::File)

    /** adb 的 HOME：写 .android/adbkey（配对授权密钥）. */
    private val adbHome: File get() = File(context.filesDir, "wb_adb_home").apply { mkdirs() }

    /**
     * 带版本后缀的 so（libz.so.1 / libzstd.so.1）无法放进 jniLibs（AGP 只打包 lib*.so），
     * 首次运行时从 assets 复制到私有目录，加入 LD_LIBRARY_PATH。
     */
    private val extraLibDir: File get() = File(context.filesDir, "wb_adb_libs")

    private fun prepareExtraLibs(): File {
        val dir = extraLibDir
        dir.mkdirs()
        listOf("libz.so.1", "libzstd.so.1").forEach { name ->
            val out = File(dir, name)
            // 每次覆盖，确保版本与 adb 匹配（体积很小）。
            runCatching {
                context.assets.open("adb/libs/$name").use { input ->
                    out.outputStream().use { input.copyTo(it) }
                }
                out.setExecutable(true)
            }
        }
        return dir
    }

    private val adbBin: File?
        get() = nativeDir?.let { File(it, ADB_BIN) }?.takeIf { it.exists() }

    fun isAvailable(): Boolean = adbBin != null

    /** 自检：跑 `adb version` 验证二进制 + 全部依赖能否真正加载（真机排障用）。 */
    fun selfTest(): Result = exec("version", timeoutMs = 10_000)

    /** 执行 adb 子命令，返回 stdout+stderr 与退出码。 */
    fun exec(vararg args: String, timeoutMs: Long = 20_000): Result {
        val bin = adbBin ?: return Result.Err("adb 二进制不存在（nativeLibraryDir 未就绪）")
        val dir = nativeDir ?: return Result.Err("nativeLibraryDir 不可用")
        return try {
            val extra = prepareExtraLibs()
            val libPath = dir.absolutePath + ":" + extra.absolutePath
            val pb = ProcessBuilder(bin.absolutePath, *args)
            pb.environment().apply {
                put("LD_LIBRARY_PATH", libPath)
                put("HOME", adbHome.absolutePath)
                put("TMPDIR", context.cacheDir.absolutePath)
                put("PATH", "/system/bin:" + (get("PATH") ?: ""))
                put("ADB_VENDOR_KEYS", File(adbHome, ".android").absolutePath)
            }
            pb.redirectErrorStream(true)
            val p = pb.start()
            val outputRef = AtomicReference("")
            val reader = Thread {
                try {
                    outputRef.set(p.inputStream.bufferedReader(Charsets.UTF_8).readText())
                } catch (_: Throwable) {}
            }.apply { isDaemon = true; start() }

            val done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!done) {
                p.destroyForcibly()
                return Result.Err("adb ${args.firstOrNull()} 超时（${timeoutMs}ms）")
            }
            reader.join(1_000)
            val out = outputRef.get().trim()
            if (p.exitValue() == 0) Result.Ok(out)
            else Result.Err(out.ifBlank { "adb ${args.firstOrNull()} 退出码 ${p.exitValue()}" })
        } catch (e: Throwable) {
            Result.Err("执行 adb 失败：${e.message}")
        }
    }

    /** 第一步：用配对端口 + 6 位码配对，写入 adbkey 授权。 */
    fun pair(pairPort: Int, code: String): Result =
        exec("pair", "localhost:$pairPort", code, timeoutMs = 25_000)

    /** 第二步：连接本机 adbd 的无线调试连接端口。 */
    fun connect(connectPort: Int): Result =
        exec("connect", "localhost:$connectPort", timeoutMs = 20_000)

    /** 第三步：把浏览器抽象 socket 转发成本机 9222。 */
    fun forward(cdpPort: Int = CDP_PORT): Result =
        exec("forward", "tcp:$cdpPort", "localabstract:chrome_devtools_remote")

    /** 查看已建立的转发规则（确认 9222 生效）。 */
    fun listForwards(): Result = exec("forward", "--list")

    /** 一条龙：pair → connect → forward → 校验。 */
    fun establish(pairPort: Int, code: String, connectPort: Int): EstablishResult {
        val steps = mutableListOf<String>()
        pair(pairPort, code).let { r ->
            steps += when (r) {
                is Result.Ok -> "pair: ok"
                is Result.Err -> "pair: ${r.message}"
            }
            // 配对信息写入 adbkey 后，adb server 需重启才能用于 connect；kill-server 保证读到新 key。
            if (r is Result.Err) return EstablishResult(false, steps.joinToString("\n"))
        }
        exec("kill-server")
        connect(connectPort).let { r ->
            steps += when (r) {
                is Result.Ok -> "connect: ${r.output.replace('\n', ' ')}"
                is Result.Err -> "connect: ${r.message}"
            }
        }
        forward().let { r ->
            steps += when (r) {
                is Result.Ok -> "forward: ok"
                is Result.Err -> "forward: ${r.message}"
            }
        }
        val fw = listForwards()
        val ok = fw is Result.Ok && fw.output.contains("tcp:$CDP_PORT")
        steps += "verify: ${if (ok) "9222 ready" else "9222 not listed"}"
        return EstablishResult(ok, steps.joinToString("\n"))
    }

    data class EstablishResult(val ok: Boolean, val detail: String)

    companion object {
        const val ADB_BIN = "libadb_bin.so"
        const val CDP_PORT = 9222
    }
}
