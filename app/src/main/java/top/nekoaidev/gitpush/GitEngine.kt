package top.nekoaidev.gitpush

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import java.io.File
import java.net.URI

/**
 * 对应桌面版 GitPushTool.do_push()：init → add → commit → remote → push。
 * 桌面版靠外部 git 命令 + subprocess；这里用纯 Java 的 JGit，因此无需 root / 无需安装 git。
 */
class GitEngine(
    private val ctx: Context,
    private val cfg: Prefs.Config,
    private val repoUrl: String,
    private val branch: String,
    private val remote: String,
    private val commitMsg: String,
    private val force: Boolean,
    private val pathUri: Uri?,
    private val singleFile: Boolean,
    private val emit: (String) -> Unit,
    private val status: (String) -> Unit
) {
    private val proxyKeys = arrayOf("http.proxyHost", "https.proxyHost", "http.proxyPort", "https.proxyPort")

    private fun parseRepo(): Pair<String, CredentialsProvider?> {
        var url = repoUrl.trim()
        var user = cfg.tokenUser.ifBlank { "oauth2" }
        var token = cfg.token
        try {
            val u = URI(url)
            val info = u.userInfo
            if (!info.isNullOrEmpty()) {
                val parts = info.split(":", limit = 2)
                if (parts.size == 2) {
                    user = parts[0]
                    token = parts[1]
                } else {
                    token = parts[0]
                }
                // 去掉 URL 中的凭证，避免 JGit 与日志里出现明文 token
                url = URI(u.scheme, null, u.host, u.port, u.path, u.query, u.fragment).toString()
            }
        } catch (_: Exception) {
            // 非法 URL 交给 JGit 自己报错
        }
        val cp = if (token.isNotBlank()) UsernamePasswordCredentialsProvider(user, token) else null
        return url to cp
    }

    private fun mask(s: String): String = try {
        val u = URI(s)
        if (u.userInfo.isNullOrEmpty()) s
        else URI(u.scheme, "***", u.host, u.port, u.path, u.query, u.fragment).toString()
    } catch (_: Exception) {
        s
    }

    private fun friendly(e: Throwable): String {
        val m = e.message ?: e.javaClass.simpleName
        return when {
            m.contains("not authorized", true) || m.contains("authentication", true) ->
                "认证失败，请检查访问令牌 / 用户名（GitHub 已不支持账号密码）"
            m.contains("not found", true) -> "远程仓库不存在或地址有误"
            m.contains("timed out", true) || m.contains("timeout", true) -> "网络超时，可尝试配置代理或重试"
            else -> m.take(300)
        }
    }

    private fun applyProxy(on: Boolean) {
        proxyKeys.forEach { System.clearProperty(it) }
        if (!on || !cfg.useProxy || cfg.proxyUrl.isBlank()) return
        try {
            val u = URI(cfg.proxyUrl.trim())
            val host = u.host ?: return
            val port = if (u.port > 0) u.port.toString() else "80"
            proxyKeys.forEach {
                System.setProperty(it, if (it.endsWith("Host")) host else port)
            }
            emit("🌐 已启用代理 $host:$port（仅作用于本次网络操作）")
        } catch (_: Exception) {
            emit("⚠️ 代理地址无效：${cfg.proxyUrl}")
        }
    }

    private fun beep(ok: Boolean) {
        runCatching {
            ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
                .startTone(if (ok) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_NACK, 180)
        }
    }

    private fun notify(ok: Boolean) {
        val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            mgr.createNotificationChannel(
                NotificationChannel("push_result", "推送结果", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val n = NotificationCompat.Builder(ctx, "push_result")
            .setSmallIcon(R.drawable.ic_stat_push)
            .setContentTitle(if (ok) "推送成功" else "推送失败")
            .setContentText(if (ok) "$branch → $remote 已完成" else "请打开应用查看运行日志")
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(1001, n) }
    }

    private fun addModeName(m: Int) = when (m) {
        1 -> "update"
        2 -> "selected"
        else -> "all"
    }

    fun run(): Boolean {
        val t0 = System.currentTimeMillis()
        val (url, cp) = parseRepo()
        emit("═".repeat(52))
        emit("🚀 开始推送 · 分支 <$branch> · 远程 <$remote>${if (force) " · 强制" else ""}")
        emit("   远程仓库 ：${mask(url)}")
        emit("   提交信息 ：$commitMsg")
        emit("   选项     ：add=${addModeName(cfg.addMode)} · 标签=${cfg.autoTag.ifBlank { "无" }} · pull=${cfg.pullBeforePush} · 重试=${cfg.retryOnFail}")
        emit("═".repeat(52))

        var git: Git? = null
        try {
            applyProxy(true)

            // 1) 把 SAF 目录同步到私有工作区；单文件则以所在目录为仓库根
            //    若选中的是 zip 且开启自动解压，则先解压成源码再推，避免仓库里只有一个 zip
            val ws: File
            var addTarget = "."
            var effectiveUri = pathUri
            var effectiveSingle = singleFile
            var justUnzipped = false
            val picked = pathUri
            if (cfg.autoBuild && cfg.autoUnzip && picked != null && singleFile &&
                BuildConfigurator.isZipUri(ctx, picked)
            ) {
                if (BuildConfigurator.unzipToWorkspace(ctx, picked, emit)) {
                    effectiveUri = null
                    effectiveSingle = false
                    justUnzipped = true
                }
            }
            when {
                effectiveUri == null -> {
                    ws = SafCopier.workspace(ctx)
                    // 刚从 zip 解压过就别再扫一次，否则会把刚解压的内容又清掉重来
                    if (cfg.autoBuild && cfg.autoUnzip && !justUnzipped) {
                        BuildConfigurator.unzipWorkspaceZips(ctx, ws, emit)
                    }
                    emit("📂 使用应用内工作区：${ws.absolutePath}")
                }
                effectiveSingle -> {
                    val p = SafCopier.syncSingleFile(ctx, effectiveUri!!, emit)
                    ws = p.first
                    addTarget = p.second
                }
                else -> ws = SafCopier.syncTree(ctx, effectiveUri!!, cfg.mirror, emit)
            }

            // 2) 是否已是 git 仓库（对应 rev-parse --is-inside-work-tree / git init）
            if (!File(ws, ".git").exists()) {
                emit("🔧 还不是 Git 仓库，正在 git init")
                git = Git.init().setDirectory(ws).call()
                runCatching { git!!.repository.updateRef("HEAD").link("refs/heads/$branch") }
                    .onFailure { emit("   checkout -B 跳过：${it.message}") }
            } else {
                emit("✅ 已经是 Git 仓库啦~")
                git = Git.open(ws)
                emit("   当前本地分支：${git!!.repository.branch ?: "(分离头指针 / 未知)"}")
            }
            val g = git!!

            // 3) 检查 / 自动配置 user 身份
            val conf = g.repository.config
            var name = conf.getString("user", null, "name") ?: ""
            var email = conf.getString("user", null, "email") ?: ""
            if (name.isBlank() || email.isBlank()) {
                if (cfg.defaultUserName.isNotBlank() || cfg.defaultUserEmail.isNotBlank()) {
                    emit("⚙️ 仓库未配置 user 身份，按「设置」自动写入默认身份")
                    if (cfg.defaultUserName.isNotBlank()) {
                        conf.setString("user", null, "name", cfg.defaultUserName)
                        name = cfg.defaultUserName
                    }
                    if (cfg.defaultUserEmail.isNotBlank()) {
                        conf.setString("user", null, "email", cfg.defaultUserEmail)
                        email = cfg.defaultUserEmail
                    }
                    conf.save()
                } else {
                    emit("⚠️ 未配置 user.name / user.email，将使用临时身份完成提交")
                }
            }
            if (name.isBlank()) name = "GitPush Android"
            if (email.isBlank()) email = "gitpush@localhost"
            emit("   user.name = $name / user.email = $email")

            // 4) 认证提示
            if (url.startsWith("https://") && cp == null) {
                emit("🔐 提示：未检测到凭证，若远程要求认证可能失败")
                emit("   可在主界面填写 PAT，或把地址写成 https://<TOKEN>@github.com/用户/仓库.git")
            }

            // 4.4) 下发自动构建配置：随本次 commit 一起推送，CI 读到即按参数构建
            if (cfg.autoBuild) {
                BuildConfigurator.writeConfig(ws, cfg)
                val o = BuildConfigurator.options(cfg)
                emit("⚙️ 已写入 build-config.json → ${o.type} / ${o.lang} / ${o.format}")
            }

            // 5) git add
            when (cfg.addMode) {
                0 -> {
                    // JGit 的 add 不像 git add -A 那样自动记录删除，需普通 add + update 两步
                    emit("➕ 添加所有改动（git add -A）")
                    g.add().addFilepattern(".").call()
                    g.add().setUpdate(true).addFilepattern(".").call()
                }
                1 -> {
                    emit("➕ 添加已跟踪文件的修改（git add -u）")
                    g.add().setUpdate(true).addFilepattern(".").call()
                }
                else -> {
                    emit("➕ 添加所选内容：$addTarget")
                    g.add().addFilepattern(if (addTarget == ".") "." else addTarget).call()
                }
            }

            // 4.5) 暂存区文件清单
            val staged = g.status().call()
            val stagedNames = (staged.added + staged.changed + staged.removed).toList()
            emit("📊 已暂存文件数：${stagedNames.size}")
            stagedNames.take(25).forEach { emit("   + $it") }
            if (stagedNames.size > 25) emit("   … 其余 ${stagedNames.size - 25} 个文件省略")

            // 4.6) 推送前改动概览
            if (cfg.diffPreview) {
                emit("🔍 推送前改动概览：")
                if (staged.modified.isNotEmpty()) emit("   修改 ${staged.modified.size} 个")
                if (staged.added.isNotEmpty()) emit("   新增 ${staged.added.size} 个")
                if (staged.removed.isNotEmpty()) emit("   删除 ${staged.removed.size} 个")
                if (staged.untracked.isNotEmpty()) emit("   未跟踪 ${staged.untracked.size} 个")
            }

            // 4.7) 提交前整理仓库
            if (cfg.autoGc) {
                emit("🧹 提交前自动整理仓库 (git gc --auto)")
                runCatching { g.gc().call() }.onFailure { emit("   gc 跳过：${it.message}") }
            }

            // 6) git commit
            val st = g.status().call()
            val needCommit = cfg.amend || st.hasUncommittedChanges() || cfg.allowEmpty
            if (needCommit) {
                if (!st.hasUncommittedChanges() && cfg.allowEmpty && !cfg.amend) {
                    emit("💡 没有新改动，但已开启「允许空提交」，仍创建空提交")
                }
                g.commit().setMessage(commitMsg)
                    .setAuthor(name, email)
                    .setCommitter(name, email)
                    .setAllowEmpty(cfg.allowEmpty)
                    .setAmend(cfg.amend)
                    .call()
                val head = g.repository.resolve("HEAD")
                emit("🆔 本次提交：${head?.name?.take(12) ?: "未知"}")
            } else {
                emit("💡 没有新的改动，跳过 commit")
            }

            // 7) git remote add / set-url
            conf.setString("remote", remote, "url", url)
            conf.save()
            emit("🔗 远程 $remote 地址：${mask(url)}")

            // 6.5) 确定要推送的本地 ref（对齐桌面版对 "src refspec main does not match any" 的修复）
            val locals = g.branchList().call().map { Repository.shortenRefName(it.name) }
            val headBranch = g.repository.branch
            val pushRef: String
            if (branch in locals) {
                pushRef = branch
            } else if (!headBranch.isNullOrBlank() && headBranch in locals) {
                pushRef = "$headBranch:$branch"
                emit("ℹ️ 本地没有名为 '$branch' 的分支，将把当前分支 '$headBranch' 推送到远程分支 '$branch'")
            } else {
                emit("⚠️ 本地不存在分支 '$branch'，也没有其他可推送的本地分支。")
                if (locals.isEmpty()) emit("   这看起来是个还没有任何提交的新仓库——请先添加文件再提交。")
                emit("   若为分支名填写错误，请修改「分支」后重试。")
                status("❌ 推送失败：本地无对应分支")
                return false
            }

            // 6.8) 推送前自动打标签（等价 git tag -f）
            if (cfg.autoTag.isNotBlank()) {
                emit("🏷️ 自动打标签：${cfg.autoTag}")
                runCatching { g.tagDelete().setTags(cfg.autoTag).call() }
                runCatching { g.tag().setName(cfg.autoTag).call() }
                    .onFailure { emit("   打标签失败：${it.message}") }
            }

            // 6.9) 推送前先拉取并变基
            if (cfg.pullBeforePush) {
                emit("⬇️ 推送前先拉取并变基（git pull --rebase）")
                runCatching {
                    val pc = g.pull().setRemote(remote).setRemoteBranchName(branch).setRebase(true)
                    cp?.let { pc.setCredentialsProvider(it) }
                    pc.call()
                }.onFailure { emit("   pull 未完成：${friendly(it)}（继续尝试推送）") }
            }

            // 7) git push（支持失败重试）
            val specs = mutableListOf(RefSpec(pushRef))
            if (cfg.pushTags) specs.add(RefSpec("refs/tags/*:refs/tags/*"))
            if (cfg.autoTag.isNotBlank()) {
                specs.add(RefSpec("refs/tags/${cfg.autoTag}:refs/tags/${cfg.autoTag}"))
            }
            emit("📤 推送命令：git push${if (force) " --force" else ""} -u $remote " +
                specs.joinToString(" ") { it.toString() })

            val attempts = 1 + cfg.retryOnFail.coerceAtLeast(0)
            var ok = false
            for (i in 1..attempts) {
                if (i > 1) emit("🔁 第 $i 次重试推送…")
                val r = runCatching {
                    val pc = g.push().setRemote(remote).setForce(force).setRefSpecs(*specs.toTypedArray())
                    cp?.let { pc.setCredentialsProvider(it) }
                    var bad = false
                    for (res in pc.call()) {
                        for (u in res.remoteUpdates) {
                            val s = u.status
                            emit("   ${u.remoteName}: $s${u.message?.let { " · $it" } ?: ""}")
                            if (s != RemoteRefUpdate.Status.OK && s != RemoteRefUpdate.Status.UP_TO_DATE) bad = true
                        }
                        if (res.messages.isNotBlank()) emit("   " + res.messages.trim())
                    }
                    !bad
                }
                r.onFailure { emit("❌ 推送异常：${friendly(it)}") }
                if (r.getOrDefault(false)) {
                    ok = true
                    break
                }
            }

            val secs = (System.currentTimeMillis() - t0) / 1000.0
            return if (ok) {
                emit("🎉 推送成功！总耗时 ${"%.2f".format(secs)}s")
                status("✅ 推送成功")
                if (cfg.playSound) beep(true)
                if (cfg.desktopNotify) notify(true)
                true
            } else {
                emit("⚠️ 推送失败，请查看上方日志找原因（多半是凭证或分支冲突）")
                emit("   若出现 REJECTED_NONFASTFORWARD / 历史不一致：勾一次「强制推送」重试，或关闭「推送前先拉取并变基」")
                status("❌ 推送失败")
                if (cfg.playSound) beep(false)
                if (cfg.desktopNotify) notify(false)
                false
            }
        } catch (e: Exception) {
            emit("❌ 发生异常：${friendly(e)}（${e.javaClass.simpleName}）")
            status("❌ 出错")
            return false
        } finally {
            applyProxy(false)
            runCatching { git?.close() }
        }
    }
}
