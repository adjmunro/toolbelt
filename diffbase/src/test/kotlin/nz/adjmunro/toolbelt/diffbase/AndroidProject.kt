package nz.adjmunro.toolbelt.diffbase

import com.android.tools.idea.model.AndroidModel
import com.android.tools.idea.navigator.AndroidProjectViewPane
import com.android.tools.idea.projectsystem.NamedIdeaSourceProviderBuilder
import com.android.tools.idea.projectsystem.SourceProviderManager
import com.android.tools.idea.projectsystem.SourceProviders
import com.intellij.facet.FacetManager
import com.intellij.ide.projectView.impl.GroupByTypeComparator
import com.intellij.ide.projectView.impl.ProjectViewPane
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.ide.util.treeView.AbstractTreeStructureBase
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PsiTestUtil
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import org.jetbrains.android.facet.AndroidFacet

/** Enough of an Android module, without Gradle, for the Android view to treat it as one. */
object AndroidProject {
    fun setUp(module: Module, app: VirtualFile, parent: Disposable) {
        PsiTestUtil.addContentRoot(module, app)
        for (folder in listOf("src/main/java", "src/main/kotlin")) {
            app.findFileByRelativePath(folder)?.let { PsiTestUtil.addSourceRoot(module, it) }
        }
        val facet = WriteAction.compute<AndroidFacet, Throwable> {
            FacetManager.getInstance(module).addFacet(AndroidFacet.getFacetType(), "Android", null)
        }
        @Suppress("DEPRECATION") // There is no other way to say that Gradle owns the module.
        facet.properties.ALLOW_USER_CONFIGURATION = false
        val main = "${app.url}/src/main"
        val sources = NamedIdeaSourceProviderBuilder.create("main", "$main/AndroidManifest.xml")
            .withJavaDirectoryUrls(listOf("$main/java"))
            .withKotlinDirectoryUrls(listOf("$main/kotlin"))
            .withResDirectoryUrls(listOf("$main/res"))
            .build()
        SourceProviderManager.replaceForTest(facet, parent, sources)
        fillGaps(facet)
        val model = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AndroidModel::class.java)) { _, method, _ ->
            when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Set::class.java -> emptySet<Any>()
                String::class.java -> "com.example"
                else -> null
            }
        } as AndroidModel
        AndroidModel.setForTests(facet, model)
    }

    /** The test double above throws for everything but the main sources, and the view asks for the tests too. */
    private fun fillGaps(facet: AndroidFacet) {
        val double = SourceProviderManager.getInstance(facet)
        val empty = NamedIdeaSourceProviderBuilder.create("none", "").build()
        val filled = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SourceProviders::class.java)) { _, method, arguments ->
            try {
                method.invoke(double, *arguments.orEmpty())
            } catch (_: InvocationTargetException) {
                when (method.returnType) {
                    List::class.java -> emptyList<Any>()
                    Map::class.java -> emptyMap<Any, Any>()
                    else -> empty
                }
            }
        }
        val holder = Class.forName("com.android.tools.idea.projectsystem.SourceProvidersKt")
        @Suppress("UNCHECKED_CAST")
        facet.putUserData(holder.getMethod("access\$getKEY_FOR_TEST\$p").invoke(null) as Key<Any>, filled)
    }
}

class AndroidPane(project: Project) : AndroidProjectViewPane(project) {
    fun structure(): AbstractTreeStructureBase = createStructure()
}

class FilesPane(project: Project) : ProjectViewPane(project) {
    fun structure(): AbstractTreeStructureBase = createStructure()
}

/** Every node of a view, in the order the tree would show them. */
fun AbstractTreeStructureBase.nodes(node: AbstractTreeNode<*> = rootElement as AbstractTreeNode<*>, depth: Int = 0): List<Pair<Int, AbstractTreeNode<*>>> {
    node.update()
    return listOf(depth to node) + getChildElements(node).filterIsInstance<AbstractTreeNode<*>>()
        .onEach { it.update() }.sortedWith(GroupByTypeComparator(false)).flatMap { nodes(it, depth + 1) }
}
