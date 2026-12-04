package id.omphub

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

enum class ServerType(val label: String, val binary: String, val configName: String) {
    OMP("open.mp", "omp-server", "config.json"),
    SAMP("SA-MP", "samp03svr", "server.cfg"),
    LAC("LAC", "LAC", ".config/unity3d/MA/LAC/ServerConfig.txt");

    val configFile: File get() = File(Env.serverDir, configName)

    val binaryFile: File? get() =
        if (this == LAC) LacInstaller.findBinary(Env.serverDir)
        else File(Env.serverDir, binary).takeIf { it.exists() }

    val installed: Boolean get() = binaryFile != null

    companion object {
        fun from(name: String?): ServerType = entries.firstOrNull { it.name == name } ?: OMP
    }
}

enum class SampVersion(val label: String, val code: String) {
    V037("0.3.7", "037"),
    DL("0.3.DL", "DL");

    companion object {
        fun from(code: String?): SampVersion = entries.firstOrNull { it.code == code } ?: V037
    }
}

fun serverLabel(): String = when (Prefs.serverType) {
    ServerType.SAMP -> "SA-MP ${Prefs.sampVersion.label}"
    ServerType.LAC -> ServerType.LAC.label
    ServerType.OMP -> ServerType.OMP.label
}

interface ServerConfig {
    var hostName: String
    var maxPlayers: Int
    var port: Int
    var rconPassword: String
    fun ensureStrongRcon(): Boolean
    fun save()
}

fun openServerConfig(type: ServerType): ServerConfig? =
    if (!type.configFile.exists()) null else when (type) {
        ServerType.OMP -> OpenMpConfig(type.configFile).load()
        ServerType.SAMP -> SampConfig(type.configFile).load()
        ServerType.LAC -> LacConfig(type.configFile).load()
    }

class SampConfig(private val file: File) : ServerConfig {
    private var lines = mutableListOf<String>()

    fun load(): SampConfig {
        lines = if (file.exists()) {
            runCatching { file.readText().split("\r\n", "\n").toMutableList() }.getOrDefault(mutableListOf())
        } else mutableListOf()
        while (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.size - 1)
        return this
    }

    override fun save() {
        file.parentFile?.mkdirs()
        file.writeText(lines.joinToString("\n") + "\n")
    }

    private fun indexOf(key: String) = lines.indexOfFirst { l ->
        val t = l.trimStart()
        t.startsWith(key) && (t.length == key.length || t[key.length].isWhitespace())
    }

    fun read(key: String): String? {
        val i = indexOf(key)
        if (i < 0) return null
        return lines[i].trim().substring(key.length).trim()
    }

    fun write(key: String, value: String) {
        val line = "$key ${value.replace(Regex("[\\r\\n]"), " ")}"
        val i = indexOf(key)
        if (i >= 0) lines[i] = line else lines.add(line)
    }

    override var hostName: String
        get() = read("hostname") ?: "SA-MP Server"
        set(v) = write("hostname", v)

    override var maxPlayers: Int
        get() = read("maxplayers")?.toIntOrNull() ?: 50
        set(v) = write("maxplayers", v.toString())

    override var port: Int
        get() = read("port")?.toIntOrNull() ?: 7777
        set(v) = write("port", v.toString())

    override var rconPassword: String
        get() = read("rcon_password") ?: ""
        set(v) = write("rcon_password", v)

    fun ensureQuery() {
        if (read("query") != "1") write("query", "1")
    }

    override fun ensureStrongRcon(): Boolean {
        val p = rconPassword
        val weak = p.length < 8 || p.lowercase() in WEAK
        if (weak) rconPassword = randomToken(16)
        return weak
    }

    companion object {
        private val WEAK = setOf("", "changeme", "password", "1234", "12345678", "rcon", "admin")
    }
}

object SampInstaller {
    private val marker get() = File(Env.serverDir, ".samp-version")

    fun installedVersion(): SampVersion? =
        if (!ServerType.SAMP.installed) null
        else SampVersion.from(runCatching { marker.readText().trim() }.getOrNull())

