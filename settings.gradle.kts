pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://jitpack.io")
            content { includeGroup("com.github.xgouchet") }
        }
    }
}

rootProject.name = "SugarWear"
include(
    ":core-model",
    ":cgm-protocol",
    ":wear-protocol",
    ":wear-storage",
    ":ui-shared",
    ":complications",
    ":app-sugarwear",
    ":watchfaces:vigil",
    ":watchfaces:apex",
    ":watchfaces:orbit",
    ":watchfaces:aapsv4",
    ":watchfaces:axis",
    ":watchfaces:pulse",
    ":watchfaces:atlas",
    ":watchfaces:aktiv",
    ":watchfaces:tinte",
    ":watchfaces:ultraanalog",
    ":tools:maintenance",
)
