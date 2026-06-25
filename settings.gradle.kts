pluginManagement {
    repositories {
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        google()
        mavenCentral()
        gradlePluginPortal()
        // 荣耀 SDK Maven 仓库
        maven { url = uri("https://developer.hihonor.com/repo/") }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
        // 高德地图 Maven 仓库
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        // 荣耀 SDK Maven 仓库
        maven { url = uri("https://developer.hihonor.com/repo/") }
        // 华为 HMS Core Maven 仓库
        maven { url = uri("https://developer.huawei.com/repo/") }
    }
}

rootProject.name = "ChatApp"
include(":app")
include(":annotations")
include(":ksp-processor")