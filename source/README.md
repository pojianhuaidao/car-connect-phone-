# MiAuto — Android project

The head-unit Android project. For features, connection modes and install/upgrade notes see the [repository README](../README.md).

## Build

Requires JDK 21 and the Android SDK (`ANDROID_HOME` or `source/local.properties`):

```bash
./gradlew assembleGithubDebug
./gradlew assembleGithubRelease
```

Builds are produced in `app/build/outputs/apk/github/{debug,release}/`.

- `github` flavor: `minSdk 16`, the build published in Releases.
- `playstore` flavor: `minSdk 21`.

Signing for release builds is configured in `key.properties`; the keystore itself is not stored in this repository.
