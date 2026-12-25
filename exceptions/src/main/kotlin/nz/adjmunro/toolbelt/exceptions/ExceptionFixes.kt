package nz.adjmunro.toolbelt.exceptions

import com.intellij.codeInsight.intention.LowPriorityAction
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.PsiUpdateModCommandQuickFix
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.resolveToCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.findClass
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.descriptors.annotations.AnnotationUseSiteTarget
import org.jetbrains.kotlin.idea.base.codeInsight.ShortenReferencesFacility
import org.jetbrains.kotlin.idea.base.psi.getOrCreatePrimaryConstructor
import org.jetbrains.kotlin.idea.util.addAnnotation
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtCollectionLiteralExpression
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall
import org.jetbrains.kotlin.psi.KtContainerNode
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtPropertyDelegate
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtSuperTypeListEntry
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtWhenEntry

/** The fixes for the exceptions [problems] that escape from [element], most useful first. */
context(_: KaSession)
internal fun fixes(element: KtElement, problems: List<Unhandled>): List<LocalQuickFix> {
    val fixes = ArrayList<LocalQuickFix>()
    val exceptions = problems.map { it.exception }.withoutSubtypes().map(::CaughtName)
    val ways = problems.map { it.way }

    ways.first().enclosingTry?.takeIf { enclosing -> ways.all { it.enclosingTry == enclosing } }
        ?.let { fixes += AddCatchFix(it.createSmartPointer(), exceptions) }

    wrapTarget(element)?.takeUnless { it.callsComposable() }
        ?.let { fixes += SurroundWithTryCatchFix(it.createSmartPointer(), exceptions) }

    val declareOn = ways.first().declareOn
    if (declareOn.isNotEmpty() && ways.all { it.declareOn == declareOn }) {
        val isSuspend = (declareOn.first() as? KtNamedFunction)?.hasModifier(KtTokens.SUSPEND_KEYWORD) == true
        fixes += AddThrowsFix(
            declareOn.map { it.createSmartPointer() },
            declareOn.first().throwsLabel(),
            exceptions,
            withCancellation = isSuspend && targetsNative(element),
        )
    }

    val lambda = ways.firstNotNullOfOrNull { it.lambda }
    val function = lambda?.functionName
    if (function != null) {
        LambdaNote.entries.mapTo(fixes) { note -> NoteLambdaFix(note, function, lambda.parameterName) }
    }
    problems.mapTo(fixes) { IgnoreExceptionFix(it.exception.fqName, it.exception.shortName) }
    return fixes
}

/** An exception's names, which outlive the analysis. */
internal data class CaughtName(val short: String, val qualified: String, val classId: ClassId) {
    constructor(exception: ExceptionType) : this(exception.shortName, exception.fqName, exception.classId)
}

/**
 * Leaves out what is handled by now. Inspect Code collects every problem first and then applies one
 * fix after another, so an earlier one may have done the job.
 */
context(_: KaSession)
private fun List<CaughtName>.notCoveredBy(handled: List<ExceptionType>): List<CaughtName> = filterNot { name ->
    val exception = findClass(name.classId)?.defaultType?.asException()
    handled.any { it.classId == name.classId || exception?.isSubtypeOf(it) == true }
}

/** One `catch` for `IOException` also covers `FileNotFoundException`. */
context(_: KaSession)
private fun List<ExceptionType>.withoutSubtypes(): List<ExceptionType> =
    filterNot { type -> any { it != type && type.isSubtypeOf(it) } }

private fun List<CaughtName>.names(): String = when (size) {
    1 -> single().short
    else -> dropLast(1).joinToString { it.short } + " and " + last().short
}

private fun KtDeclaration.throwsLabel(): String = when (this) {
    is KtPropertyAccessor -> "the ${if (isGetter) "getter" else "setter"} of '${property.name}'"
    is KtConstructor<*> -> "the constructor of '${getContainingClassOrObject().name}'"
    is KtClassOrObject -> "the constructor of '$name'"
    else -> "'$name'"
}

/**
 * The smallest piece of code around [element] that can go inside a `try` without changing what the
 * rest of the function sees. Null where a `try` can't help, such as `val (a) = b` when `component1` throws.
 */
