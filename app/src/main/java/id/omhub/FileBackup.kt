package id.omphub

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object FileBackup {
    private const val ROOT = "server"

    private const val MAX_ENTRIES = 50_000
    private const val MAX_TOTAL_BYTES = 4L * 1024 * 1024 * 1024
    private const val MAX_RATIO = 200L

    enum class Conflict { OVERWRITE, SKIP }

    data class ImportResult(val extracted: Int, val skipped: Int, val bytes: Long)

    fun suggestedName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return "omphub-files-$stamp.zip"
    }

    fun export(ctx: Context, dest: Uri, onProgress: (Int) -> Unit = {}): Int {
        val src = Env.serverDir
        if (!src.isDirectory) throw IOException("Folder file tidak ditemukan")
        var count = 0
        val out = ctx.contentResolver.openOutputStream(dest, "wt")
            ?: throw IOException("Tidak bisa menulis ke lokasi tujuan")
        ZipOutputStream(BufferedOutputStream(out, 1 shl 16)).use { z ->
            z.setLevel(6)
            z.putNextEntry(ZipEntry("$ROOT/")); z.closeEntry()
            src.walkTopDown().forEach { f ->
                if (f == src) return@forEach
                if (java.nio.file.Files.isSymbolicLink(f.toPath())) return@forEach
                val rel = f.relativeTo(src).path.replace('\\', '/')
                val name = "$ROOT/$rel"
                if (f.isDirectory) {
                    z.putNextEntry(ZipEntry("$name/")); z.closeEntry()
                } else if (f.isFile) {
                    val e = ZipEntry(name).apply { time = f.lastModified() }
                    z.putNextEntry(e)
                    f.inputStream().use { it.copyTo(z) }
                    z.closeEntry()
                    count++
                    onProgress(count)
                }
            }
        }
        return count
    }


    private fun cleanName(raw: String): String? {
        if (raw.isEmpty() || raw.indexOf('\u0000') >= 0) return null
        val n = raw.replace('\\', '/')
        if (n.startsWith("/") || (n.length > 1 && n[1] == ':')) return null
        val parts = n.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }

    fun validate(ctx: Context, src: Uri): Int {
        var files = 0
        var entries = 0
        var total = 0L
        val input = ctx.contentResolver.openInputStream(src) ?: throw IOException("Tidak bisa membuka file")
        ZipInputStream(BufferedInputStream(input, 1 shl 16)).use { zi ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val e = zi.nextEntry ?: break
                if (++entries > MAX_ENTRIES) throw IOException("Terlalu banyak entry di ZIP")
                val name = cleanName(e.name) ?: throw IOException("Entry tidak aman / tidak valid: ${e.name}")
                if (Zips.safeResolve(Env.serverDir, stripRoot(name) ?: continue) == null) {
                    throw IOException("Path traversal terdeteksi: ${e.name}")
                }
                if (e.isDirectory) continue
                var size = 0L
                while (true) {
                    val n = zi.read(buf)
                    if (n < 0) break
                    size += n
                    total += n
                    if (total > MAX_TOTAL_BYTES) throw IOException("Ukuran isi ZIP melebihi batas")
                }
                val comp = e.compressedSize
                if (comp > 0 && size / comp > MAX_RATIO && size > 100L * 1024 * 1024) {
                    throw IOException("Rasio kompresi mencurigakan: ${e.name}")
                }
                files++
            }
        }
        if (entries == 0) throw IOException("File bukan ZIP yang valid atau kosong")
        if (files == 0) throw IOException("ZIP tidak berisi file")
        return files
    }

    private fun stripRoot(name: String): String? {
        val rel = if (name == ROOT) "" else if (name.startsWith("$ROOT/")) name.removePrefix("$ROOT/") else name
        return rel.takeIf { it.isNotEmpty() }
    }

    fun import(ctx: Context, src: Uri, conflict: Conflict, onProgress: (Int) -> Unit = {}): ImportResult {
        check(Controller.gameState.value == RunState.STOPPED) { "Hentikan server dulu" }
        validate(ctx, src)

        val base = Env.serverDir
        base.mkdirs()
        var extracted = 0
        var skipped = 0
        var bytes = 0L
        val input = ctx.contentResolver.openInputStream(src) ?: throw IOException("Tidak bisa membuka file")
        ZipInputStream(BufferedInputStream(input, 1 shl 16)).use { zi ->
            while (true) {
                val e = zi.nextEntry ?: break
                val name = cleanName(e.name) ?: continue
                val rel = stripRoot(name) ?: continue
                val out = Zips.safeResolve(base, rel) ?: continue
                if (e.isDirectory) {
                    if (out.exists() && !out.isDirectory) { skipped++; continue }
                    out.mkdirs()
                    continue
                }
          
                val real = runCatching { out.parentFile?.canonicalFile }.getOrNull()
                if (real != null && !real.toPath().startsWith(base.canonicalFile.toPath())) { skipped++; continue }
                if (out.exists()) {
                    if (out.isDirectory || conflict == Conflict.SKIP) { skipped++; continue }
                }
                out.parentFile?.mkdirs()
                val tmp = File(out.path + ".part")
                try {
                    FileOutputStream(tmp).use { o -> bytes += zi.copyTo(o) }
                    out.delete()
                    if (!tmp.renameTo(out)) throw IOException("Gagal menulis ${out.name}")
                } finally {
                    tmp.delete()
                }
                extracted++
                onProgress(extracted)
            }
        }
        OpenMpInstaller.fixPerms()
        return ImportResult(extracted, skipped, bytes)
    }

    
    fun countConflicts(ctx: Context, src: Uri): Int {
        var n = 0
        val input = ctx.contentResolver.openInputStream(src) ?: return 0
        ZipInputStream(BufferedInputStream(input, 1 shl 16)).use { zi ->
            while (true) {
                val e = zi.nextEntry ?: break
                if (e.isDirectory) continue
                val rel = cleanName(e.name)?.let { stripRoot(it) } ?: continue
                val f = Zips.safeResolve(Env.serverDir, rel) ?: continue
                if (f.exists()) n++
            }
        }
        return n
    }
}
