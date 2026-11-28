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

// モジュール構成は docs/IMPLEMENTATION-PLAN.md §1
include(":core:setup")
include(":core:ssh")
include(":core:storage")
include(":core:terminal")
include(":core:files")
include(":core:git")
include(":core:preview")
include(":app")
include(":p0probe")
