package top.nekoaidev.gitpush

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var tvPath: TextView
    private lateinit var tvLog: TextView
    private lateinit var tvStatus: TextView
    private lateinit var etRepo: EditText
    private lateinit var etBranch: EditText
    private lateinit var etRemote: EditText
    private lateinit var etCommit: EditText
    private lateinit var etTokenUser: EditText
    private lateinit var etToken: EditText
    private lateinit var cbForce: CheckBox
    private lateinit var btnPush: Button
    private lateinit var logScroll: ScrollView

    private var cfg = Prefs.Config()
    private var pathUri: Uri? = null
    private var pathIsFile = false
    private var running = false
    private val logLines = ArrayList<String>()

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onPathPicked(uri, false)
    }
    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPathPicked(uri, true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvPath = findViewById(R.id.tvPath)
        tvLog = findViewById(R.id.tvLog)
        tvStatus = findViewById(R.id.tvStatus)
        etRepo = findViewById(R.id.etRepo)
        etBranch = findViewById(R.id.etBranch)
        etRemote = findViewById(R.id.etRemote)
        etCommit = findViewById(R.id.etCommit)
        etTokenUser = findViewById(R.id.etTokenUser)
        etToken = findViewById(R.id.etToken)
        cbForce = findViewById(R.id.cbForce)
        btnPush = findViewById(R.id.btnPush)
        logScroll = findViewById(R.id.logScroll)

        cfg = Prefs.load(this)
        etRepo.setText(cfg.remoteRepo)
        etBranch.setText(cfg.branch)
        etRemote.setText(cfg.remoteName)
        etCommit.setText(cfg.commitMsg)
        etTokenUser.setText(cfg.tokenUser)
        etToken.setText(cfg.token)
        cbForce.isChecked = cfg.forcePush

        findViewById<Button>(R.id.btnPickFolder).setOnClickListener {
            pickFolder.launch(null)
        }
        findViewById<Button>(R.id.btnPickFile).setOnClickListener {
            pickFile.launch(arrayOf("*/*"))
        }
        findViewById<Button>(R.id.btnUseWorkspace).setOnClickListener {
            pathUri = null
            pathIsFile = false
            cfg.lastPath = ""
            Prefs.save(this, cfg)
            updatePathLabel()
            appendLog("📂 已切换为应用内工作区（可先用「选择文件夹」把内容同步进来）")
        }
        btnPush.setOnClickListener { startPush() }

        restorePath()
        appendLog("欢迎使用 Git Push 安卓版 v1.0.0")
        appendLog("流程：选择目录 → 同步到私有工作区 → init / add / commit / remote / push")
        setStatus("就绪，请选择文件夹并填写仓库地址")
    }

    override fun onResume() {
        super.onResume()
        // 从设置页返回后重新读取配置
        cfg = Prefs.load(this)
    }

    private fun onPathPicked(uri: Uri, isFile: Boolean) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
            // 部分文件提供者不支持持久化授权，当前会话内仍可用
        }
        pathUri = uri
        pathIsFile = isFile
        cfg.lastPath = uri.toString()
        cfg.pathIsFile = isFile
        Prefs.save(this, cfg)
        updatePathLabel()
        appendLog(if (isFile) "📄 已选择单个文件" else "📂 已选择文件夹（推送前会同步到私有工作区）")
    }

    private fun restorePath() {
        if (cfg.rememberPath && cfg.lastPath.isNotBlank()) {
            val u = Uri.parse(cfg.lastPath)
            val granted = contentResolver.persistedUriPermissions.any { it.uri == u && it.isReadPermission() }
            if (granted) {
                pathUri = u
                pathIsFile = cfg.pathIsFile
            } else {
                appendLog("⚠️ 上次的目录授权已失效，请重新选择")
            }
        }
        updatePathLabel()
    }

    private fun updatePathLabel() {
        tvPath.text = if (pathUri == null) {
            "应用内工作区：${SafCopier.workspace(this).absolutePath}"
        } else {
            (if (pathIsFile) "📄 " else "📂 ") + Uri.decode(pathUri.toString()).takeLast(90)
        }
    }

    private fun setStatus(s: String) {
        tvStatus.text = s
    }

    private fun appendLog(text: String) {
        val prefix = if (cfg.logTimestamp) {
            SimpleDateFormat("[HH:mm:ss] ", Locale.getDefault()).format(Date())
        } else ""
        val line = prefix + text
        logLines.add(line)
        val max = cfg.logMaxLines.coerceAtLeast(50)
        while (logLines.size > max) logLines.removeAt(0)
        tvLog.text = logLines.joinToString("\n")
        logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        if (cfg.saveLog) {
            runCatching { File(filesDir, "GitPush.log").appendText(line + "\n") }
        }
    }

    private fun dialog(title: String, msg: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg)
            .setPositiveButton("确定", null).show()
    }

    private fun fillTemplate(tpl: String, branch: String): String {
        val now = Date()
        return tpl.replace("{date}", SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(now))
            .replace("{time}", SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(now))
            .replace("{branch}", branch)
    }

    private fun saveForm() {
        cfg.remoteRepo = etRepo.text.toString().trim()
        cfg.branch = etBranch.text.toString().trim().ifBlank { "main" }
        cfg.remoteName = etRemote.text.toString().trim().ifBlank { "origin" }
        cfg.commitMsg = etCommit.text.toString().trim()
        cfg.tokenUser = etTokenUser.text.toString().trim()
        cfg.token = etToken.text.toString()
        cfg.forcePush = cbForce.isChecked
        Prefs.save(this, cfg)
    }

    private fun startPush() {
        if (running) return
        saveForm()
        val repo = cfg.remoteRepo
        if (repo.isBlank()) {
            Toast.makeText(this, "请填写要 Push 的远程仓库地址", Toast.LENGTH_SHORT).show()
            return
        }
        val branch = cfg.branch
        val remote = cfg.remoteName
        val force = cfg.forcePush
        val commit = if (cfg.commitTemplateEnabled && cfg.commitTemplate.isNotBlank()) {
            fillTemplate(cfg.commitTemplate, branch)
        } else {
            cfg.commitMsg.ifBlank { "Auto push by Git Push工具" }
        }

        val go = Runnable { doPush(repo, branch, remote, force, commit) }
        when {
            force && cfg.confirmForce -> AlertDialog.Builder(this)
                .setTitle("强制推送确认")
                .setMessage("你勾选了强制推送（--force），这会覆盖远程历史，确定要继续吗？")
                .setPositiveButton("继续") { _, _ -> go.run() }
                .setNegativeButton("取消", null).show()
            cfg.confirmPush -> AlertDialog.Builder(this)
                .setTitle("确认推送")
                .setMessage("确定要推送当前的更改吗？")
                .setPositiveButton("推送") { _, _ -> go.run() }
                .setNegativeButton("取消", null).show()
            else -> go.run()
        }
    }

    private fun doPush(repo: String, branch: String, remote: String, force: Boolean, commit: String) {
        running = true
        btnPush.isEnabled = false
        setStatus("正在推送中…")
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = GitEngine(
                ctx = this@MainActivity,
                cfg = cfg,
                repoUrl = repo,
                branch = branch,
                remote = remote,
                commitMsg = commit,
                force = force,
                pathUri = pathUri,
                singleFile = pathIsFile,
                emit = { line -> runOnUiThread { appendLog(line) } },
                status = { s -> runOnUiThread { setStatus(s) } }
            ).run()
            if (ok && cfg.autoBuild && cfg.dispatchWorkflow) {
                val log: (String) -> Unit = { line -> runOnUiThread { appendLog(line) } }
                log("🔄 推送完成，通知 CI 开始构建…")
                BuildConfigurator.dispatch(this@MainActivity, cfg, branch, log)
            }
            withContext(Dispatchers.Main) {
                running = false
                btnPush.isEnabled = true
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "推送设置")
        menu.add(0, 2, 1, "使用说明")
        menu.add(0, 3, 2, "检查更新")
        menu.add(0, 4, 3, "导出日志")
        menu.add(0, 5, 4, "清空日志")
        menu.add(0, 6, 5, "关于")
        menu.add(0, 7, 6, "触发自动构建")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            1 -> {
                startActivity(Intent(this, SettingsActivity::class.java)); true
            }
            2 -> {
                dialog(
                    "使用说明",
                    "1. 点「选择文件夹」或「选择文件」授权本地内容；也可以用「应用内目录」直接用私有工作区。\n" +
                        "2. 填远程仓库地址、分支名（默认 main）、远程名（默认 origin）、提交信息。\n" +
                        "3. GitHub 请在「个人访问令牌」里填 PAT（或写成 https://<TOKEN>@github.com/用户/仓库.git）。\n" +
                        "4. 点「开始推送」，日志区会实时显示每一步。\n\n" +
                        "提示：Android 分区存储下，所选目录会先同步到应用私有工作区，再由 JGit 完成推送；不需要 root，也不需要安装 git。"
                ); true
            }
            3 -> { checkUpdate(); true }
            4 -> { shareLog(); true }
            5 -> { logLines.clear(); tvLog.text = ""; true }
            6 -> {
                dialog(
                    "关于",
                    "Git Push 工具 · 安卓版 v1.0.0\n\n" +
                        "参考 NekoAiDev/Git-Push 桌面版（Tkinter + git 命令）移植，使用 JGit 在 Android 上原生实现 Git 操作。\n\n" +
                        "本应用不采集、不上传任何设备信息；令牌仅保存在本机，且不会写入日志。"
                ); true
            }
            7 -> {
                saveForm()
                val log: (String) -> Unit = { line -> runOnUiThread { appendLog(line) } }
                log("🔄 手动触发自动构建…")
                lifecycleScope.launch(Dispatchers.IO) {
                    BuildConfigurator.dispatch(this@MainActivity, cfg, cfg.branch, log)
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun shareLog() {
        val f = File(filesDir, "GitPush.log")
        if (!f.exists() || f.length() == 0L) f.writeText(logLines.joinToString("\n"))
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(i, "导出运行日志"))
    }

    private fun checkUpdate() {
        val url = cfg.updateUrl
        if (url.isBlank()) {
            dialog("检查更新", "尚未配置更新地址，可在「推送设置」里填写 JSON 地址。")
            return
        }
        appendLog("🔄 正在检查更新…")
        lifecycleScope.launch(Dispatchers.IO) {
            val msg = try {
                val c = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("User-Agent", "GitPushAndroid/1.0")
                }
                val body = c.inputStream.bufferedReader().use { it.readText() }
                c.disconnect()
                val j = JSONObject(body)
                val ver = j.optString("tag_name", j.optString("version", "未知"))
                val notes = j.optString("body", j.optString("notes", ""))
                "最新版本：$ver\n\n${notes.take(600)}"
            } catch (e: Exception) {
                "检查更新失败：${e.message}"
            }
            withContext(Dispatchers.Main) {
                appendLog("🔄 $msg")
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("检查更新")
                    .setMessage(msg)
                    .setPositiveButton("确定", null)
                    .setNegativeButton("打开项目主页") { _, _ ->
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/NekoAiDev/Git-Push")))
                    }.show()
            }
        }
    }
}
