// Used by run.sh. Gives runIde the off-screen agent.
val agent: String = System.getenv("OFFSCREEN_AGENT")
rootProject {
    tasks.matching { it.name == "runIde" }.configureEach {
        this as JavaExec
        jvmArgs("-javaagent:$agent", "-Didea.trust.all.projects=true", "-Ddisable.android.first.run=true",
            "-Dide.show.tips.on.startup.default.value=false")
        // The build points this at a folder of its own, where nobody has answered the first-launch questions.
        doFirst {
            environment("ANDROID_USER_HOME", System.getenv("ANDROID_USER_HOME"))
            for (name in listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")) environment(name, System.getenv("OFFSCREEN_SDK"))
        }
        jvmArgs(System.getenv("OFFSCREEN_IDE_ARGS").orEmpty().split(" ").filter { it.isNotBlank() })
    }
}
