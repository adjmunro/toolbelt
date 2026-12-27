package nz.adjmunro.toolbelt.verticalmap.library

import nz.adjmunro.toolbelt.verticalmap.CodeLink
import nz.adjmunro.toolbelt.verticalmap.Definition
import nz.adjmunro.toolbelt.verticalmap.argumentNames
import nz.adjmunro.toolbelt.verticalmap.className
import nz.adjmunro.toolbelt.verticalmap.codeAround
import nz.adjmunro.toolbelt.verticalmap.fullName
import nz.adjmunro.toolbelt.verticalmap.pointer
import nz.adjmunro.toolbelt.verticalmap.sourceClass
import nz.adjmunro.toolbelt.verticalmap.toPlace
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.resolveToCall
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.receiverType
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClassLiteralExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/** Koin's DSL: `single { … }`, `singleOf(::Books)` and the like, with `bind` in all its forms. */
internal object Koin : LibraryRule {
    override val definitionWords = setOf("module")

    private val BLOCKS = setOf("single", "factory", "scoped", "viewModel", "worker")
    private val REFERENCES = BLOCKS.mapTo(HashSet()) { "${it}Of" }

    override fun definitionsIn(file: KtFile): List<KtElement> {
        if (file.importDirectives.none { it.importedFqName?.asString()?.startsWith("org.koin.") == true }) return emptyList()
        return file.collectDescendantsOfType<KtCallExpression> { it.name() in BLOCKS || it.name() in REFERENCES }.map { it.whole() }
    }

    context(_: KaSession)
    override fun definition(element: KtElement): Definition? {
        val binding = element as? KtExpression ?: return null
        val call = binding.definingCall() ?: return null
        if (!call.isKoins()) return null
        val around = codeAround(call) as? KtNamedDeclaration ?: return null
        val name = around.fqName?.asString() ?: return null
        val bound = call.boundTypes() + binding.boundTypes()
        val explicitType = call.typeArguments.firstOrNull()?.typeReference?.type?.takeIf { call.name() in BLOCKS }
        val explicit = explicitType?.sourceClass()
        val made = if (call.name() in BLOCKS) {
            made(listOfNotNull(call.lambdaArguments.firstOrNull()?.getLambdaExpression()?.bodyExpression?.statements?.lastOrNull()), explicit ?: bound.firstOrNull())
        } else {
            val constructor = call.valueArguments.firstOrNull()?.getArgumentExpression() as? KtCallableReferenceExpression
            Made(listOfNotNull(constructor?.madeClass()), emptyList(), isMaker = true, passesOn = false)
        }
        val provides = (listOfNotNull(explicit).ifEmpty { made.makes } + bound).distinct()
        if (provides.isEmpty()) return null
        return Definition(
            provides = provides.map { it.toPlace() },
            makes = made.makes.map { it.toPlace() },
            wraps = made.wraps.map { it.toPlace() },
            label = CodeLink(name, around.pointer()),
            qualifiers = setOfNotNull(call.koinQualifier() ?: binding.optionsQualifier()),
            arguments = provides.associate { it.toPlace() to if (it == explicit) explicitType.argumentNames() else emptyList() },
            isOneOfMany = false,
            asks = made.asks(),
            isMaker = made.isMaker,
            passesOn = made.passesOn,
        )
    }

    context(_: KaSession)
    override fun isDefinition(element: KtElement): Boolean = (element as? KtExpression)?.definingCall()?.isKoins() == true

    /** Not a list's `single { }`, which has the same name. */
    context(_: KaSession)
    private fun KtCallExpression.isKoins(): Boolean {
        val packageName = resolveToCall()?.successfulFunctionCallOrNull()?.symbol?.callableId?.packageName?.asString() ?: return false
        return packageName == "org.koin" || packageName.startsWith("org.koin.")
    }

    private fun KtCallExpression.name(): String? = calleeExpression?.text

    /** With `bind A::class` and `.bind<A>()` after it. */
    private fun KtCallExpression.whole(): KtExpression {
        var whole: KtExpression = this
        while (true) {
            val parent = whole.parent
            whole = when {
                parent is KtBinaryExpression && parent.left == whole && (parent.operationReference.text in BINDS || parent.operationReference.text == OPTIONS) -> parent
                parent is KtQualifiedExpression && parent.receiverExpression == whole && (parent.selectorExpression as? KtCallExpression)?.name() in BINDS -> parent
                else -> return whole
            }
        }
    }

