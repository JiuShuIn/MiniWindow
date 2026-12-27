pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Compile-only Xposed API repositories (never packaged into runtime APKs).
        for (source in listOf("https://api.xposed.info", "https://maven.aliyun.com/repository/public")) {
            maven(source) { content { includeModule("de.robv.android.xposed", "api") } }
        }
    }
}

rootProject.name = "MiniWindow"
include(":app", ":window-core", ":platform-contracts", ":blur-compose")
