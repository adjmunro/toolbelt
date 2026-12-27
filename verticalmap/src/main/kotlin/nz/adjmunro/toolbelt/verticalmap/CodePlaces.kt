package nz.adjmunro.toolbelt.verticalmap

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.SmartPointerManager
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.allOverriddenSymbols
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.allSupertypes
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/** A place in a file to go to, with what there is to say about it if there are several to choose from. */
internal class CodePlace(val link: CodeLink, val file: VirtualFile, val offset: Int, val text: String, val location: String)

/** Where the code of [links] is now, after whatever edits. Leaves out what somebody has deleted. */
internal suspend fun placesOf(project: Project, links: List<CodeLink>): List<CodePlace> = committedReadAction(project) {
    links.mapNotNull { link -> link.code.element?.place(link) }.distinctBy { it.file to it.offset }
}

private fun KtDeclaration.place(link: CodeLink): CodePlace? {
    val file = containingFile.virtualFile ?: return null
    val line = containingFile.viewProvider.document?.getLineNumber(textOffset)?.plus(1)
    // Overloads have the same name, and only what they take tells them apart.
    val taken = (this as? KtNamedFunction)?.valueParameters?.joinToString(prefix = "(", postfix = ")") { it.typeReference?.text ?: it.name.orEmpty() }.orEmpty()
    val owner = containingClassOrObject?.name
    val text = if (this is KtCallableDeclaration && owner != null) "$owner.${this.name}$taken" else (this as? KtNamedDeclaration)?.name?.plus(taken) ?: link.name
    return CodePlace(link, file, textOffset, StringUtil.shortenTextWithEllipsis(text, 100, 20), if (line == null) file.name else "${file.name}:$line")
}

/** Gives it an editor, as a single click in the Project view does for those who use preview tabs. */
internal fun CodePlace.open(project: Project, goThere: Boolean) {
    if (file.isValid) OpenFileDescriptor(project, file, offset).setUsePreviewTab(UISettings.getInstance().openInPreviewTabIfPossible).navigate(goThere)
}

/** What the interfaces of [box] say about [function], or the interfaces themselves if there is none. */
internal suspend fun interfacesOf(project: Project, box: MapBox, function: String?): List<CodePlace> = smartReadAction(project) {
    val pointers = box.functions.firstOrNull { it.name == function }?.code ?: box.code
    val members = if (function == null) emptyList() else pointers.mapNotNull { it.element }.flatMap { declaration ->
        analyze(declaration) {
            (declaration.symbol as? KaCallableSymbol)?.allOverriddenSymbols.orEmpty().filter { it.callableId?.classId?.asFqNameString() in box.interfaces }
                .mapNotNull { it.psi as? KtDeclaration }.toList()
        }
    }
    val found = members.ifEmpty {
        box.code.mapNotNull { it.element as? KtClassOrObject }.flatMap { type ->
            analyze(type) {
                (type.symbol as? KaClassSymbol)?.defaultType?.allSupertypes.orEmpty().mapNotNull { (it as? KaClassType)?.symbol }.filter { it.classId?.asFqNameString() in box.interfaces }
                    .mapNotNull { it.psi as? KtDeclaration }.toList()
            }
        }
    }
    found.distinct().mapNotNull { it.place(CodeLink(box.name, SmartPointerManager.createPointer(it))) }
}

/** The spots that are functions and not properties. A composable is called without thinking of it as one. */
internal suspend fun functionsOn(project: Project, map: VerticalMap): Set<MapSpot> = committedReadAction(project) {
    map.boxes.flatMapTo(HashSet()) { box ->
        val own = if (box.code.any { it.element is KtNamedFunction } && box.name.substringAfterLast('.').first().isLowerCase()) listOf(MapSpot(box.name, null)) else emptyList()
        own + box.functions.filter { function -> function.code.any { it.element is KtNamedFunction } }.map { MapSpot(box.name, it.name) }
    }
}
