plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "top.nekoaidev.gitpush"
    compileSdk = 34

    defaultConfig {
        applicationId = "top.nekoaidev.gitpush"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"

        // 自动构建：CI 通过 -PgpLangs=zh,zh-rCN 只保留中文资源（留空=全部语言）
        val gpLangs = (project.findProperty("gpLangs") as? String).orEmpty()
        val langs = gpLangs.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (langs.isNotEmpty()) resourceConfigurations.addAll(langs)
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // 纯 Java 实现的 Git，Android 上不需要外部 git 可执行文件
    implementation("org.eclipse.jgit:org.eclipse.jgit:5.13.3.202401111512-r")
    implementation("org.slf4j:slf4j-api:1.7.36")
    implementation("org.slf4j:slf4j-simple:1.7.36")

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
}
