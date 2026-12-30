import java.io.File
import org.gradle.api.Project
import org.gradle.api.provider.Provider

/** The installed Android Studio that every module compiles, tests, runs and verifies against. */
val Project.androidStudio: Provider<String>
    get() = providers.gradleProperty("toolbelt.androidStudio")
        .orElse(providers.systemProperty("user.home").map(::installedStudio))

/** The folder in it that holds `lib` and `plugins`. */
val Project.androidStudioHome: Provider<String>
    get() = androidStudio.map { if (File(it, "Contents").isDirectory) "$it/Contents" else it }

/** Where the installers and the installation guide put it, on macOS and then on Linux. */
private fun installedStudio(home: String): String {
    val places = listOf(
        "$home/Applications/Android Studio.app",
        "/Applications/Android Studio.app",
        "$home/android-studio",
        "/opt/android-studio",
        "/usr/local/android-studio",
    )
    return places.firstOrNull { File(it).isDirectory }
        ?: error("Android Studio isn't in ${places.joinToString()}. Add -Ptoolbelt.androidStudio=\"/path/to/it\".")
}
