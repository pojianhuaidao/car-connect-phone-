import org.gradle.kotlin.dsl.maven
import org.gradle.kotlin.dsl.repositories

include(":app", ":contract")

// ★ HiCar 第三种连接方式：直接以 composite build 引入 OpenHC（AGPL-3.0）的协议核心与安卓适配层。
//   子模块固定在 third_party/openhc（v0.3.0 提交），升级时改 submodule 指针即可。
//   OpenHC 自己带 AGP/Kotlin 版本声明，由它的 included build 独立解析，不影响本项目的 AGP。
includeBuild("../third_party/openhc") {
    dependencySubstitution {
        substitute(module("com.qplay:openhc-platform")).using(project(":platform"))
        substitute(module("com.qplay:openhc-session")).using(project(":core:session"))
    }
}


rootProject.name = "MiAuto"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()

        maven {
            url = uri("https://jitpack.io")
        }
    }
}
