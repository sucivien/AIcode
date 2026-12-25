package top.nekoaidev.gitpush

import android.content.Context

/**
 * 对应桌面版 git_push_tool.py 中 _load_settings / _save_settings 的配置项。
 * 使用 SharedPreferences 落地，字段名与原版保持一致便于对照。
 */
object Prefs {
    private const val NAME = "gitpush_settings"

    data class Config(
        var remoteRepo: String = "",
        var branch: String = "main",
        var remoteName: String = "origin",
        var commitMsg: String = "Auto push by Git Push工具",
        var forcePush: Boolean = false,
        var lastPath: String = "",
        var pathIsFile: Boolean = false,
        var tokenUser: String = "",
        var token: String = "",
        var commitTemplateEnabled: Boolean = false,
        var commitTemplate: String = "Auto push {date} {time}",
        var allowEmpty: Boolean = false,
        var amend: Boolean = false,
        var diffPreview: Boolean = false,
        var autoGc: Boolean = false,
        var addMode: Int = 0,            // 0=all(-A) 1=update(-u) 2=selected
        var pullBeforePush: Boolean = false,
        var pushTags: Boolean = false,
        var autoTag: String = "",
        var retryOnFail: Int = 0,
        var mirror: Boolean = true,
        var defaultUserName: String = "",
        var defaultUserEmail: String = "",
        var useProxy: Boolean = false,
        var proxyUrl: String = "",
        var updateUrl: String = "https://api.github.com/repos/NekoAiDev/Git-Push/releases/latest",
        var logTimestamp: Boolean = true,
        var saveLog: Boolean = false,
        var logMaxLines: Int = 1000,
        var confirmPush: Boolean = false,
        var confirmForce: Boolean = true,
        var desktopNotify: Boolean = false,
        var playSound: Boolean = false,
        var rememberPath: Boolean = true,
        // ---- 自动构建（配置随 push 下发，由 CI 执行）----
        var autoBuild: Boolean = true,
        var buildType: Int = 0,          // 0=debug 1=release
        var buildLang: Int = 0,          // 0=全部语言 1=仅中文
        var buildFormat: Int = 0,        // 0=apk 1=aab 2=apks 3=xapk 4=apkm
        var autoUnzip: Boolean = true,   // 推送前自动解压 zip 源码包
        var dispatchWorkflow: Boolean = false, // 推送后主动触发 workflow_dispatch
        var createRelease: Boolean = false,    // 构建产物发布到 GitHub Release
        var workflowFile: String = "android-build.yml"
    )

