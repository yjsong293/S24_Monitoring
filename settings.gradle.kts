pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") {
            // JitPack은 가끔 느리거나 실패하므로, 필요한 com.github.* 만 여기서 찾습니다
            content { includeGroupByRegex("com\\.github\\..*") }
        }
    }
}
rootProject.name = "S24Monitor"
include(":app")
