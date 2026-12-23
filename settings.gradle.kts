pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        // jadx usa smali-baksmali, pubblicato solo sul repository Maven di Google
        google()
    }
}
rootProject.name = "coscienza-desktop"
