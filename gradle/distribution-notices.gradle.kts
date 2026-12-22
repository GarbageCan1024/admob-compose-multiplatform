// Applied to the three SDK projects and the separate Gradle plugin build.
val distributionRoot = projectDir.parentFile
val noticeFiles = listOf("LICENSE", "NOTICE").map { distributionRoot.resolve(it) }
val noticePath = "META-INF/${project.name}"

// Scope the paths to the module so apps can package multiple SDK artifacts.
tasks.withType<Zip>().configureEach {
    // Leave the outer Maven Central deployment ZIP untouched.
    val texts = noticeFiles
    from(archiveExtension.map { extension ->
        if (extension in setOf("jar", "aar", "klib")) texts else emptyList()
    }) { into(noticePath) }
}
