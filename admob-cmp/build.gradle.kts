// Modified by GarbageCan1024 from AdMob CMP 2.8.0 under Apache-2.0.
import org.gradle.api.publish.maven.MavenPublication
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.dokka")
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKmpLibrary)
    alias(libs.plugins.mavenPublish)
}

kotlin {
    android {
        namespace = "dev.avinya.ads.bundle"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
    }
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api(project(":admob-cmp-core"))
            api(project(":admob-cmp-compose"))
        }
    }
}

publishing {
    publications.named<MavenPublication>("kotlinMultiplatform") {
        pom.withXml(PromotePomDependenciesToCompileScope(providers.gradleProperty("GROUP").get(), setOf("admob-cmp-core", "admob-cmp-compose")))
    }
}

val verifyKotlinMultiplatformPomDependencyScopes = tasks.register<VerifyPomDependencyScopes>("verifyKotlinMultiplatformPomDependencyScopes") {
    group = "verification"
    description = "Verifies API dependencies retain compile scope in the root multiplatform POM."
    dependsOn("generatePomFileForKotlinMultiplatformPublication")

    pomFile.set(layout.buildDirectory.file("publications/kotlinMultiplatform/pom-default.xml"))
    groupId.set(providers.gradleProperty("GROUP"))
    expectedArtifactIds.set(setOf("admob-cmp-core", "admob-cmp-compose"))
}

tasks.named("check") {
    dependsOn(verifyKotlinMultiplatformPomDependencyScopes)
}

dokka {
    moduleName.set("admob-cmp")
    dokkaSourceSets.configureEach {
        documentedVisibilities.set(
            setOf(org.jetbrains.dokka.gradle.engine.parameters.VisibilityModifier.Public)
        )
        sourceLink {
            localDirectory.set(layout.projectDirectory)
            remoteUrl("https://github.com/GarbageCan1024/admob-compose-multiplatform/blob/gma-legacy-2.8.0/admob-cmp")
            remoteLineSuffix.set("#L")
        }
    }
}

// See admob-cmp-core/build.gradle.kts for why this is pinned explicitly. This
// module is an api-only facade, so its Dokka module page is a re-export index.
mavenPublishing {
    configure(
        com.vanniktech.maven.publish.KotlinMultiplatform(
            javadocJar = com.vanniktech.maven.publish.JavadocJar.Empty(),
            sourcesJar = com.vanniktech.maven.publish.SourcesJar.Sources(),
            androidVariantsToPublish = emptyList(),
        )
    )
}

apply(from = "../gradle/distribution-notices.gradle.kts")