    fun install(url: String, version: SampVersion, log: (String) -> Unit) {
        val tmp = File(Env.files, "tmp_samp")
        deleteTree(tmp)
        tmp.mkdirs()

        val archive = File(Env.dlDir, archiveNameFor("samp", url))
        log("Mengunduh server SA-MP ${version.label} dari $url")
        var lastPct = -1
        downloadFile(url, archive) { done, total ->
            if (total > 0) {
                val pct = (done * 100 / total).toInt() / 20 * 20
                if (pct != lastPct) { lastPct = pct; log("  unduh $pct%") }
            }
        }

        log("Mengekstrak...")
        Extractor.extractTar(archive, tmp)
        val bin = tmp.walkTopDown().firstOrNull { it.isFile && it.name == ServerType.SAMP.binary }
            ?: error("samp03svr tidak ada di arsip. Cek URL server SA-MP di Setup.")

        val cfgExisted = ServerType.SAMP.configFile.exists()
        OpenMpInstaller.mergeCopy(bin.parentFile!!, Env.serverDir)
        listOf("gamemodes", "filterscripts", "scriptfiles", "plugins", "npcmodes").forEach {
            File(Env.serverDir, it).mkdirs()
        }
        OpenMpInstaller.fixPerms()

        val cfg = SampConfig(ServerType.SAMP.configFile).load()
        if (!cfgExisted) cfg.hostName = "OmpHub Server"
        cfg.port = Prefs.port
        cfg.ensureQuery()
        if (cfg.ensureStrongRcon()) log("Password RCON baru di-generate (lihat Files > server.cfg)")
        cfg.save()

        runCatching { marker.writeText(version.code) }
        deleteTree(tmp)
        archive.delete()
        log("SA-MP ${version.label} terpasang di ${Env.serverDir.absolutePath}")
    }
}


/**
 * Config LAC (Los Angeles Crime Online): format `key=value`, komentar diawali `#`.
 * Dipetakan ke antarmuka ServerConfig:
 *   hostName     -> username (akun host roleplay)
 *   maxPlayers   -> max players
 *   port         -> starting port
 *   rconPassword -> admin code (LAC tidak punya RCON; admin lewat chat game: /<admin code>)
 */
class LacConfig(private val file: File) : ServerConfig {
    private var lines = mutableListOf<String>()

    fun load(): LacConfig {
        lines = if (file.exists()) {
            runCatching { file.readText().split("\r\n", "\n").toMutableList() }.getOrDefault(mutableListOf())
        } else mutableListOf()
        while (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.size - 1)
        return this
    }

    override fun save() {
        file.parentFile?.mkdirs()
        file.writeText(lines.joinToString("\n") + "\n")
    }

    private fun indexOf(key: String) = lines.indexOfFirst { l ->
        val t = l.trim()
        !t.startsWith("#") && t.contains('=') && t.substringBefore('=').trim() == key
    }

    fun read(key: String): String? {
        val i = indexOf(key)
        if (i < 0) return null
        return lines[i].substringAfter('=').trim()
    }

    fun write(key: String, value: String) {
        val line = "$key=${value.replace(Regex("[\\r\\n]"), " ")}"
        val i = indexOf(key)
        if (i >= 0) lines[i] = line else lines.add(line)
    }

    override var hostName: String
        get() = read("username") ?: "HOST"
        set(v) = write("username", v)

    override var maxPlayers: Int
        get() = read("max players")?.toIntOrNull() ?: 16
        set(v) = write("max players", v.toString())

    override var port: Int
        get() = read("starting port")?.toIntOrNull() ?: 7777
        set(v) = write("starting port", v.toString())

    override var rconPassword: String
        get() = read("admin code") ?: ""
        set(v) = write("admin code", v)

    override fun ensureStrongRcon(): Boolean {
        val p = rconPassword
        val weak = p.length < 6 || !p.all { it.isDigit() } || p in WEAK
        if (weak) rconPassword = randomDigits(8)
        return weak
    }

    companion object {
        private val WEAK = setOf("123456", "1234567", "12345678", "000000", "111111", "123123")

        fun randomDigits(len: Int): String {
            val r = java.security.SecureRandom()
            return buildString { repeat(len) { i -> append(if (i == 0) 1 + r.nextInt(9) else r.nextInt(10)) } }
        }
    }
}

