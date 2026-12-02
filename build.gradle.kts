import io.gitlab.arturbosch.detekt.Detekt

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.detekt)
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
    source.setFrom(
        files(
            subprojects.map { it.file("src/main/java") } +
                subprojects.map { it.file("src/main/kotlin") }
        )
    )
}

tasks.withType<Detekt>().configureEach {
    jvmTarget = "17"
    reports {
        html.required.set(true)
        xml.required.set(false)
        txt.required.set(false)
    }
}

val forbiddenGmsGroups = listOf(
    "com.google.android.gms",
    "com.google.firebase",
    "com.google.android.play",
)

tasks.register("verifyNoGms") {
    group = "verification"
    description = "Verifies that no module depends on Google Play Services, Firebase, or Play Core."

    doLast {
        val violations = mutableListOf<String>()
        val targetConfigs = setOf(
            "compileClasspath",
            "runtimeClasspath",
            "debugCompileClasspath",
            "debugRuntimeClasspath",
            "releaseCompileClasspath",
            "releaseRuntimeClasspath",
        )

        subprojects.forEach { subproject ->
            subproject.configurations
                .filter { it.name in targetConfigs && it.isCanBeResolved }
                .forEach { config ->
                    val resolved = config.incoming.resolutionResult.allComponents
                    resolved.forEach componentLoop@{ component ->
                        val id = component.moduleVersion ?: return@componentLoop
                        if (forbiddenGmsGroups.any { prefix -> id.group.startsWith(prefix) }) {
                            violations += "${subproject.path} [${config.name}] -> ${id.group}:${id.name}:${id.version}"
                        }
                    }
                }
        }

        if (violations.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("GMS-FREE CHECK FAILED! Prohibited dependencies detected:")
                    violations.distinct().sorted().forEach { appendLine("  - $it") }
                }
            )
        }
        logger.lifecycle("GMS-free verification passed across ${subprojects.size} modules.")
    }
}
