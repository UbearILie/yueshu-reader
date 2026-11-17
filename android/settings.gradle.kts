pluginManagement {
    // 本地构建临时镜像（腾讯云）；原始配置备份在 _tools/android-build/settings.gradle.kts.orig
    val mirror = "https://mirrors.cloud.tencent.com/nexus/repository/maven-public/"
    repositories {
        maven { url = uri(mirror) }
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    val mirror = "https://mirrors.cloud.tencent.com/nexus/repository/maven-public/"
    repositories {
        maven { url = uri(mirror) }
    }
}

rootProject.name = "ReaderApp"
include(":app")