object LacInstaller {
    private val BIN = Regex("LAC.*\\.x86_64")
    private const val DATA_REL = ".config/unity3d/MA/LAC"

    val dataDir: File get() = File(Env.serverDir, DATA_REL)

    fun prepare() {
        val old = File(Env.serverDir, "lacdata")
        dataDir.mkdirs()
        ensureSkins()
        if (old.isDirectory) {
            old.listFiles()?.forEach { f ->
                val t = File(dataDir, f.name)
                if (!t.exists()) f.renameTo(t)
            }
            if (old.listFiles().isNullOrEmpty()) old.delete()
        }
    }

    fun readSummary(): LacSummary? {
        val f = ServerType.LAC.configFile
        if (!f.exists()) return null
        val c = LacConfig(f).load()
        return LacSummary(c.read("map name") ?: "—", c.read("server language") ?: "—", c.maxPlayers)
    }

    fun findBinary(dir: File): File? =
        dir.listFiles()?.filter { it.isFile && BIN.matches(it.name) }?.maxByOrNull { it.lastModified() }

    fun rootfsReady() = File(Env.rootfsLac, "usr/bin/env").exists()

    fun extraArgs(): List<String> {
        val text = runCatching { File(Env.serverDir, "lac-args.txt").readText().trim() }.getOrDefault("")
        if (text.equals("none", ignoreCase = true)) return emptyList()
        if (text.isNotEmpty()) return text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return listOf("-job-worker-count", "2")
    }

    fun ensureSkins() {
        val f = File(dataDir, "skins/characters/skins.json")
        if (f.exists() && f.length() > 0) return
        runCatching {
            f.parentFile?.mkdirs()
            f.writeText(LacDefaults.SKINS_JSON)
        }
    }

    fun installCaCerts(): Int {
        val bundle = File(Env.rootfsLac, "etc/ssl/certs/ca-certificates.crt")
        if (bundle.exists() && bundle.length() > 10_000) return -1
        val pem = Regex("-----BEGIN CERTIFICATE-----[\\s\\S]*?-----END CERTIFICATE-----")
        val sb = StringBuilder()
        var n = 0
        for (dir in listOf("/apex/com.android.conscrypt/cacerts", "/system/etc/security/cacerts")) {
            File(dir).listFiles()?.forEach { f ->
                val text = runCatching { f.readText() }.getOrNull() ?: return@forEach
                pem.find(text)?.let { sb.append(it.value).append('\n'); n++ }
            }
            if (n > 0) break
        }
        if (n == 0) return 0
        val data = sb.toString()
        for (rel in listOf("etc/ssl/certs/ca-certificates.crt", "etc/ssl/cert.pem", "etc/pki/tls/certs/ca-bundle.crt")) {
            runCatching {
                val t = File(Env.rootfsLac, rel)
                t.parentFile?.mkdirs()
                t.writeText(data)
            }
        }
        return n
    }

    fun fakeCpuInfo(): File {
        val n = Runtime.getRuntime().availableProcessors().coerceIn(1, 16)
        val flags = "fpu vme de pse tsc msr pae mce cx8 apic sep mtrr pge mca cmov pat pse36 clflush mmx fxsr " +
            "sse sse2 syscall nx lm rep_good nopl cpuid pni cx16 hypervisor lahf_lm"
        val sb = StringBuilder()
        for (i in 0 until n) {
            sb.append("processor\t: $i\n")
            sb.append("vendor_id\t: GenuineIntel\n")
            sb.append("cpu family\t: 6\n")
            sb.append("model\t\t: 85\n")
            sb.append("model name\t: Intel(R) Xeon(R) CPU @ 2.20GHz\n")
            sb.append("stepping\t: 7\n")
            sb.append("cpu MHz\t\t: 2200.000\n")
            sb.append("cache size\t: 1024 KB\n")
            sb.append("physical id\t: 0\n")
            sb.append("siblings\t: $n\n")
            sb.append("core id\t\t: $i\n")
            sb.append("cpu cores\t: $n\n")
            sb.append("apicid\t\t: $i\n")
            sb.append("fpu\t\t: yes\n")
            sb.append("fpu_exception\t: yes\n")
            sb.append("cpuid level\t: 13\n")
            sb.append("wp\t\t: yes\n")
            sb.append("flags\t\t: $flags\n")
            sb.append("bogomips\t: 4400.00\n")
            sb.append("clflush size\t: 64\n")
            sb.append("cache_alignment\t: 64\n")
            sb.append("address sizes\t: 46 bits physical, 48 bits virtual\n\n")
        }
        val f = File(Env.tmpDir, "lac-cpuinfo")
        f.parentFile?.mkdirs()
        f.writeText(sb.toString())
        return f
    }

