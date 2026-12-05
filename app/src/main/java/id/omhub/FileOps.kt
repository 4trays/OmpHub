package id.omphub

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.provider.OpenableColumns
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

fun Context.asActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

object FileOps {
    private val DOUBLE_EXT = listOf(".tar.gz", ".tar.xz", ".tar.bz2")

    fun uniqueTarget(dir: File, name: String): File {
        var t = File(dir, name)
        if (!t.exists()) return t
        val dbl = DOUBLE_EXT.firstOrNull { name.endsWith(it, ignoreCase = true) }
        val dot = name.lastIndexOf('.')
        val base: String
        val ext: String
        when {
            dbl != null -> { base = name.dropLast(dbl.length); ext = name.takeLast(dbl.length) }
            dot > 0 -> { base = name.substring(0, dot); ext = name.substring(dot) }
            else -> { base = name; ext = "" }
        }
        var i = 1
        while (true) {
            t = File(dir, "$base ($i)$ext")
            if (!t.exists()) return t
            i++
        }
    }

    fun isInside(child: File, parent: File): Boolean {
        val c = child.canonicalFile.path
        val p = parent.canonicalFile.path
        return c == p || c.startsWith(p + File.separator)
    }

    fun copyInto(src: File, dir: File): File {
        val target = uniqueTarget(dir, src.name)
        if (src.isDirectory) {
            check(!isInside(dir, src)) { "Folder tidak bisa disalin ke dalam dirinya sendiri" }
            src.copyRecursively(target, overwrite = false)
        } else {
            src.copyTo(target, overwrite = false)
        }
        return target
    }

    fun moveInto(src: File, dir: File): File {
        if (src.parentFile?.canonicalPath == dir.canonicalPath) return src // tujuan sama, tidak ada yang berubah
        check(!(src.isDirectory && isInside(dir, src))) { "Folder tidak bisa dipindah ke dalam dirinya sendiri" }
        val target = uniqueTarget(dir, src.name)
        if (!src.renameTo(target)) {
            if (src.isDirectory) src.copyRecursively(target, overwrite = false) else src.copyTo(target, overwrite = false)
            deleteTree(src)
        }
        return target
    }

    fun zip(items: List<File>, dest: File) {
        val destPath = dest.canonicalPath
        ZipOutputStream(BufferedOutputStream(FileOutputStream(dest))).use { z ->
            fun add(f: File, prefix: String) {
                if (f.canonicalPath == destPath) return
                val name = prefix + f.name
                if (f.isDirectory) {
                    z.putNextEntry(ZipEntry("$name/").apply { time = f.lastModified() })
                    z.closeEntry()
                    f.listFiles()?.sortedBy { it.name }?.forEach { add(it, "$name/") }
                } else {
                    z.putNextEntry(ZipEntry(name).apply { time = f.lastModified() })
                    f.inputStream().use { it.copyTo(z) }
                    z.closeEntry()
                }
            }
            items.forEach { add(it, "") }
        }
    }

    private fun uriName(ctx: Context, uri: Uri): String {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    fun copyUriInto(ctx: Context, uri: Uri, dir: File): File? {
        val name = uriName(ctx, uri).replace('/', '_').replace('\\', '_').ifBlank { "file" }
        val target = uniqueTarget(dir, name)
        val input = ctx.contentResolver.openInputStream(uri) ?: return null
        input.use { i -> target.outputStream().use { o -> i.copyTo(o) } }
        return target
    }
}
