import org.gradle.api.Project
import org.gradle.api.provider.Provider

/** The installed Android Studio that every module compiles, tests, runs and verifies against. */
val Project.androidStudio: Provider<String>
    get() = providers.gradleProperty("toolbelt.androidStudio")
        .orElse(providers.systemProperty("user.home").map { "$it/Applications/Android Studio.app" })
