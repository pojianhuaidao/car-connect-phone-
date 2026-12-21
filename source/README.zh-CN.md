# MiAuto — Android 工程

车机端 Android 工程。功能、连接方式与安装/升级说明见[仓库根目录 README](../README.md)。

## 构建

需要 JDK 21 与 Android SDK（`ANDROID_HOME` 或 `source/local.properties`）：

```bash
./gradlew assembleGithubDebug
./gradlew assembleGithubRelease
```

产物位于 `app/build/outputs/apk/github/{debug,release}/`。

- `github` flavor：`minSdk 16`，即 Releases 中发布的包。
- `playstore` flavor：`minSdk 21`。

发布签名配置在 `key.properties`，签名文件本身不入库。
