package top.nekoaidev.gitpush

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * 自动构建相关的"下单"逻辑：
 *  - 把 zip 源码包解压到私有工作区（这样推上去的是源码，不是一个 zip）
 *  - 生成 build-config.json 随本次 push 一起提交，CI 读到就按参数构建
 *  - 可选主动调用 GitHub workflow_dispatch 触发一次构建
 *
 * 真正的 Gradle 构建在 CI 上跑，手机端不执行编译。
 */
object BuildConfigurator {

    private val TYPES = arrayOf("debug", "release")
    private val LANGS = arrayOf("all", "zh")
    private val FORMATS = arrayOf("apk", "aab", "apks", "xapk", "apkm")

    data class Options(
        val enabled: Boolean,
        val type: String,
        val lang: String,
        val format: String,
        val unzip: Boolean,
        val createRelease: Boolean,
        val workflow: String
    )

    fun options(cfg: Prefs.Config) = Options(
        enabled = cfg.autoBuild,
        type = TYPES[cfg.buildType.coerceIn(0, 1)],
        lang = LANGS[cfg.buildLang.coerceIn(0, 1)],
        format = FORMATS[cfg.buildFormat.coerceIn(0, 4)],
        unzip = cfg.autoUnzip,
        createRelease = cfg.createRelease,
        workflow = cfg.workflowFile.ifBlank { "android-build.yml" }
    )

