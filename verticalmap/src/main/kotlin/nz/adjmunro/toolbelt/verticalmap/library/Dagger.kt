package nz.adjmunro.toolbelt.verticalmap.library

import nz.adjmunro.toolbelt.verticalmap.CodeLink
import nz.adjmunro.toolbelt.verticalmap.Definition
import nz.adjmunro.toolbelt.verticalmap.hasAnnotation
import nz.adjmunro.toolbelt.verticalmap.pointer
import nz.adjmunro.toolbelt.verticalmap.sourceClass
import nz.adjmunro.toolbelt.verticalmap.toPlace
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/** Hilt, and Dagger on its own. A class with `@Inject` provides itself, so it needs no definition. */
internal object Dagger : LibraryRule {
    override val definitionWords = setOf("Binds", "Provides")

    override fun definitionsIn(file: KtFile): List<KtElement> = file.collectDescendantsOfType<KtNamedFunction> { it.hasAnnotation("Binds", "Provides") }

    context(_: KaSession)
    override fun definition(element: KtElement): Definition? {
        val function = element as? KtNamedFunction ?: return null
        val type = function.symbol.returnType.sourceClass() ?: return null
        val name = function.fqName?.asString() ?: return null
        val made = if (function.hasAnnotation("Binds")) {
            val bound = function.valueParameters.singleOrNull()?.typeReference ?: function.receiverTypeReference
            Made(listOfNotNull(bound?.type?.sourceClass()), emptyList(), isMaker = false, passesOn = false)
        } else {
            made(function.bodyExpression?.results().orEmpty(), type)
        }
        return Definition(
            provides = listOf(type.toPlace()),
            makes = made.makes.map { it.toPlace() },
            wraps = made.wraps.map { it.toPlace() },
            label = CodeLink(name, function.pointer()),
            annotations = function.annotationTexts(),
            isMaker = made.isMaker,
            passesOn = made.passesOn,
        )
    }
}

/** As they are written, such as `Named("local")`. A qualifier has to be the same where a type is provided and where it is used. */
internal fun KtAnnotated.annotationTexts(): Set<String> = annotationEntries.mapTo(HashSet()) { entry ->
    entry.shortName?.asString().orEmpty() + entry.valueArgumentList?.text.orEmpty()
}
