# Git Push 工具 · 安卓版

参考 `NekoAiDev/Git-Push` 桌面版（Tkinter + 外部 git 命令）移植的原生 Android App。
打开后选择本地文件夹或文件、填写远程仓库地址，点击按钮即可自动完成 **init → add → commit → remote → push**，并实时显示运行日志。

桌面版依赖本机安装 git 并调用 `subprocess`；Android 上既没有系统 git，分区存储也不允许直接把 `content://` 交给 git，因此本工程改用 **JGit（纯 Java Git 实现）+ SAF 文件选择器 + 应用私有工作区**，无需 root、无需 Termux、无需安装 git。

## 功能对照

| 桌面版 | 安卓版 |
| --- | --- |
| 选择文件夹 / 单个文件 | SAF 目录树 / 单文件授权，另有「应用内目录」模式 |
| `git init` / `checkout -B` | `Git.init()` + 把 HEAD 链接到目标分支 |
| `git add -A` / `-u` / 指定路径 | JGit 两次 add（普通 + update）等价 `-A`；`setUpdate(true)` 等价 `-u` |
| `git commit` / `--amend` / `--allow-empty` | `CommitCommand.setAmend / setAllowEmpty` |
| `git remote add/set-url` | 写 `StoredConfig` 的 `remote.<name>.url` |
| `git push -u --force` + 失败重试 | `PushCommand` + `RefSpec` + 重试循环，含 `src refspec` 分支兜底逻辑 |
| `git pull --rebase`、`git gc --auto`、`git tag -f` | `PullCommand.setRebase`、`Git.gc()`、`TagDeleteCommand` + `TagCommand` |
| HTTPS 地址内嵌 TOKEN | 支持 URL 内嵌令牌 + 独立「令牌」输入框，日志自动脱敏 |
| 提交模板、代理、默认身份、diff 预览、日志存档、通知、提示音 | 设置页对应开关；检查更新改为读取可配置 JSON |
| 自替换 exe 的自动更新 | Android 不允许自替换，改为展示版本信息 + 跳转项目主页 |
| 匿名设备统计上报 | **不实现**，本应用不采集、不上传设备信息 |

## 构建

- Android Studio（新版，自带 JDK 17）+ Android SDK 34
- 用 AS 打开 `GitPushAndroid` 目录 → `Sync Project with Gradle Files` → `Build > Build APK(s)`；或命令行 `./gradlew assembleDebug`（首次可在 AS 的 Terminal 执行 `gradle wrapper` 生成 gradlew）
- 产物：`app/build/outputs/apk/debug/app-debug.apk`
- 关键依赖：`org.eclipse.jgit:org.eclipse.jgit:5.13.3.202401111512-r`（Android 兼容的稳定分支）、`slf4j-api/slf4j-simple`、`androidx.documentfile`、`kotlinx-coroutines-android`
- minSdk 26（Android 8.0+），targetSdk 34

## 使用

1. 首次打开点「选择文件夹」授权要推送的目录（或「选择文件」只推一个文件）。内容会同步到 `/data/data/top.nekoaidev.gitpush/files/workspace`。开启「镜像同步」时，源目录里删掉的文件也会在工作区删除，这样 `git add -A` 能记录删除。
2. 填远程仓库地址、分支名（默认 main）、远程名（默认 origin）、提交信息。
3. GitHub 需在「个人访问令牌」填 PAT（勾选 `repo` 权限），用户名可留空；也可以直接写 `https://<TOKEN>@github.com/用户/仓库.git`。令牌不会出现在日志里。
4. 点「🚀 开始推送」，底部日志区实时显示每一步；菜单里可导出日志、检查更新、打开设置。

## 自动构建（zip 解压 + 可选参数 + 多种产物格式）

手机端**不能跑 Gradle**（没有 JVM/SDK），所以「自动构建」拆成两段：

- **App 端「下单」**：选 zip 时推送前自动解压成源码（不再把 zip 推上去）；推送时生成 `build-config.json` 随 commit 一起提交，可选再调 `workflow_dispatch` 主动触发。
- **CI 端「干活」**：GitHub Actions 读配置 → 解压仓库里的 zip → 语言裁剪 → Gradle 构建 → 产出指定格式 → 上传 Artifact / 可选 Release。

### 部署（只需做一次）

把工程里的 `.github/workflows/android-build.yml` 和 `scripts/ci_build.py` 复制到**要推送的目标仓库根目录**（保持相同路径）。之后在 App 的「推送设置 → 自动构建」里选参数即可。若 zip 解压后工程正好在仓库根，workflow 天然就在根，无需额外复制。

### 可选参数

