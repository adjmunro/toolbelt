import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel

// The root project: packages every module into one plugin, runs it and verifies it.

plugins {
    id("toolbelt.base")
    id("org.jetbrains.intellij.platform")
}

dependencies {
    intellijPlatform {
        pluginVerifier()
    }
}

intellijPlatform {
    // This would start the IDE on every build, only to index option labels for the Settings search.
    buildSearchableOptions = false

    pluginConfiguration {
        ideaVersion {
            sinceBuild = "262"
            // No upper limit.
            untilBuild = provider { null }
        }
    }

    pluginVerification {
        ides {
            local(androidStudio)
        }
        failureLevel = listOf(
            FailureLevel.COMPATIBILITY_PROBLEMS,
            FailureLevel.INVALID_PLUGIN,
            FailureLevel.MISSING_DEPENDENCIES,
            FailureLevel.NOT_DYNAMIC,
        )
    }
}

tasks.test {
    // PluginXmlTest checks that plugin.xml includes every feature in settings.gradle.kts. The others are shared code.
    systemProperty("toolbelt.features", (subprojects.map { it.name } - setOf("core", "gradlemodel", "canvas")).sorted().joinToString(","))
}

tasks.runIde {
    // Keeps the sandbox IDE out of ~/.android.
    environment("ANDROID_USER_HOME", layout.projectDirectory.dir(".intellijPlatform/android-user-home").asFile.path)
}
