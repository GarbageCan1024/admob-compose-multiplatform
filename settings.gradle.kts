// Modified by GarbageCan1024 from AdMob CMP 2.8.0 under Apache-2.0.
rootProject.name = "AdmobCMP"

val consumePublishedAdmobCmp =
    providers.gradleProperty("admobCmpConsumePublished")
        .map(String::toBoolean)
        .getOrElse(false)

pluginManagement {
    includeBuild("admob-cmp-gradle-plugin")
    repositories {
        val consumePublished = providers.gradleProperty("admobCmpConsumePublished")
            .map(String::toBoolean)
            .getOrElse(false)
        if (consumePublished) {
            exclusiveContent {
                forRepository { mavenLocal() }
                filter {
                    includeGroup("io.github.garbagecan1024.admob-cmp")
                    includeModule("io.github.garbagecan1024", "admob-cmp-gradle-plugin")
                }
            }
        }
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        if (consumePublishedAdmobCmp) {
            exclusiveContent {
                forRepository {
                    mavenLocal()
                }
                filter {
                    includeModuleByRegex("io[.]github[.]garbagecan1024", "admob-cmp(-.*)?")
                }
            }
        }
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

include(":androidApp")
include(":desktopApp")
include(":shared")
include(":webApp")
include(":admob-cmp")
include(":admob-cmp-core")
include(":admob-cmp-compose")
include(":showcase")