internal fun wrapTarget(element: KtElement): KtExpression? {
    if (element is KtDestructuringDeclarationEntry || element is KtProperty || element is KtPropertyDelegate) return null
    if (element is KtSuperTypeListEntry || element is KtConstructorDelegationCall) return null
    var child: KtElement = element
    while (true) {
        when (val parent = child.parent) {
            is KtBlockExpression, is KtContainerNode, is KtWhenEntry ->
                return (child as? KtExpression)?.takeUnless { it is KtDeclaration && it !is KtNamedFunction }
            is KtProperty -> return (child as? KtExpression)?.takeIf { it == parent.initializer }
            is KtDestructuringDeclaration -> return (child as? KtExpression)?.takeIf { it == parent.initializer }
            is KtDeclarationWithBody -> return (child as? KtExpression)?.takeIf { it == parent.bodyExpression }
            is KtParameter -> return (child as? KtExpression)?.takeIf { it == parent.defaultValue }
            is KtSuperTypeListEntry, is KtConstructorDelegationCall, is KtPropertyDelegate -> return null
            is KtElement -> child = parent
            else -> child = parent?.parent as? KtElement ?: return null
        }
    }
}

/** The compiler rejects `try` around a composable call. One inside a lambda of its own is fine. */
context(_: KaSession)
private fun KtExpression.callsComposable(): Boolean {
    fun PsiElement.search(): Boolean = when {
        this is KtLambdaExpression -> false
        this is KtCallExpression && resolveToCall()?.successfulFunctionCallOrNull()?.symbol?.isComposable() == true -> true
        else -> children.any { it.search() }
    }
    return search()
}

private class AddCatchFix(
    private val target: SmartPsiElementPointer<KtTryExpression>,
    private val exceptions: List<CaughtName>,
) : PsiUpdateModCommandQuickFix() {
    override fun getFamilyName() = "Add catch clause"
    override fun getName() = "Add catch for ${exceptions.names()}"

    override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
        val expression = updater.getWritable(target.element ?: return)
        val missing = analyze(expression) { exceptions.notCoveredBy(expression.catchClauses.mapNotNull { it.caughtException() }) }
        if (missing.isEmpty()) return
        val sample = tryExpression(project, "", missing)
        val factory = KtPsiFactory(project)
        val added = sample.catchClauses.map { clause ->
            val after = expression.catchClauses.lastOrNull() ?: expression.tryBlock
            val new = expression.addAfter(clause, after) as KtCatchClause
            expression.addBefore(factory.createWhiteSpace(" "), new)
            new
        }
        finishCatches(added, updater)
    }
}

private class SurroundWithTryCatchFix(
    private val target: SmartPsiElementPointer<KtExpression>,
    private val exceptions: List<CaughtName>,
) : PsiUpdateModCommandQuickFix() {
    override fun getFamilyName() = "Surround with try/catch"

    override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
        val expression = updater.getWritable(target.element ?: return)
        val wrapped = expression.replace(tryExpression(project, expression.text, exceptions)) as KtTryExpression
        finishCatches(wrapped.catchClauses, updater)
    }
}

private fun tryExpression(project: Project, body: String, exceptions: List<CaughtName>): KtTryExpression {
    val catches = exceptions.joinToString("") { "catch (e: ${it.qualified}) {\nTODO(\"Handle ${it.short}\")\n}" }
    return KtPsiFactory(project).createExpression("try {\n$body\n} $catches") as KtTryExpression
}

/** Shortens the names and selects the first `TODO`, ready to type over. */
private fun finishCatches(clauses: List<KtCatchClause>, updater: ModPsiUpdater) {
    val pointers = clauses.map { it.createSmartPointer() }
    clauses.forEach { clause -> clause.catchParameter?.let { ShortenReferencesFacility.getInstance().shorten(it) } }
    val todo = (pointers.first().element?.catchBody as? KtBlockExpression)?.statements?.singleOrNull() ?: return
    updater.select(todo)
}