    private fun sp(c: Context) = c.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun load(c: Context): Config {
        val s = sp(c)
        val d = Config()
        return Config(
            remoteRepo = s.getString("remoteRepo", d.remoteRepo) ?: d.remoteRepo,
            branch = s.getString("branch", d.branch) ?: d.branch,
            remoteName = s.getString("remoteName", d.remoteName) ?: d.remoteName,
            commitMsg = s.getString("commitMsg", d.commitMsg) ?: d.commitMsg,
            forcePush = s.getBoolean("forcePush", d.forcePush),
            lastPath = s.getString("lastPath", d.lastPath) ?: d.lastPath,
            pathIsFile = s.getBoolean("pathIsFile", d.pathIsFile),
            tokenUser = s.getString("tokenUser", d.tokenUser) ?: d.tokenUser,
            token = s.getString("token", d.token) ?: d.token,
            commitTemplateEnabled = s.getBoolean("commitTemplateEnabled", d.commitTemplateEnabled),
            commitTemplate = s.getString("commitTemplate", d.commitTemplate) ?: d.commitTemplate,
            allowEmpty = s.getBoolean("allowEmpty", d.allowEmpty),
            amend = s.getBoolean("amend", d.amend),
            diffPreview = s.getBoolean("diffPreview", d.diffPreview),
            autoGc = s.getBoolean("autoGc", d.autoGc),
            addMode = s.getInt("addMode", d.addMode),
            pullBeforePush = s.getBoolean("pullBeforePush", d.pullBeforePush),
            pushTags = s.getBoolean("pushTags", d.pushTags),
            autoTag = s.getString("autoTag", d.autoTag) ?: d.autoTag,
            retryOnFail = s.getInt("retryOnFail", d.retryOnFail),
            mirror = s.getBoolean("mirror", d.mirror),
            defaultUserName = s.getString("defaultUserName", d.defaultUserName) ?: d.defaultUserName,
            defaultUserEmail = s.getString("defaultUserEmail", d.defaultUserEmail) ?: d.defaultUserEmail,
            useProxy = s.getBoolean("useProxy", d.useProxy),
            proxyUrl = s.getString("proxyUrl", d.proxyUrl) ?: d.proxyUrl,
            updateUrl = s.getString("updateUrl", d.updateUrl) ?: d.updateUrl,
            logTimestamp = s.getBoolean("logTimestamp", d.logTimestamp),
            saveLog = s.getBoolean("saveLog", d.saveLog),
            logMaxLines = s.getInt("logMaxLines", d.logMaxLines),
            confirmPush = s.getBoolean("confirmPush", d.confirmPush),
            confirmForce = s.getBoolean("confirmForce", d.confirmForce),
            desktopNotify = s.getBoolean("desktopNotify", d.desktopNotify),
            playSound = s.getBoolean("playSound", d.playSound),
            rememberPath = s.getBoolean("rememberPath", d.rememberPath),
            autoBuild = s.getBoolean("autoBuild", d.autoBuild),
            buildType = s.getInt("buildType", d.buildType),
            buildLang = s.getInt("buildLang", d.buildLang),
            buildFormat = s.getInt("buildFormat", d.buildFormat),
            autoUnzip = s.getBoolean("autoUnzip", d.autoUnzip),
            dispatchWorkflow = s.getBoolean("dispatchWorkflow", d.dispatchWorkflow),
            createRelease = s.getBoolean("createRelease", d.createRelease),
            workflowFile = s.getString("workflowFile", d.workflowFile) ?: d.workflowFile
        )
    }

    fun save(c: Context, g: Config) {
        sp(c).edit().apply {
            putString("remoteRepo", g.remoteRepo)
            putString("branch", g.branch)
            putString("remoteName", g.remoteName)
            putString("commitMsg", g.commitMsg)
            putBoolean("forcePush", g.forcePush)
            putString("lastPath", g.lastPath)
            putBoolean("pathIsFile", g.pathIsFile)
            putString("tokenUser", g.tokenUser)
            putString("token", g.token)
            putBoolean("commitTemplateEnabled", g.commitTemplateEnabled)
            putString("commitTemplate", g.commitTemplate)
            putBoolean("allowEmpty", g.allowEmpty)
            putBoolean("amend", g.amend)
            putBoolean("diffPreview", g.diffPreview)
            putBoolean("autoGc", g.autoGc)
            putInt("addMode", g.addMode)
            putBoolean("pullBeforePush", g.pullBeforePush)
            putBoolean("pushTags", g.pushTags)
            putString("autoTag", g.autoTag)
            putInt("retryOnFail", g.retryOnFail)
            putBoolean("mirror", g.mirror)
            putString("defaultUserName", g.defaultUserName)
            putString("defaultUserEmail", g.defaultUserEmail)
            putBoolean("useProxy", g.useProxy)
            putString("proxyUrl", g.proxyUrl)
            putString("updateUrl", g.updateUrl)
            putBoolean("logTimestamp", g.logTimestamp)
            putBoolean("saveLog", g.saveLog)
            putInt("logMaxLines", g.logMaxLines)
            putBoolean("confirmPush", g.confirmPush)
            putBoolean("confirmForce", g.confirmForce)
            putBoolean("desktopNotify", g.desktopNotify)
            putBoolean("playSound", g.playSound)
            putBoolean("rememberPath", g.rememberPath)
            putBoolean("autoBuild", g.autoBuild)
            putInt("buildType", g.buildType)
            putInt("buildLang", g.buildLang)
            putInt("buildFormat", g.buildFormat)
            putBoolean("autoUnzip", g.autoUnzip)
            putBoolean("dispatchWorkflow", g.dispatchWorkflow)
            putBoolean("createRelease", g.createRelease)
            putString("workflowFile", g.workflowFile)
        }.apply()
    }
}