    fun fixPerms() {
        ServerType.LAC.binaryFile?.setExecutable(true, false)
    }

    fun installPreload(): String? {
        val dest = File(Env.rootfsLac, "usr/lib/libmapsfix.so")
        if (!Env.copyAsset("lac-mapsfix.so", dest)) return null
        chmodSafe(dest.path, 493)
        return "/usr/lib/libmapsfix.so"
    }

    fun defaultConfig(port: Int = Prefs.port): String = listOf(
        "#place maps in   /root/.config/unity3d/MA/LAC/editor/myMap.txt",
        "#Maps (City, Garage, RagdollParty, TrainFacility)",
        "#Maps (ZombieSurvival, NewTerrainRamps, Island, CarSoccer)",
        "#Editor Maps (editor:myMap)",
        "",
        "#make map rotation with \",\"",
        "#players can get admin by typing \"/YOUR-NUM-CODE\" in the chat",
        "#lock down will avoids changes in: server option, editor obj sync",
        "#rp password set to 0 generates new on start",
        "#inactive days is for inactive RP accounts after X days",
        "#banned players get removed after X ban days",
        "#real world time: the day follows the server's clock (6:00 sunrise, 18:00 sunset)",
        "",
        "(Moderator)",
        "admin code=${LacConfig.randomDigits(8)}",
        "lock down=true",
        "real world time=false",
        "",
        "(Basic)",
        "restart timer=never",
        "max players=16",
        "map name=TrainFacility",
        "starting port=$port",
        "",
        "(Server List)",
        "share to community=true",
        "server language=English",
        "server password=none",
        "",
        "(Roleplay)",
        "username=HOST",
        "password=0",
        "delete inactive days=90",
        "",
        "(Anti-Cheat)",
        "anti-cheat=enabled",
        "ban days=90"
    ).joinToString("\n") + "\n"

    fun ensureRootfs(log: (String) -> Unit) {
        if (rootfsReady()) return
        check(Env.lacQemuOk()) { "qemu-x86_64 tidak ada di APK. LAC hanya jalan di APK arm64 hasil build dengan fetch-binaries.sh terbaru." }

        val staging = File(Env.rootfsLac.parentFile, "lac.tmp")
        deleteTree(staging)
        val dl = File(Env.dlDir, "rootfs-lac.tar.gz")

        log("Mengunduh rootfs Debian amd64 (bookworm-slim) dari Docker Hub")
        var lastPct = -1
        DockerHub.downloadRootfs("amd64/debian", "bookworm-slim", dl, "amd64") { done, total ->
            if (total > 0) {
                val pct = (done * 100 / total).toInt() / 20 * 20
                if (pct != lastPct) { lastPct = pct; log("  unduh $pct%") }
            }
        }

        log("Mengekstrak rootfs amd64...")
        var lastCount = 0
        Extractor.extractTar(dl, staging) { n ->
            if (n - lastCount >= 1000) { lastCount = n; log("  $n entri") }
        }
        dl.delete()
        Proot.writeNetConfig(staging)

        deleteTree(Env.rootfsLac)
        check(staging.renameTo(Env.rootfsLac)) { "Gagal memindahkan rootfs LAC ke lokasi akhir" }
    }

    private fun extractArchive(archive: File, dest: File) {
        val isZip = archive.inputStream().use { it.read() == 0x50 && it.read() == 0x4B }
        if (isZip) Zips.unzip(archive) { name -> Zips.safeResolve(dest, name) }
        else Extractor.extractTar(archive, dest)
    }

