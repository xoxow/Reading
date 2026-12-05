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
        // MuPDF(fitz) 안드로이드 라이브러리 저장소
        maven("https://maven.ghostscript.com")
    }
}

rootProject.name = "Reading"
include(":app")
