package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.vfs.VirtualFile

/** Directories with a build script, leaving out other builds and anything generated. */
fun moduleDirectories(root: VirtualFile, depth: Int = 4): Sequence<VirtualFile> = sequence {
    if (depth == 0) return@sequence
    for (dir in root.children) {
        ProgressManager.checkCanceled()
        val name = dir.name
        if (!dir.isDirectory || name.startsWith(".") || name in SKIPPED_DIRECTORIES) continue
        if (settingsFileIn(dir) != null) continue
        if (dir.findChild("build.gradle.kts") != null || dir.findChild("build.gradle") != null) yield(dir)
        yieldAll(moduleDirectories(dir, depth - 1))
    }
}

private val SKIPPED_DIRECTORIES = setOf("build", "src", "buildSrc", "node_modules", "gradle")
