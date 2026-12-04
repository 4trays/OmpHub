package id.omhub

import java.io.File
import kotlin.concurrent.thread

object LacTuner {
    private const val NICE = -4

    private fun readInt(path: String): Long? =
        runCatching { File(path).readText().trim().toLong() }.getOrNull()

    fun bigCoreMask(): String? {
        val n = Runtime.getRuntime().availableProcessors().coerceAtMost(32)
        if (n < 4) return null
        val cap = LongArray(n) { readInt("/sys/devices/system/cpu/cpu$it/cpu_capacity") ?: -1L }
        val values = if (cap.all { it > 0 }) cap
        else LongArray(n) { readInt("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq") ?: -1L }
        if (values.any { it <= 0 }) return null
        val max = values.max()
        val big = (0 until n).filter { values[it] * 100 >= max * 75 }
        if (big.size < 2 || big.size == n) return null // tidak ada pembagian big/little
        var mask = 0L
        for (c in big) mask = mask or (1L shl c)
        return java.lang.Long.toHexString(mask)
    }

    fun pinPrefix(): List<String> {
        if (File(Env.serverDir, "lac-nopin.txt").exists()) return emptyList()
        val taskset = listOf("/system/bin/taskset", "/system/xbin/taskset").firstOrNull { File(it).canExecute() }
            ?: return emptyList()
        val mask = bigCoreMask() ?: return emptyList()

        val ok = runCatching {
            val t = ProcessBuilder(taskset, mask, "/system/bin/sh", "-c", "exit 0").redirectErrorStream(true).start()
            t.inputStream.readBytes()
            t.waitFor() == 0
        }.getOrDefault(false)
        return if (ok) listOf(taskset, mask) else emptyList()
    }

    fun startPriorityLoop(p: Process) {
        thread(name = "lac-tuner", isDaemon = true) {
            val root = pidOf(p) ?: return@thread
            Thread.sleep(3000)
            while (p.isAlive) {
                runCatching { boost(root) }
                Thread.sleep(5000)
            }
        }
    }

    private fun boost(root: Int) {
        val parent = HashMap<Int, Int>()
        File("/proc").listFiles()?.forEach { d ->
            val pid = d.name.toIntOrNull() ?: return@forEach
            val stat = runCatching { File(d, "stat").readText() }.getOrNull() ?: return@forEach
            val ppid = stat.substringAfterLast(')').trim().split(' ').getOrNull(1)?.toIntOrNull() ?: return@forEach
            parent[pid] = ppid
        }
        val tree = HashSet<Int>().apply { add(root) }
        var grew = true
        while (grew) {
            grew = false
            for ((pid, ppid) in parent) if (ppid in tree && tree.add(pid)) grew = true
        }
        for (pid in tree) {
            File("/proc/$pid/task").list()?.forEach { t ->
                val tid = t.toIntOrNull() ?: return@forEach
                try { android.os.Process.setThreadPriority(tid, NICE) } catch (_: Exception) { }
            }
        }
    }
}
