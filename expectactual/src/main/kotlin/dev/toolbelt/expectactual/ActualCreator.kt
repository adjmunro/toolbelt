package dev.toolbelt.expectactual

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.psi.createSmartPointer
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.renderer.render

/** Creates every missing actual of some expects in one undoable step. */
internal class ActualCreator(private val project: Project) {
    class Plan(val sourceSet: String, val file: ActualFile, val packageName: FqName, val stub: ActualStub, val near: VirtualFile)

    /** Needs a read action in smart mode, off the EDT. */
    fun plan(expects: List<KtNamedDeclaration>): List<Plan> {
        val placement = ActualPlacement(project)
        return expects.flatMap { expect ->
            val coverage = coverageOf(expect.containingKtFile).firstOrNull { it.declaration == expect } ?: return@flatMap emptyList()
            placement.sourceSetsFor(coverage).mapNotNull { target ->
                val file = placement.fileFor(expect, coverage.sourceSet, target) ?: return@mapNotNull null
                val stub = ActualStubWriter(forJvm = target.targets.any { it.isJvm }).write(expect)
                Plan(target.name, file, expect.containingKtFile.packageFqName, stub, expect.containingFile.virtualFile)
            }
        }
    }

    /** On the EDT. Opens the first stub. */
    fun create(plans: List<Plan>) {
        if (plans.isEmpty()) return
        val created = WriteCommandAction.writeCommandAction(project).withName(NAME).compute<List<SmartPsiElementPointer<KtDeclaration>>, Throwable> {
            plans.map { add(it) }
        }
        val first = created.firstOrNull()?.element ?: return
        OpenFileDescriptor(project, first.containingFile.virtualFile, first.textOffset).navigate(true)
    }

    private fun add(plan: Plan): SmartPsiElementPointer<KtDeclaration> {
        val file = findOrCreateFile(plan)
        val factory = KtPsiFactory(project)
        val existing = file.importDirectives.mapNotNull { it.importPath }
        for (path in plan.stub.imports.filter { it !in existing }) addImport(file, factory.createImportDirective(path), factory)

        file.add(factory.createNewLine(if (file.declarations.isEmpty() && file.packageDirective?.text.isNullOrEmpty()) 1 else 2))
        val declaration = file.add(factory.createDeclaration<KtDeclaration>(plan.stub.text)) as KtDeclaration
        return (CodeStyleManager.getInstance(project).reformat(declaration) as KtDeclaration).createSmartPointer()
    }

    private fun addImport(file: KtFile, directive: KtImportDirective, factory: KtPsiFactory) {
        val list = file.importList
        if (list != null && list.imports.isNotEmpty()) {
            list.add(factory.createNewLine())
            list.add(directive)
        } else {
            val template = factory.createFile("package a\n\n${directive.text}\n").importList!!
            if (list != null) list.replace(template) else file.addAfter(template, file.packageDirective)
        }
    }

    /** A file of that name in another package can't be used, so count up as the IDE's own fix does. */
    private fun findOrCreateFile(plan: Plan): KtFile {
        val folder = createFolder(plan)
        val directory = PsiManager.getInstance(project).findDirectory(folder) ?: error("No folder $folder")
        val base = plan.file.name.removeSuffix(".kt")
        for (number in 0..MAX_FILES) {
            val name = if (number == 0) "$base.kt" else "$base$number.kt"
            val existing = directory.findFile(name)
            if (existing is KtFile && existing.packageFqName == plan.packageName) return existing
            if (existing == null) {
                val header = if (plan.packageName.isRoot) "" else "package ${plan.packageName.render()}\n"
                val file = PsiFileFactory.getInstance(project).createFileFromText(name, KotlinFileType.INSTANCE, header)
                return directory.add(file) as KtFile
            }
        }
        error("Every name like $base is taken in $folder")
    }

    private fun createFolder(plan: Plan): VirtualFile {
        // The expect file's own file system, which is the local one outside tests.
        val fileSystem = plan.near.fileSystem
        var path = plan.file.folder
        val missing = ArrayDeque<String>()
        while (true) {
            val existing = if (fileSystem is LocalFileSystem) fileSystem.refreshAndFindFileByPath(path) else fileSystem.findFileByPath(path)
            if (existing != null) return if (missing.isEmpty()) existing else VfsUtil.createDirectoryIfMissing(existing, missing.joinToString("/"))
            missing.addFirst(path.substringAfterLast('/'))
            path = path.substringBeforeLast('/', "").ifEmpty { "/" }
        }
    }

    companion object {
        const val NAME = "Create Missing Actuals"
        private const val MAX_FILES = 16
    }
}
