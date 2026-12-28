pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Maven Central 对 Robolectric 的大体积产物（android-all-instrumented、nativeruntime-dist-compat 等）
        // 实施严格按 IP 429 限流，优先从 Google 官方 Maven Central 镜像拉取，缺失时回退 mavenCentral()
        maven {
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
            content {
                includeGroup("org.robolectric")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "EasyTier"
include(":app")