    /** 生成 build-config.json，返回文件内容（便于写日志）。 */
    fun writeConfig(ws: File, cfg: Prefs.Config): String {
        val o = options(cfg)
        val j = JSONObject().apply {
            put("version", 1)
            put("auto_build", o.enabled)
            put("build_type", o.type)
            put("language", o.lang)
            put("format", o.format)
            put("unzip_zip", o.unzip)
            put("create_release", o.createRelease)
            put("workflow", o.workflow)
            put("updated_at", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date()))
        }
        val text = j.toString(2)
        File(ws, "build-config.json").writeText(text)
        return text
    }

    fun isZipUri(ctx: Context, uri: Uri): Boolean {
        val n = runCatching { DocumentFile.fromSingleUri(ctx, uri)?.name }.getOrNull()
        return n?.endsWith(".zip", ignoreCase = true) == true
    }

    /**
     * 把选中的 zip 解压到工作区，并剥掉唯一的顶层目录。
     * 会清掉工作区里除 .git 之外的旧内容，避免上一次的源码残留。
     */
    fun unzipToWorkspace(ctx: Context, uri: Uri, emit: (String) -> Unit): Boolean {
        if (!isZipUri(ctx, uri)) return false
        val ws = SafCopier.workspace(ctx)
        val tmp = File(ctx.cacheDir, "gp_source.zip")
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tmp).use { out -> input.copyTo(out, 64 * 1024) }
        } ?: throw IllegalStateException("读取所选 zip 失败")

        emit("🗜 检测到 zip 源码包，推送前自动解压")
        extract(tmp, ws, emit)
        tmp.delete()
        return true
    }

    /** 应用内工作区里若还留着 zip 源码包，推送前也自动解压。 */
    fun unzipWorkspaceZips(ctx: Context, ws: File, emit: (String) -> Unit): Boolean {
        // 注意：filter 返回的是「可能为空的 List」，不是 null，不能用 ?: return false 兜底，
        // 否则空列表上调用 first() 会抛 NoSuchElementException: List is empty.
        val z = ws.listFiles()?.filter { it.isFile && it.name.endsWith(".zip", true) }
            ?.firstOrNull() ?: return false
        val tmp = File(ctx.cacheDir, "gp_source.zip")
        z.copyTo(tmp, overwrite = true)
        emit("🗜 工作区发现 ${z.name}，推送前自动解压")
        extract(tmp, ws, emit)
        tmp.delete()
        return true
    }

    /** 解压核心：清掉工作区旧内容（保留 .git）→ 解压 → 剥掉唯一顶层目录。 */
    private fun extract(tmp: File, ws: File, emit: (String) -> Unit) {
        ws.listFiles()?.forEach { if (it.name != ".git") it.deleteRecursively() }
        val stage = File(ws, "_extract")
        stage.mkdirs()

        var count = 0
        ZipInputStream(tmp.inputStream()).use { zis ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val e = zis.nextEntry ?: break
                val raw = e.name.replace('\\', '/')
                if (e.isDirectory || raw.startsWith("__MACOSX") || raw.contains("/.git/") ||
                    raw.endsWith("/.git") || raw == ".git"
                ) {
                    zis.closeEntry()
                    continue
                }
                val name = raw.substringAfterLast('/')
                if (name.startsWith(".") || name.endsWith(".zip")) {
                    zis.closeEntry()
                    continue
                }
                val dest = File(stage, raw)
                // 防 Zip Slip
                if (!dest.canonicalPath.startsWith(stage.canonicalPath + File.separator)) {
                    zis.closeEntry()
                    continue
                }
                dest.parentFile?.mkdirs()
                FileOutputStream(dest).use { out ->
                    while (true) {
                        val n = zis.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
                count++
                zis.closeEntry()
            }
        }

        // 若 zip 内只有一层目录（如 GitPushAndroid/），把内容提升到工作区根
        val top = stage.listFiles()
        val root = if (top != null && top.size == 1 && top[0].isDirectory) top[0] else stage
        root.listFiles()?.forEach { f ->
            val target = File(ws, f.name)
            if (target.exists()) target.deleteRecursively()
            if (f.isDirectory) f.copyRecursively(target, overwrite = true) else f.copyTo(target, overwrite = true)
        }
        stage.deleteRecursively()
        emit("📦 已解压 $count 个文件到 ${ws.absolutePath}（跳过 .git / 隐藏文件 / 嵌套 zip）")
    }

    private fun parseGitHubRepo(url: String): Pair<String, String>? {
        val s = url.trim()
        val m = Regex("github\\.com[:/]([^/]+)/([^/]+?)(?:\\.git)?/?$", RegexOption.IGNORE_CASE)
            .find(s) ?: return null
        return m.groupValues[1] to m.groupValues[2].removeSuffix(".git")
    }

    /** 主动触发 workflow_dispatch；需要 PAT 带 workflow 权限，返回给用户的日志文本。 */
    fun dispatch(ctx: Context, cfg: Prefs.Config, branch: String, emit: (String) -> Unit): Boolean {
        val token = cfg.token
        if (token.isBlank()) {
            emit("⏭ 未主动触发 CI（缺少令牌，build-config.json 随 push 已能触发构建）")
            return false
        }
        val (owner, repo) = parseGitHubRepo(cfg.remoteRepo) ?: run {
            emit("⏭ 仓库不是 github.com 地址，跳过主动触发（build-config.json 仍在本次提交里）")
            return false
        }
        val o = options(cfg)
        val body = JSONObject().apply {
            put("ref", branch)
            put("inputs", JSONObject().apply {
                put("build_type", o.type)
                put("language", o.lang)
                put("format", o.format)
                put("unzip_zip", o.unzip.toString())
                put("create_release", o.createRelease.toString())
            })
        }.toString()

        return try {
            val c = (URL("https://api.github.com/repos/$owner/$repo/actions/workflows/${o.workflow}/dispatches")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 10000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("Content-Type", "application/json")
            }
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val err = if (code >= 400) c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty() else ""
            c.disconnect()
            if (code == 204 || code == 201 || code == 200) {
                emit("✅ 已触发 GitHub Actions：${o.workflow}（${o.type} / ${o.lang} / ${o.format}）")
                true
            } else {
                emit("⚠️ 触发 CI 失败（HTTP $code）：${err.take(200)}")
                false
            }
        } catch (e: Exception) {
            emit("⚠️ 触发 CI 异常：${e.message}")
            false
        }
    }
}
