pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

// The modules pin jvmToolchain(17), and machines whose only JDKs are 21/25 (this one, or Android
// Studio's bundled JBR) otherwise fail at configuration time before compiling anything.
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "MediaGuardian"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(":app")
include(":core:common")
include(":core:storage")
include(":core:data")
include(":core:designsystem")
include(":feature:filemanager")
include(":feature:media")
