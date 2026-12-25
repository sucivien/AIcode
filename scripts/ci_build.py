#!/usr/bin/env python3
"""Git Push 安卓版 · CI 侧自动构建脚本

读取 build-config.json（或 workflow_dispatch 的环境变量），完成：
  自动解压 zip 源码包 → 语言裁剪 → Gradle 构建 → 生成 apk/aab/apks/xapk/apkm → 输出到 out/

仅在 GitHub Actions ubuntu runner 上运行，不依赖手机端。
"""
import json
import os
import re
import shutil
import subprocess
import sys
import urllib.request
import zipfile
from pathlib import Path

REPO = Path(os.getcwd()).resolve()
OUT = REPO / "out"
SOURCE = REPO / "_source"
TOOLS = REPO / "_tools"
BUNDLETOOL_VERSION = "1.17.2"
BUNDLETOOL_URL = (
    f"https://github.com/google/bundletool/releases/download/"
    f"{BUNDLETOOL_VERSION}/bundletool-all-{BUNDLETOOL_VERSION}.jar"
)

DEFAULTS = {
    "build_type": "debug",
    "language": "all",
    "format": "apk",
    "unzip_zip": True,
    "create_release": False,
}
VALID = {
    "build_type": {"debug", "release"},
    "language": {"all", "zh"},
    "format": {"apk", "aab", "apks", "xapk", "apkm"},
}


def log(msg):
    print(f"[ci-build] {msg}", flush=True)


def run(cmd, cwd=None, check=True):
    log("$ " + " ".join(str(x) for x in cmd))
    r = subprocess.run([str(x) for x in cmd], cwd=str(cwd) if cwd else None)
    if check and r.returncode != 0:
        raise RuntimeError(f"命令失败（{r.returncode}）：{cmd}")
    return r.returncode


def truthy(v):
    return str(v).strip().lower() in ("1", "true", "yes", "on")


def load_config():
    cfg = dict(DEFAULTS)
    f = REPO / "build-config.json"
    if f.exists():
        try:
            d = json.loads(f.read_text(encoding="utf-8"))
            for k in DEFAULTS:
                if k in d:
                    cfg[k] = d[k]
            log(f"读取 build-config.json：{cfg}")
        except Exception as e:
            log(f"build-config.json 解析失败，用默认值：{e}")
    envmap = {
        "build_type": "GP_BUILD_TYPE",
        "language": "GP_LANG",
        "format": "GP_FORMAT",
        "unzip_zip": "GP_UNZIP",
        "create_release": "GP_CREATE_RELEASE",
    }
    for k, e in envmap.items():
        v = os.environ.get(e, "").strip()
        if v:
            cfg[k] = v
    cfg["unzip_zip"] = truthy(cfg["unzip_zip"])
    cfg["create_release"] = truthy(cfg["create_release"])
    for k, allowed in VALID.items():
        if cfg[k] not in allowed:
            log(f"非法 {k}={cfg[k]}，回退为 {DEFAULTS[k]}")
            cfg[k] = DEFAULTS[k]
    log(f"最终构建参数：{cfg}")
    return cfg


