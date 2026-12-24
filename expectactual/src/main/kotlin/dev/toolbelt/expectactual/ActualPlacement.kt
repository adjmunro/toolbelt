package dev.toolbelt.expectactual

import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import org.jetbrains.jps.model.java.JavaSourceRootProperties
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.jps.model.module.JpsModuleSourceRootType
import org.jetbrains.kotlin.config.SourceKotlinRootType
import org.jetbrains.kotlin.config.TestSourceKotlinRootType
import org.jetbrains.kotlin.idea.base.externalSystem.KotlinBuildSystemFacade
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/** Works out where missing actuals go. Needs a read action in smart mode, off the EDT. */
internal class ActualPlacement(private val project: Project) {
    private val use = HashMap<SourceSet, Int>()

    /**
     * The fewest source sets that cover [Coverage.missing] without reaching a target that has its actual.
     * One that already holds actuals beats one that is merely wider, so iosMain and macosMain win over an
     * unused nativeMain.
     */
    fun sourceSetsFor(coverage: Coverage): List<SourceSet> {
        val missing = coverage.missing.toMutableSet()
        val candidates = coverage.sourceSet.actualSourceSets.filter { it.targets.isNotEmpty() && missing.containsAll(it.targets) }
            .sortedWith(
                compareByDescending<SourceSet> { usage(it) }
                    .thenByDescending { it.targets.size }
                    .thenByDescending { it.above.size }
                    .thenBy { it.name },
            )
        val chosen = mutableListOf<SourceSet>()
        for (candidate in candidates) {
            // Overlapping source sets would give a target two actuals.
            if (missing.containsAll(candidate.targets)) {
                chosen += candidate
                missing -= candidate.targets.toSet()
            }
        }
        return chosen.sortedBy { it.name }
    }

    /** 2 if it has actuals, 1 if it has a source folder on disk, else 0. */
    private fun usage(sourceSet: SourceSet): Int = use.getOrPut(sourceSet) {
        when {
            filesWithWord(project, "actual", scopeOf(project, listOf(sourceSet))).any { it.hasActuals() } -> 2
            ModuleRootManager.getInstance(sourceSet.module).sourceRoots.any { it.children.isNotEmpty() } -> 1
            else -> 0
        }
    }

    /** The file for an actual of [expect] in [target], or null if the source set has no known source folder. */
    fun fileFor(expect: KtNamedDeclaration, expectSourceSet: SourceSet, target: SourceSet): ActualFile? {
        val expectFile = expect.containingKtFile
        val pairs = pairsIn(expectSourceSet, target)
        // The file that already has actuals for this expect file, if they share a package.
        pairs.filter { it.expectFile == expectFile.virtualFile }.groupingBy { it.actualFile }.eachCount().maxByOrNull { it.value }?.key
            ?.takeIf { ktFile(it)?.packageFqName == expectFile.packageFqName }
            ?.let { return ActualFile(it.parent.path, it.name) }

        val root = sourceRootOf(target) ?: return null
        val name = template(expectSourceSet, target, pairs).replace("%s", expectFile.virtualFile.nameWithoutExtension) + ".kt"
        val folder = folderOf(expectFile)
        return ActualFile(if (folder.isEmpty()) root else "$root/$folder", name)
    }

    /** `%s.android`, `%s`, `Android%s`: how this source set names its actual files, else how its siblings do. */
    private fun template(expectSourceSet: SourceSet, target: SourceSet, own: List<Pair>): String {
        own.mapNotNull { it.template() }.mostCommon()?.let { return it }
        val siblings = expectSourceSet.below.filter { it != target }.associateWith { sibling ->
            pairsIn(expectSourceSet, sibling).mapNotNull { it.template() }.toSet()
        }
        siblings.flatMap { (sibling, templates) -> templates.mapNotNull { it.rename(sibling.shortName, target.shortName) } }
            .mostCommon()?.let { return it }
        // A name that doesn't mention its source set, such as PlatformImpl.kt, is a convention once two use it.
        return siblings.values.flatten().groupingBy { it }.eachCount().filterValues { it > 1 }.maxByOrNull { it.value }?.key
            ?: "%s.${target.shortName}"
    }

