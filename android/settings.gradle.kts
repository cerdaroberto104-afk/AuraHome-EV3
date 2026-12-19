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
    // El catálogo "libs" (gradle/libs.versions.toml) lo carga Gradle automáticamente.
    // NO agregar versionCatalogs { from(...) }: provoca "Multiple 'from' invocations".
}

rootProject.name = "HomeSecurity"
include(":app")