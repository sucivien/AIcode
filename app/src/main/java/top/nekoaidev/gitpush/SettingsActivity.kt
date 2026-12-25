package top.nekoaidev.gitpush

import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {

    private fun cb(id: Int) = findViewById<CheckBox>(id)
    private fun et(id: Int) = findViewById<EditText>(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = "推送设置"

        load(Prefs.load(this))

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            Prefs.save(this, collect())
            Toast.makeText(this, "设置已保存", Toast.LENGTH_SHORT).show()
            finish()
        }
        findViewById<Button>(R.id.btnReset).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("恢复默认")
                .setMessage("将清空本页所有设置（仓库地址、令牌等主界面内容不受影响），确定吗？")
                .setPositiveButton("确定") { _, _ -> load(Prefs.Config()) }
                .setNegativeButton("取消", null).show()
        }
    }

    private fun load(g: Prefs.Config) {
        cb(R.id.cbTemplateEnabled).isChecked = g.commitTemplateEnabled
        et(R.id.etTemplate).setText(g.commitTemplate)
        cb(R.id.cbAllowEmpty).isChecked = g.allowEmpty
        cb(R.id.cbAmend).isChecked = g.amend
        cb(R.id.cbDiffPreview).isChecked = g.diffPreview
        cb(R.id.cbAutoGc).isChecked = g.autoGc
        findViewById<Spinner>(R.id.spAddMode).setSelection(g.addMode.coerceIn(0, 2))
        cb(R.id.cbPullBeforePush).isChecked = g.pullBeforePush
        cb(R.id.cbPushTags).isChecked = g.pushTags
        et(R.id.etAutoTag).setText(g.autoTag)
        et(R.id.etRetry).setText(g.retryOnFail.toString())
        cb(R.id.cbMirror).isChecked = g.mirror
        et(R.id.etUserName).setText(g.defaultUserName)
        et(R.id.etUserEmail).setText(g.defaultUserEmail)
        cb(R.id.cbUseProxy).isChecked = g.useProxy
        et(R.id.etProxyUrl).setText(g.proxyUrl)
        et(R.id.etUpdateUrl).setText(g.updateUrl)
        cb(R.id.cbLogTimestamp).isChecked = g.logTimestamp
        cb(R.id.cbSaveLog).isChecked = g.saveLog
        cb(R.id.cbConfirmPush).isChecked = g.confirmPush
        cb(R.id.cbConfirmForce).isChecked = g.confirmForce
        cb(R.id.cbNotifyDone).isChecked = g.desktopNotify
        cb(R.id.cbPlaySound).isChecked = g.playSound
        cb(R.id.cbRememberPath).isChecked = g.rememberPath
        et(R.id.etLogMaxLines).setText(g.logMaxLines.toString())
        cb(R.id.cbAutoBuild).isChecked = g.autoBuild
        cb(R.id.cbAutoUnzip).isChecked = g.autoUnzip
        cb(R.id.cbDispatchWorkflow).isChecked = g.dispatchWorkflow
        cb(R.id.cbCreateRelease).isChecked = g.createRelease
        findViewById<Spinner>(R.id.spBuildType).setSelection(g.buildType.coerceIn(0, 1))
        findViewById<Spinner>(R.id.spBuildLang).setSelection(g.buildLang.coerceIn(0, 1))
        findViewById<Spinner>(R.id.spBuildFormat).setSelection(g.buildFormat.coerceIn(0, 4))
        et(R.id.etWorkflow).setText(g.workflowFile)
    }

    private fun collect(): Prefs.Config {
        val g = Prefs.load(this)
        g.commitTemplateEnabled = cb(R.id.cbTemplateEnabled).isChecked
        g.commitTemplate = et(R.id.etTemplate).text.toString()
        g.allowEmpty = cb(R.id.cbAllowEmpty).isChecked
        g.amend = cb(R.id.cbAmend).isChecked
        g.diffPreview = cb(R.id.cbDiffPreview).isChecked
        g.autoGc = cb(R.id.cbAutoGc).isChecked
        g.addMode = findViewById<Spinner>(R.id.spAddMode).selectedItemPosition
        g.pullBeforePush = cb(R.id.cbPullBeforePush).isChecked
        g.pushTags = cb(R.id.cbPushTags).isChecked
        g.autoTag = et(R.id.etAutoTag).text.toString().trim()
        g.retryOnFail = et(R.id.etRetry).text.toString().toIntOrNull()?.coerceIn(0, 10) ?: 0
        g.mirror = cb(R.id.cbMirror).isChecked
        g.defaultUserName = et(R.id.etUserName).text.toString().trim()
        g.defaultUserEmail = et(R.id.etUserEmail).text.toString().trim()
        g.useProxy = cb(R.id.cbUseProxy).isChecked
        g.proxyUrl = et(R.id.etProxyUrl).text.toString().trim()
        g.updateUrl = et(R.id.etUpdateUrl).text.toString().trim()
        g.logTimestamp = cb(R.id.cbLogTimestamp).isChecked
        g.saveLog = cb(R.id.cbSaveLog).isChecked
        g.confirmPush = cb(R.id.cbConfirmPush).isChecked
        g.confirmForce = cb(R.id.cbConfirmForce).isChecked
        g.desktopNotify = cb(R.id.cbNotifyDone).isChecked
        g.playSound = cb(R.id.cbPlaySound).isChecked
        g.rememberPath = cb(R.id.cbRememberPath).isChecked
        g.logMaxLines = et(R.id.etLogMaxLines).text.toString().toIntOrNull()?.coerceIn(50, 10000) ?: 1000
        g.autoBuild = cb(R.id.cbAutoBuild).isChecked
        g.autoUnzip = cb(R.id.cbAutoUnzip).isChecked
        g.dispatchWorkflow = cb(R.id.cbDispatchWorkflow).isChecked
        g.createRelease = cb(R.id.cbCreateRelease).isChecked
        g.buildType = findViewById<Spinner>(R.id.spBuildType).selectedItemPosition
        g.buildLang = findViewById<Spinner>(R.id.spBuildLang).selectedItemPosition
        g.buildFormat = findViewById<Spinner>(R.id.spBuildFormat).selectedItemPosition
        g.workflowFile = et(R.id.etWorkflow).text.toString().trim().ifBlank { "android-build.yml" }
        return g
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