    private fun String.rename(from: String, to: String): String? {
        val capital = from.replaceFirstChar(Char::uppercase)
        return when {
            this == "%s" -> this
            contains(from) -> replace(from, to)
            contains(capital) -> replace(capital, to.replaceFirstChar(Char::uppercase))
            else -> null
        }
    }

    private class Pair(val expectFile: VirtualFile, val actualFile: VirtualFile) {
        fun template(): String? {
            val expectName = expectFile.nameWithoutExtension
            val actualName = actualFile.nameWithoutExtension
            return if (expectName in actualName) actualName.replaceFirst(expectName, "%s") else null
        }
    }

    private val pairs = HashMap<kotlin.Pair<SourceSet, SourceSet>, List<Pair>>()

    /** Expect files and the files their actuals are in, matched by name only. A sample is enough to see the convention. */
    private fun pairsIn(expectSourceSet: SourceSet, target: SourceSet): List<Pair> = pairs.getOrPut(expectSourceSet to target) {
        val scope = scopeOf(project, listOf(target))
        val actualFiles = filesWithWord(project, "actual", scope).take(SAMPLE)
        val expectScope = scopeOf(project, listOf(expectSourceSet))
        val actualNames = actualFiles.flatMap { file ->
            ktFile(file)?.declarations.orEmpty().filter { it.isActual() }.mapNotNull { (it as? KtNamedDeclaration)?.fqName }.map { it to file }
        }.groupBy({ it.first }, { it.second })
        if (actualNames.isEmpty()) return@getOrPut emptyList()
        filesWithWord(project, "expect", expectScope).flatMap { expectFile ->
            ktFile(expectFile)?.declarations.orEmpty().filter { it.isExpect() }
                .flatMap { actualNames[(it as? KtNamedDeclaration)?.fqName].orEmpty() }
                .map { Pair(expectFile, it) }
        }
    }

    /** `a/b` for a file in `src/commonMain/kotlin/a/b`. */
    private fun folderOf(file: KtFile): String {
        val folder = file.virtualFile.parent
        val root = ProjectFileIndex.getInstance(project).getSourceRootForFile(folder)
        return root?.let { VfsUtilCore.getRelativePath(folder, it) } ?: file.packageFqName.asString().replace('.', '/')
    }

    /** The folder may not exist yet. */
    private fun sourceRootOf(sourceSet: SourceSet): String? {
        val folders = ModuleRootManager.getInstance(sourceSet.module).contentEntries.flatMap { it.sourceFolders.toList() }
            .filter { it.rootType in SOURCE_TYPES }
            .filter { (it.jpsElement.properties as? JavaSourceRootProperties)?.isForGeneratedSources != true }
            .map { VfsUtilCore.urlToPath(it.url) }
        return folders.maxByOrNull { path ->
            (if (path.contains("/${sourceSet.name}/")) 2 else 0) + (if (path.endsWith("/kotlin")) 1 else 0)
        } ?: declaredSourceRoot(sourceSet)
    }

    /**
     * Gradle's own list, for a source set whose folder isn't in the project model yet. The facade is internal
     * API, but it is the only place that keeps source folders that don't exist on disk.
     */
    private fun declaredSourceRoot(sourceSet: SourceSet): String? {
        val folders = KotlinBuildSystemFacade.getInstance().findSourceSet(sourceSet.module)?.sourceDirectories.orEmpty()
        return (folders.firstOrNull { it.endsWith("kotlin") } ?: folders.firstOrNull())?.toString()?.replace('\\', '/')
    }

    private fun VirtualFile.hasActuals(): Boolean = ktFile(this)?.declarations.orEmpty().any { it.isActual() }

    private fun ktFile(file: VirtualFile): KtFile? = PsiManager.getInstance(project).findFile(file) as? KtFile

    private fun List<String>.mostCommon(): String? = groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

    companion object {
        private const val SAMPLE = 50
        private val SOURCE_TYPES: Set<JpsModuleSourceRootType<*>> = setOf(
            JavaSourceRootType.SOURCE, JavaSourceRootType.TEST_SOURCE, SourceKotlinRootType, TestSourceKotlinRootType,
        )

        fun sourceSetOf(expect: KtNamedDeclaration): SourceSet? =
            SourceSetGraph.get(expect.project)[ModuleUtilCore.findModuleForPsiElement(expect)]
    }
}

/** Where a stub goes. Neither the folder nor the file has to exist. */
internal data class ActualFile(val folder: String, val name: String)