| 选项 | 取值 | 实现 |
| --- | --- | --- |
| 构建类型 | debug / release | `assembleDebug` / `bundleDebug`、`assembleRelease` / `bundleRelease`；release 无签名配置时用 CI 生成的 keystore 补签 |
| 语言 | 全部 / 仅中文 | `resourceConfigurations.addAll(listOf("zh","zh-rCN"))`，工程内置 `-PgpLangs` 时直接传属性 |
| 产物 | apk / aab / apks / xapk / apkm | 见下 |
| 自动解压 zip | 开 / 关 | App 端解压 + CI 端兜底解压 |
| 发布 Release | 开 / 关 | `gh release create`，同时总是上传 Actions Artifact |
| 主动触发 | 开 / 关 | `POST /repos/{owner}/{repo}/actions/workflows/{file}/dispatches`，需 PAT 带 `workflow` 权限 |

### 各格式说明

- **APK**：`assemble{Debug,Release}` 产物，系统安装器可直接装。
- **AAB**：`bundle{Debug,Release}` 产物，应用商店发布格式，**不能直接安装**。
- **APKS**：`bundletool build-apks` 从 AAB 生成的 APK 集（zip，含 `toc.pb` 与 split APK），SAI / APKMirror Installer 可装。
- **XAPK**：APKPure 的 zip 容器，这里生成 `xapk_version=2` 的 `manifest.json` + 从 APKS 取出的 base/split APK；不含 OBB（本项目无扩展数据文件）。用 XAPK 安装器或手动 `adb install-multiple` 安装。
- **APKM**：APKMirror 的私有格式，**官方规范未公开**。这里生成的是「兼容容器」：`info.json` + base/split APK，能被常见第三方安装器解析，但**不保证 APKMirror 官方 Installer 校验通过**（官方包还带签名元数据）。若必须官方兼容，建议改用 APKS。

> XAPK/APKM/APKS 都是「一个 zip 装多个 split APK」，Android 系统自带安装器不认，需要 SAI、APKMirror Installer、X-Installer 之类工具。

### 触发方式

1. 默认：App 推送 `build-config.json` → workflow 的 `push` 路径触发 → 按配置构建（用 `GITHUB_TOKEN`，PAT 不需要 workflow 权限）。
2. 在 GitHub Actions 页面手动 `Run workflow` 选参数。
3. App 菜单「触发自动构建」，或设置里开「推送后主动触发」（PAT 需 `repo` + `workflow` 权限）。

构建参数与产物清单写在 `out/build-summary.json`，产物在 Actions 的 Artifacts 里下载。

## 代码结构

```
app/src/main/java/top/nekoaidev/gitpush/
├── MainActivity.kt     主界面、SAF 选择、日志、菜单、检查更新
├── SettingsActivity.kt 设置页（对应桌面版 _load_settings 的配置项）
├── Prefs.kt            SharedPreferences 配置模型
├── SafCopier.kt        SAF Uri → 私有工作区同步 / 镜像清理
├── BuildConfigurator.kt zip 解压、build-config.json 下发、workflow_dispatch
└── GitEngine.kt        核心推送流程（对应 do_push）
.github/workflows/android-build.yml   CI 自动构建工作流（复制到目标仓库根）
scripts/ci_build.py                  参数化构建脚本：解压 / 裁剪 / 打包 / 多格式产物
```

## 已知限制

- 不支持 SSH 协议（桌面版本身也主要面向 HTTPS + TOKEN）；如需 SSH 可自行接入 `org.eclipse.jgit.ssh.apache` 与密钥管理。
- JGit 不执行 git hooks，所以桌面版的 `--no-verify` 无对应项；`--gpg-sign` 在 5.13 也不移植。
- 代理通过 JVM 系统属性作用于本次网络操作，仅对 HTTP/HTTPS 传输生效。
- 令牌保存在本机 SharedPreferences（未加密），日志已脱敏；高安全场景建议改用 `EncryptedSharedPreferences` 或每次输入不保存。
- 所选目录是复制到私有工作区后推送，不是原地操作外部目录；应用卸载会清除工作区（含 `.git`），远程不受影响。
- 自动构建依赖 GitHub Actions，需目标仓库启用 Actions 且 `contents: write` 权限；其他平台（Gitee 等）需自行改写 workflow。
- APKM 为兼容容器而非 APKMirror 官方格式；XAPK 不带 OBB；AAB 不能直接安装。

## 许可

参考项目归属 NekoAiDev 组织（见原仓库 LICENSE）；本移植工程为学习用途的独立实现，未包含原项目的 exe、证书、更新服务与统计上报代码。JGit 使用 Eclipse Distribution License。