def unzip_sources():
    """把仓库根及 _source 里的 zip 源码包解压到 _source，避免仓库里只有一个 zip。"""
    if SOURCE.exists():
        shutil.rmtree(SOURCE, ignore_errors=True)
    SOURCE.mkdir(parents=True, exist_ok=True)
    zips = [p for p in REPO.rglob("*.zip")
            if not any(part in (".git", "out", "_tools", "build") for part in p.relative_to(REPO).parts)]
    if not zips:
        log("未发现 zip 源码包")
        return
    for z in zips[:5]:
        log(f"解压源码包：{z.relative_to(REPO)}")
        target = SOURCE
        # 单个 zip 时直接摊开；多个时各自一个目录
        if len(zips) > 1:
            target = SOURCE / z.stem
            target.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(z) as zf:
            for info in zf.infolist():
                n = info.filename.replace("\\", "/")
                if info.is_dir() or n.startswith("__MACOSX") or "/.git/" in n or n.endswith("/.git"):
                    continue
                leaf = n.rsplit("/", 1)[-1]
                if leaf.startswith("."):
                    continue
                dest = (target / n).resolve()
                if not str(dest).startswith(str(target.resolve()) + os.sep):
                    continue  # 防 Zip Slip
                dest.parent.mkdir(parents=True, exist_ok=True)
                with zf.open(info) as src, open(dest, "wb") as out:
                    shutil.copyfileobj(src, out, 64 * 1024)
    # zip 里若只有一层工程目录（如 GitPushAndroid/），把内容提升到 _source 根
    top = list(SOURCE.iterdir())
    if len(top) == 1 and top[0].is_dir() and (
        (top[0] / "settings.gradle.kts").exists() or (top[0] / "settings.gradle").exists()
        or (top[0] / "app" / "build.gradle.kts").exists() or (top[0] / "app" / "build.gradle").exists()
    ):
        inner = top[0]
        for f in inner.iterdir():
            shutil.move(str(f), str(SOURCE / f.name))
        inner.rmdir()
        log("已剥掉 zip 的唯一顶层目录")


def find_project():
    """找 Gradle 工程根：优先 settings.gradle* + gradlew，其次 app/build.gradle*。"""
    candidates = []
    for base in (REPO, SOURCE):
        if not base.exists():
            continue
        candidates.append(base)
        candidates += [p for p in base.iterdir() if p.is_dir() and not p.name.startswith(".")]
        for d in base.iterdir():
            if d.is_dir() and not d.name.startswith("."):
                candidates += [p for p in d.iterdir() if p.is_dir() and not p.name.startswith(".")]
    seen = set()
    for p in candidates:
        if p in seen or not p.is_dir():
            continue
        seen.add(p)
        has_settings = (p / "settings.gradle.kts").exists() or (p / "settings.gradle").exists()
        has_app = (p / "app" / "build.gradle.kts").exists() or (p / "app" / "build.gradle").exists()
        if has_settings or has_app:
            log(f"找到 Gradle 工程：{p.relative_to(REPO)}")
            return p
    raise RuntimeError("没找到 Android Gradle 工程；请检查 zip 内容或把工程放在仓库根目录")


def ensure_wrapper(p):
    gw = p / "gradlew"
    if gw.exists():
        gw.chmod(0o755)
        return gw
    gradle = shutil.which("gradle")
    if not gradle:
        raise RuntimeError("工程缺 gradlew，且 runner 未安装 gradle")
    run([gradle, "wrapper", "--gradle-version", "8.2", "--distribution-type", "bin"], cwd=p)
    (p / "gradlew").chmod(0o755)
    return p / "gradlew"


def detect_app_info(p):
    """从 build.gradle* 里读 applicationId / versionCode / versionName，仅用于容器元数据。"""
    info = {"application_id": "unknown", "version_code": "1", "version_name": "1.0.0", "min_sdk": 26}
    for f in list(p.rglob("build.gradle.kts")) + list(p.rglob("build.gradle")):
        if "build/" in str(f):
            continue
        try:
            t = f.read_text(encoding="utf-8", errors="replace")
        except Exception:
            continue
        for key, pat in [
            ("application_id", r'applicationId\s*[= ]\s*["\']([^"\']+)'),
            ("application_id", r'namespace\s*=\s*["\']([^"\']+)'),
            ("version_code", r'versionCode\s*=\s*(\d+)'),
            ("version_name", r'versionName\s*=\s*["\']([^"\']+)'),
            ("min_sdk", r'minSdk\s*=\s*(\d+)'),
        ]:
            m = re.search(pat, t)
            if m and info[key] in ("unknown", "1", "1.0.0", 26):
                info[key] = m.group(1)
    return info