    /** `single { … }` in `single { … } bind A::class`. */
    private fun KtExpression.definingCall(): KtCallExpression? = when (this) {
        is KtCallExpression -> this
        is KtBinaryExpression -> left?.definingCall()
        is KtQualifiedExpression -> receiverExpression.definingCall()
        else -> null
    }

    context(_: KaSession)
    private fun KtExpression.boundTypes(): List<KtClassOrObject> = when (this) {
        // `singleOf(::Books) { bind<Library>() }`
        is KtCallExpression -> if (name() !in REFERENCES) emptyList() else lambdaArguments.flatMap { it.boundInOptions() }
        is KtBinaryExpression -> right?.let { if (operationReference.text == OPTIONS) it.boundInOptions() else it.namedClasses() }.orEmpty() + left?.boundTypes().orEmpty()
        is KtQualifiedExpression -> selectorExpression?.namedClasses().orEmpty() + receiverExpression.boundTypes()
        else -> emptyList()
    }

    context(_: KaSession)
    private fun KtElement.boundInOptions(): List<KtClassOrObject> = collectDescendantsOfType<KtCallExpression> { it.name() in BINDS }.flatMap { it.namedClasses() }

    /** `named("local")` in `single { … } withOptions { named("local") }`. */
    context(_: KaSession)
    private fun KtExpression.optionsQualifier(): String? = when (this) {
        is KtBinaryExpression -> (right as? KtLambdaExpression)?.takeIf { operationReference.text == OPTIONS }?.statements()?.firstNotNullOfOrNull { it.asKoinQualifier() } ?: left?.optionsQualifier()
        is KtQualifiedExpression -> receiverExpression.optionsQualifier()
        else -> null
    }

    /** `A` in `A::class`, `arrayOf(A::class)` and `bind<A>()`. */
    context(_: KaSession)
    private fun KtElement.namedClasses(): List<KtClassOrObject> =
        collectDescendantsOfType<KtClassLiteralExpression>().mapNotNull { it.receiverType?.sourceClass() } +
            (this as? KtCallExpression)?.typeArguments.orEmpty().mapNotNull { it.typeReference?.type?.sourceClass() }

    context(_: KaSession)
    private fun KtCallableReferenceExpression.madeClass(): KtClassOrObject? = when (val target = callableReference.mainReference.resolve()) {
        is KtConstructor<*> -> target.getContainingClassOrObject()
        is KtClassOrObject -> target
        else -> null
    }

    private val BINDS = setOf("bind", "binds")
    private const val OPTIONS = "withOptions"
}

/** `named("local")` in the brackets of `single` or `get`, or in the block of `singleOf`. */
context(_: KaSession)
internal fun KtCallExpression.koinQualifier(): String? {
    val inBrackets = valueArguments.mapNotNull { it.getArgumentExpression() }.filter { it !is KtLambdaExpression }
    val inBlock = if (calleeExpression?.text?.endsWith("Of") == true) lambdaArguments.flatMap { it.getLambdaExpression()?.statements().orEmpty() } else emptyList()
    return (inBrackets + inBlock).firstNotNullOfOrNull { it.asKoinQualifier() }
}

private fun KtLambdaExpression.statements(): List<KtExpression> = bodyExpression?.statements.orEmpty()

context(_: KaSession)
private fun KtExpression.asKoinQualifier(): String? {
    val call = this as? KtCallExpression
    if (call == null) {
        if (expressionType?.className()?.startsWith("org.koin.core.qualifier.") != true) return null
        // `val local = named("local")`
        val source = (this as? KtNameReferenceExpression)?.mainReference?.resolve() as? KtProperty
        return (source?.initializer as? KtCallExpression)?.asKoinQualifier() ?: constant()
    }
    val function = call.resolveToCall()?.successfulFunctionCallOrNull()?.symbol?.callableId ?: return null
    if (function.callableName.asString() !in setOf("named", "qualifier", "_q") || !function.packageName.asString().startsWith("org.koin.core.")) return null
    val types = call.typeArguments.map { it.typeReference?.type?.fullName().orEmpty() }
    return "named(${(types + call.valueArguments.mapNotNull { it.getArgumentExpression()?.constant() }).joinToString()})"
}
