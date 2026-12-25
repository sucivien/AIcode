# JGit 内部通过反射创建部分 transport / FS 实现，release 混淆时保留
-keep class org.eclipse.jgit.** { *; }
-keep interface org.eclipse.jgit.** { *; }
-dontwarn org.eclipse.jgit.**
-dontwarn org.slf4j.**