def patch_language_filter(p, langs):
    """给任意 Android 工程注入语言裁剪；本工程内置 -PgpLangs 支持则直接用属性。"""
    gradle_files = [f for f in list(p.rglob("build.gradle.kts")) + list(p.rglob("build.gradle"))
                    if "build/" not in str(f)]
    if any("gpLangs" in f.read_text(encoding="utf-8", errors="replace") for f in gradle_files):
        log("工程已内置 gpLangs 属性，使用 -PgpLangs")
        return ["-PgpLangs=" + ",".join(langs)]
    snippet_kts = '\n        // gitpush-lang-filter\n        resourceConfigurations.addAll(listOf(%s))\n' % (
        ", ".join('"%s"' % x for x in langs))
    snippet_groovy = '\n        // gitpush-lang-filter\n        resourceConfigurations += [%s]\n' % (
        ", ".join('"%s"' % x for x in langs))
    for f in gradle_files:
        try:
            t = f.read_text(encoding="utf-8")
        except Exception:
            continue
        if "gitpush-lang-filter" in t or "resourceConfigurations" in t:
            continue
        m = re.search(r"defaultConfig\s*\{", t)
        if not m:
            continue
        snippet = snippet_kts if f.suffix == ".kts" else snippet_groovy
        f.write_text(t[:m.end()] + snippet + t[m.end():], encoding="utf-8")
        log(f"已注入语言裁剪到 {f.relative_to(p)}：{langs}")
        return []
    log("未找到 defaultConfig 块，跳过语言裁剪（构建仍继续）")
    return []


def ensure_keystore():
    ks = TOOLS / "debug.keystore"
    if ks.exists():
        return ks
    TOOLS.mkdir(parents=True, exist_ok=True)
    run(["keytool", "-genkeypair", "-v", "-keystore", str(ks),
         "-storepass", "android", "-keypass", "android", "-alias", "androiddebugkey",
         "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
         "-dname", "CN=Android Debug,O=Android,C=US"], check=False)
    return ks


def download_bundletool():
    TOOLS.mkdir(parents=True, exist_ok=True)
    jar = TOOLS / f"bundletool-all-{BUNDLETOOL_VERSION}.jar"
    if not jar.exists():
        log(f"下载 bundletool {BUNDLETOOL_VERSION}")
        if shutil.which("curl"):
            r = subprocess.run(["curl", "-fsSL", "-o", str(jar), BUNDLETOOL_URL])
            if r.returncode != 0:
                jar.unlink(missing_ok=True)
        if not jar.exists():
            urllib.request.urlretrieve(BUNDLETOOL_URL, jar)
    return jar


def collect(ext, p, kind=None):
    """收集 app/build/outputs 下指定扩展名的产物，可按 debug/release 过滤。"""
    base = p / "app" / "build" / "outputs"
    if not base.exists():
        return []
    files = []
    for f in sorted(base.rglob("*." + ext)):
        s = str(f).lower()
        if kind and kind.lower() not in s and "unsigned" not in s:
            continue
        files.append(f)
    return files


def sign_if_unsigned(f, ks):
    """release 无签名配置时产出 *-unsigned.apk，用 apksigner 补签。"""
    if "unsigned" not in f.name:
        return f
    bt = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ""
    apksigner = shutil.which("apksigner")
    if not apksigner and bt:
        for cand in Path(bt).rglob("apksigner"):
            if cand.is_file():
                apksigner = str(cand)
                break
    if not apksigner:
        log("找不到 apksigner，产物保留未签名状态")
        return f
    signed = f.with_name(f.name.replace("-unsigned", ""))
    r = subprocess.run([apksigner, "sign", "--ks", str(ks), "--ks-pass", "pass:android",
                        "--ks-key-alias", "androiddebugkey", "--key-pass", "pass:android",
                        "--out", str(signed), str(f)])
    if r.returncode == 0:
        f.unlink(missing_ok=True)
        return signed
    log("apksigner 签名失败，保留原产物")
    return f


def build_apks(aab, ks, jar):
    out = OUT / (aab.stem + ".apks")
    run(["java", "-jar", str(jar), "build-apks",
         "--bundle=" + str(aab), "--output=" + str(out),
         "--ks=" + str(ks), "--ks-key-alias=androiddebugkey",
         "--ks-pass=pass:android", "--key-pass=pass:android"])
    return out


