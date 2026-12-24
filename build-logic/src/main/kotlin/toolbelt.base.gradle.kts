import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import java.time.Duration

// Shared by every module, the root included.

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.intellij.platform.module")
}

group = rootProject.group
version = rootProject.version

val libs = the<VersionCatalogsExtension>().named("libs")

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        // Compile and test against the installed Android Studio, not a Maven artefact. It is the exact
        // build the plugin runs in, with Google's own patches and bundled plugins, and it ships
        // lib/testFramework.jar, so the test framework always matches the platform.
        local(androidStudio)
        testFramework(TestFrameworkType.Bundled)
    }
    testImplementation(libs.findLibrary("junit").get())
    testImplementation(libs.findLibrary("opentest4j").get())
}

intellijPlatform {
    // Instrumentation only serves Java @NotNull checks and .form files. This repo has neither.
    instrumentCode = false
}

kotlin {
    // Android Studio 2026.2 runs on Java 25.
    jvmToolchain(25)
    compilerOptions {
        languageVersion = KotlinVersion.KOTLIN_2_4
        apiVersion = KotlinVersion.KOTLIN_2_4
    }
}

tasks.test {
    // A test that waits for ever should fail the build, not block it.
    timeout = Duration.ofMinutes(10)
    // The Android plugin keeps per-project files here. Without this, tests litter ~/.android.
    environment("ANDROID_USER_HOME", layout.buildDirectory.dir("android-user-home").get().asFile.path)
}