private class AddThrowsFix(
    private val targets: List<SmartPsiElementPointer<KtDeclaration>>,
    private val label: String,
    private val exceptions: List<CaughtName>,
    private val withCancellation: Boolean,
) : PsiUpdateModCommandQuickFix() {
    override fun getFamilyName() = "Add @Throws"
    override fun getName() = "Add @Throws(${exceptions.joinToString { it.short + "::class" }}) to $label"

    override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
        for (declaration in targets.mapNotNull { it.element }.map(updater::getWritable)) {
            val owner = if (declaration is KtClass) declaration.getOrCreatePrimaryConstructor() else declaration
            declare(project, owner)
        }
    }

    private fun declare(project: Project, declaration: KtDeclaration) {
        val (existing, missing) = analyze(declaration) {
            val declared = (declaration.symbol as? KaCallableSymbol)?.let { declaredExceptions(it, declaration) }.orEmpty()
            declaration.throwsEntry() to exceptions.notCoveredBy(declared).map { it.qualified }
        }
        if (missing.isEmpty()) return
        val entry = if (existing != null) {
            existing.also { append(project, it, missing) }
        } else {
            val all = if (withCancellation) missing + CANCELLATION.asSingleFqName().asString() else missing
            val space = if (declaration is KtConstructor<*> && declaration.getContainingClassOrObject().primaryConstructor == declaration) " " else "\n"
            val before = declaration.annotationEntries
            declaration.addAnnotation(
                ClassId.fromString("kotlin/Throws"),
                all.joinToString { "$it::class" },
                searchForExistingEntry = false,
                whiteSpaceText = space,
            )
            declaration.annotationEntries.first { it !in before }
        }
        ShortenReferencesFacility.getInstance().shorten(entry)
    }

    /** `@Throws` under any name. An accessor's may also be `@get:Throws` on the property. */
    context(_: KaSession)
    private fun KtDeclaration.throwsEntry(): KtAnnotationEntry? {
        val onProperty = (this as? KtPropertyAccessor)?.let { accessor ->
            val target = if (accessor.isGetter) AnnotationUseSiteTarget.PROPERTY_GETTER else AnnotationUseSiteTarget.PROPERTY_SETTER
            accessor.property.annotationEntries.filter { it.useSiteTarget?.getAnnotationUseSiteTarget() == target }
        }
        return (annotationEntries + onProperty.orEmpty()).firstOrNull { it.typeReference?.type?.expandedSymbol?.classId in THROWS }
    }

    /** Handles `@Throws(A::class)`, and `exceptionClasses =` with `[A::class]` or `arrayOf(A::class)`. */
    private fun append(project: Project, entry: KtAnnotationEntry, names: List<String>) {
        val factory = KtPsiFactory(project)
        val named = entry.valueArguments.singleOrNull { it.isNamed() }?.getArgumentExpression()
        val classes = names.map { factory.createExpression("$it::class") }
        if (named is KtCollectionLiteralExpression) {
            named.insert(factory, named.innerExpressions.lastOrNull(), classes)
        } else {
            val list = (named as? KtCallElement)?.valueArgumentList ?: entry.valueArgumentList ?: return
            list.insert(factory, list.arguments.lastOrNull(), classes.map(factory::createArgument))
        }
    }

    /** Goes right after the [last] class, which leaves comments and a trailing comma alone. */
    private fun KtElement.insert(factory: KtPsiFactory, last: PsiElement?, classes: List<PsiElement>) {
        var at = last ?: firstChild
        for (element in classes) {
            if (at != firstChild) at = addAfter(factory.createWhiteSpace(" "), addAfter(factory.createComma(), at))
            at = addAfter(element, at)
        }
    }
}

/** Writes to a file in the project root that the whole team can share. */
private class NoteLambdaFix(
    private val note: LambdaNote,
    private val function: String,
    private val parameter: String,
) : LocalQuickFix, LowPriorityAction {
    override fun getFamilyName() = when (note) {
        LambdaNote.RUNS_IN_PLACE -> "Mark lambda as running in place"
        LambdaNote.CATCHES_EVERYTHING -> "Mark lambda as handling exceptions"
    }

    override fun getName(): String {
        val name = "Lambda of '${function.substringAfterLast('.')}'"
        return if (note == LambdaNote.RUNS_IN_PLACE) "$name runs in place" else "$name handles exceptions"
    }

    override fun startInWriteAction() = false

    override fun generatePreview(project: Project, previewDescriptor: ProblemDescriptor): IntentionPreviewInfo =
        preview("Adds this line to ${note.fileName} in the project root:", "$function $parameter")

    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        LambdaNotes.add(project, note, function, parameter)
    }
}

private class IgnoreExceptionFix(private val fqName: String, private val shortName: String) : LocalQuickFix, LowPriorityAction {
    override fun getFamilyName() = "Ignore exception in this project"
    override fun getName() = "Ignore $shortName in this project"
    override fun startInWriteAction() = false

    override fun generatePreview(project: Project, previewDescriptor: ProblemDescriptor): IntentionPreviewInfo =
        preview("Adds this to the ignored exceptions in Settings, Tools, Toolbelt, Checked Exceptions:", fqName)

    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        IgnoredExceptions.getInstance(project).add(fqName)
        recheckOpenFiles(project)
    }
}

private fun preview(text: String, code: String): IntentionPreviewInfo = IntentionPreviewInfo.Html(
    HtmlBuilder().append(text).append(HtmlChunk.br()).append(HtmlChunk.text(code).code()).toFragment(),
)
