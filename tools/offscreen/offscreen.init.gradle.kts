// Used by run.sh. Gives runIde the off-screen agent.
val agent: String = System.getenv("OFFSCREEN_AGENT")
rootProject {
    tasks.matching { it.name == "runIde" }.configureEach {
        this as JavaExec
        jvmArgs("-javaagent:$agent", "-Didea.trust.all.projects=true", "-Ddisable.android.first.run=true",
            "-Dide.show.tips.on.startup.default.value=false")
        jvmArgs(System.getenv("OFFSCREEN_IDE_ARGS").orEmpty().split(" ").filter { it.isNotBlank() })
    }
}