    private fun isArchive(n: String) = n.endsWith(".zip") || n.endsWith(".tar.gz") || n.endsWith(".tgz")

    private fun findBinIn(dir: File): File? =
        dir.walkTopDown().firstOrNull { it.isFile && BIN.matches(it.name) }

    fun install(url: String, log: (String) -> Unit) {
        ensureRootfs(log)

        val tmp = File(Env.files, "tmp_lac")
        deleteTree(tmp)
        tmp.mkdirs()

        val archive = File(Env.dlDir, "lac.archive")
        log("Mengunduh server LAC dari $url")
        var lastPct = -1
        downloadFile(url, archive) { done, total ->
            if (total > 0) {
                val pct = (done * 100 / total).toInt() / 20 * 20
                if (pct != lastPct) { lastPct = pct; log("  unduh $pct%") }
            }
        }

        log("Mengekstrak (sekitar 300 MB, bisa beberapa menit)...")
        extractArchive(archive, tmp)
        archive.delete()

        var bin = findBinIn(tmp)
        if (bin == null) {
            val inner = tmp.walkTopDown().firstOrNull { it.isFile && isArchive(it.name) }
            if (inner != null) {
                log("Mengekstrak arsip di dalam arsip: ${inner.name}")
                val dest = File(tmp, "_inner")
                dest.mkdirs()
                extractArchive(inner, dest)
                inner.delete()
                bin = findBinIn(dest)
            }
        }
        bin ?: error("Binary LAC (*.x86_64) tidak ada di arsip. Cek URL LAC di Setup.")

        Env.serverDir.listFiles()
            ?.filter { it.name.startsWith("LAC") && (BIN.matches(it.name) || it.name.endsWith("_Data")) }
            ?.forEach { deleteTree(it) }
        bin.parentFile!!.listFiles()?.forEach { f ->
            if (f.name == "lacdata" || f.name == ".config" || f.name == "ServerConfig.txt") return@forEach
            val t = File(Env.serverDir, f.name)
            deleteTree(t)
            if (!f.renameTo(t)) f.copyRecursively(t, overwrite = true)
        }

        prepare()
        val cfgFile = ServerType.LAC.configFile
        if (!cfgFile.exists()) cfgFile.writeText(defaultConfig())
        val cfg = LacConfig(cfgFile).load()
        cfg.port = Prefs.port
        if (cfg.ensureStrongRcon()) log("Admin code baru di-generate (lihat Files > .config/unity3d/MA/LAC/ServerConfig.txt). Di game ketik /<admin code> di chat.")
        cfg.save()

        fixPerms()
        deleteTree(tmp)
        log("LAC terpasang di ${Env.serverDir.absolutePath}")
    }
}


data class LacSummary(val map: String, val language: String, val max: Int)

object LacMonitor {
    data class State(val started: Boolean = false, val players: Int = 0, val share: String = "")

    val state = MutableStateFlow(State())

    private val FRAME = Regex("^[A-Za-z_<][\\w.<>`+$|\\[\\],]*:[\\w<>`.+$|]+\\(.*\\)$")
    private val TAG = Regex("<[^>]*>")

    fun reset() { state.value = State() }

    fun isStackFrame(line: String) = FRAME.matches(line)

    fun onLine(line: String) {
        when {
            line.startsWith("[NetworkManager] Server Started") ->
                state.update { it.copy(started = true) }
            line.startsWith("[NetworkManager] Player Connected: ") -> {
                if (line.substringAfter(": ").trim() != "localhost")
                    state.update { it.copy(players = it.players + 1) }
            }
            line.startsWith("[NetworkManager] Server disconnected: ") -> {
                if (line.substringAfter(": ").trim() != "localhost")
                    state.update { it.copy(players = (it.players - 1).coerceAtLeast(0)) }
            }
            line.startsWith("[ShareServer] (") -> {
                val status = line.substringAfter("(").substringBeforeLast(")").replace(TAG, "").trim()
                state.update { it.copy(share = status) }
            }
        }
    }
}