def apks_entries(apks):
    """取出 apks 容器里的所有 split apk，扁平化命名，返回 [(name, bytes)]。"""
    result, used = [], set()
    with zipfile.ZipFile(apks) as z:
        for info in z.infolist():
            if not info.filename.endswith(".apk"):
                continue
            name = Path(info.filename).name
            if name == "base-master.apk" or name.startswith("base-"):
                name = "base.apk" if name in ("base-master.apk", "base-master_2.apk") else name
            if name in used:
                name = f"{Path(info.filename).parent.name}_{name}"
            i = 1
            while name in used:
                name = f"{Path(info.filename).stem}_{i}.apk"
                i += 1
            used.add(name)
            result.append((name, z.read(info.filename)))
    return result


def make_container(fmt, apks, info):
    entries = apks_entries(apks)
    if not entries:
        raise RuntimeError("APKS 里没有 APK，无法生成容器")
    pkg, vc, vn = info["application_id"], str(info["version_code"]), info["version_name"]
    target = OUT / f"app-{vc}.{fmt}"
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as z:
        for name, data in entries:
            z.writestr(name, data)
        if fmt == "xapk":
            manifest = {
                "xapk_version": 2,
                "package_name": pkg,
                "name": "Git Push",
                "version_code": vc,
                "version_name": vn,
                "min_sdk_version": str(info["min_sdk"]),
                "split_apks": [{"id": n, "file": n} for n, _ in entries],
                "split_configs": [],
                "expansions": [],
                "total_size": sum(len(d) for _, d in entries),
            }
            z.writestr("manifest.json", json.dumps(manifest, ensure_ascii=False, indent=2))
        else:
            meta = {
                "pname": pkg,
                "versioncode": vc,
                "release_version": vn,
                "min_api": int(info["min_sdk"]),
                "arches": [],
                "apkm_version": 1,
                "note": "Git Push 安卓版生成的兼容容器，非 APKMirror 官方签名格式",
            }
            z.writestr("info.json", json.dumps(meta, ensure_ascii=False, indent=2))
    log(f"生成 {fmt.upper()} 容器：{target.name}（{len(entries)} 个 APK）")
    return target


def main():
    cfg = load_config()
    OUT.mkdir(parents=True, exist_ok=True)
    if cfg["unzip_zip"]:
        unzip_sources()
    p = find_project()
    gw = ensure_wrapper(p)
    info = detect_app_info(p)
    log(f"应用信息：{info}")

    args = []
    if cfg["language"] == "zh":
        args += patch_language_filter(p, ["zh", "zh-rCN"])
    btype = cfg["build_type"].capitalize()  # Debug / Release
    fmt = cfg["format"]

    if fmt == "apk":
        task = "assemble" + btype
    else:
        task = "bundle" + btype
    run([gw, "--no-daemon", "--stacktrace", task] + args, cwd=p)
    ks = ensure_keystore()

    produced = []
    if fmt == "apk":
        files = collect("apk", p, btype.lower()) or collect("apk", p)
        seen = set()
        for f in files:
            if f.name in seen:
                continue
            seen.add(f.name)
            g = OUT / f.name
            shutil.copyfile(f, g)
            produced.append(sign_if_unsigned(g, ks))
    else:
        aabs = collect("aab", p, btype.lower()) or collect("aab", p)
        if not aabs:
            raise RuntimeError("没找到 AAB 产物")
        aab = aabs[0]
        g = OUT / aab.name
        shutil.copyfile(aab, g)
        produced.append(g)
        if fmt == "aab":
            pass
        else:
            jar = download_bundletool()
            apks = build_apks(g, ks, jar)
            if fmt == "apks":
                produced.append(apks)
            else:
                produced.append(make_container(fmt, apks, info))
                apks.unlink(missing_ok=True)

    if not produced:
        raise RuntimeError("没有产出任何文件")

    summary = {
        "config": cfg,
        "app": info,
        "artifacts": [f.name for f in produced],
    }
    (OUT / "build-summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    if cfg["create_release"]:
        (OUT / "create_release.flag").write_text("1", encoding="utf-8")
    log("构建完成：" + ", ".join(f.name for f in produced))


if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        log(f"❌ 构建失败：{e}")
        sys.exit(1)
