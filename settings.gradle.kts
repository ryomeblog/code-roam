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
    }
}

rootProject.name = "coderoam"

// Phase 0: 実機検証用プローブと、端末不要でテストできる純Kotlinのセットアップ契約。
// 本格UI（app/ と core/* の残り）は P0 合格後に追加する（ROADMAP.md）。
include(":core:setup")
include(":p0probe")
