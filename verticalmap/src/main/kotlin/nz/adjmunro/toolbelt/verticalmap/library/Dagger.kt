package nz.adjmunro.toolbelt.verticalmap.library

import nz.adjmunro.toolbelt.verticalmap.CodeLink
import nz.adjmunro.toolbelt.verticalmap.Definition
import nz.adjmunro.toolbelt.verticalmap.argumentNames
import nz.adjmunro.toolbelt.verticalmap.hasAnnotation
import nz.adjmunro.toolbelt.verticalmap.pointer
import nz.adjmunro.toolbelt.verticalmap.sourceClass
import nz.adjmunro.toolbelt.verticalmap.toPlace
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.evaluation.evaluate
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtQualifiedExpression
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
            qualifiers = function.qualifiers(),
            arguments = mapOf(type.toPlace() to function.symbol.returnType.argumentNames()),
            isOneOfMany = function.hasAnnotation("IntoSet", "IntoMap"),
            asks = made.asks(),
            isMaker = made.isMaker,
            passesOn = made.passesOn,
        )
    }
}

/** The annotations that say which one it is, if there are several of a type. They are the same however the code writes them. */
context(_: KaSession)
internal fun KtAnnotated.qualifiers(): Set<String> = annotationEntries.mapNotNullTo(HashSet()) { entry ->
    val type = entry.typeReference?.type as? KaClassType
    val isQualifier = type?.symbol?.annotations?.any { it.classId?.shortClassName?.asString() == "Qualifier" } ?: (entry.shortName?.asString() == "Named")
    if (isQualifier) "${entry.shortName}(${entry.valueArguments.joinToString { it.getArgumentExpression()?.constant().orEmpty() }})" else null
}

/** Its value, so that `LOCAL` is the same as `"local"`. */
context(_: KaSession)
internal fun KtExpression.constant(): String {
    val name = (if (this is KtQualifiedExpression) selectorExpression else this) as? KtNameReferenceExpression
    val source = name?.mainReference?.resolve() as? KtNamedDeclaration
    return evaluate()?.value?.toString() ?: source?.fqName?.asString() ?: text
}
