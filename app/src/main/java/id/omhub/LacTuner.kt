package id.omphub

import android.os.SystemClock
import java.io.File
import kotlin.concurrent.thread

object LacTuner {
    private const val NICE = -4

    @Volatile private var startMs = 0L
    @Volatile private var lastSampleMs = 0L
    @Volatile private var peakRssMb = 0L
    @Volatile private var lastRssMb = 0L
    @Volatile private var lastAvailMb = 0L

    fun tuningEnabled(): Boolean = File(Env.serverDir, "lac-tune.txt").exists()

    fun summary(): String {
        val sec = (lastSampleMs - startMs).coerceAtLeast(0L) / 1000
        return "Memori LAC: puncak $peakRssMb MB, terakhir $lastRssMb MB (sampel ${sec} dtk setelah start); RAM sistem tersedia $lastAvailMb MB"
    }

    private fun readLong(path: String): Long? =
        runCatching { File(path).readText().trim().toLong() }.getOrNull()

    fun bigCoreMask(): String? {
        val n = Runtime.getRuntime().availableProcessors().coerceAtMost(32)
        if (n < 4) return null
        val cap = LongArray(n) { readLong("/sys/devices/system/cpu/cpu$it/cpu_capacity") ?: -1L }
        val values = if (cap.all { it > 0 }) cap
        else LongArray(n) { readLong("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq") ?: -1L }
        if (values.any { it <= 0 }) return null
        val max = values.max()
        val big = (0 until n).filter { values[it] * 100 >= max * 75 }
        if (big.size < 4 || big.size == n) return null
        var mask = 0L
        for (c in big) mask = mask or (1L shl c)
        return java.lang.Long.toHexString(mask)
    }

    fun pinPrefix(): List<String> {
        if (!tuningEnabled()) return emptyList()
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
        startMs = SystemClock.elapsedRealtime()
        lastSampleMs = startMs
        peakRssMb = 0L; lastRssMb = 0L; lastAvailMb = 0L
        thread(name = "lac-tuner", isDaemon = true) {
            val root = pidOf(p) ?: return@thread
            Thread.sleep(1000)
            var n = 0
            while (p.isAlive) {
                val tree = runCatching { processTree(root) }.getOrDefault(setOf(root))
                runCatching { sample(tree) }
                if (tuningEnabled() && n % 3 == 0) runCatching { boost(tree) }
                n++
                Thread.sleep(2000)
            }
        }
    }

    private fun processTree(root: Int): Set<Int> {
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
        return tree
    }

    private fun sample(tree: Set<Int>) {
        var kb = 0L
        for (pid in tree) {
            val status = runCatching { File("/proc/$pid/status").readText() }.getOrNull() ?: continue
            val line = status.lineSequence().firstOrNull { it.startsWith("VmRSS:") } ?: continue
            kb += line.filter { it.isDigit() }.toLongOrNull() ?: 0L
        }
        val avail = runCatching { File("/proc/meminfo").readLines().firstOrNull { it.startsWith("MemAvailable:") } }
            .getOrNull()?.filter { it.isDigit() }?.toLongOrNull() ?: 0L
        lastRssMb = kb / 1024
        peakRssMb = maxOf(peakRssMb, lastRssMb)
        lastAvailMb = avail / 1024
        lastSampleMs = SystemClock.elapsedRealtime()
    }

    private fun boost(tree: Set<Int>) {
        for (pid in tree) {
            File("/proc/$pid/task").list()?.forEach { t ->
                val tid = t.toIntOrNull() ?: return@forEach
                try { android.os.Process.setThreadPriority(tid, NICE) } catch (_: Exception) { }
            }
        }
    }
}
