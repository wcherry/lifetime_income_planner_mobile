enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "LifetimeIncomePlannerMobile"

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

include(":shared")
include(":composeApp")
