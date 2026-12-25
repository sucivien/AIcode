package top.nekoaidev.gitpush

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileOutputStream

/**
 * Android 分区存储下，JGit 需要 java.io.File，无法直接操作 content:// Uri。
 * 因此把用户通过 SAF 授权的目录/文件同步到应用私有工作区，再由 GitEngine 处理。
 */
object SafCopier {

    fun workspace(ctx: Context): File = File(ctx.filesDir, "workspace").apply { mkdirs() }

    private fun safeName(n: String?) = n?.replace('/', '_')?.replace('\\', '_')

    fun syncTree(ctx: Context, tree: Uri, mirror: Boolean, emit: (String) -> Unit): File {
        val ws = workspace(ctx)
        val root = DocumentFile.fromTreeUri(ctx, tree)
            ?: throw IllegalStateException("无法访问所选目录，请重新授权")
        val copied = HashSet<String>()
        var count = 0

        fun walk(dir: DocumentFile, rel: String) {
            for (doc in dir.listFiles()) {
                val name = safeName(doc.name) ?: continue
                if (name == ".git" && doc.isDirectory) continue
                val r = if (rel.isEmpty()) name else "$rel/$name"
                if (doc.isDirectory) {
                    File(ws, r).mkdirs()
                    walk(doc, r)
                } else if (doc.isFile) {
                    val dest = File(ws, r)
                    dest.parentFile?.mkdirs()
                    ctx.contentResolver.openInputStream(doc.uri)?.use { input ->
                        FileOutputStream(dest).use { out -> input.copyTo(out, 64 * 1024) }
                    } ?: throw IllegalStateException("读取文件失败：$r")
                    copied.add(r)
                    count++
                    if (count % 20 == 0) emit("   …已同步 $count 个文件")
                }
            }
        }
        walk(root, "")
        emit("📂 仓库目录：${ws.absolutePath}（同步 $count 个文件）")
        if (mirror) prune(ws, copied, emit)
        return ws
    }

    /** 镜像同步：清掉工作区里源目录已不存在的文件，让 git add -A 能记录删除。 */
    private fun prune(ws: File, keep: Set<String>, emit: (String) -> Unit) {
        var removed = 0
        fun walk(dir: File, rel: String) {
            dir.listFiles()?.forEach { f ->
                val r = if (rel.isEmpty()) f.name else "$rel/${f.name}"
                if (f.isDirectory) {
                    if (r == ".git" || r.startsWith(".git/")) return@forEach
                    walk(f, r)
                    if (f.listFiles()?.isEmpty() == true) {
                        f.delete()
                        removed++
                    }
                } else if (r !in keep) {
                    f.delete()
                    removed++
                }
            }
        }
        walk(ws, "")
        if (removed > 0) emit("🧹 镜像同步：清理 $removed 个已不存在的条目")
    }

    fun syncSingleFile(ctx: Context, uri: Uri, emit: (String) -> Unit): Pair<File, String> {
        val ws = workspace(ctx)
        val doc = DocumentFile.fromSingleUri(ctx, uri)
        val name = safeName(doc?.name) ?: "file_${System.currentTimeMillis()}"
        val dest = File(ws, name)
        dest.parentFile?.mkdirs()
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { out -> input.copyTo(out, 64 * 1024) }
        } ?: throw IllegalStateException("读取所选文件失败")
        emit("📄 检测到单个文件，仓库目录：${ws.absolutePath}，只推送 $name")
        return ws to name
    }
}
