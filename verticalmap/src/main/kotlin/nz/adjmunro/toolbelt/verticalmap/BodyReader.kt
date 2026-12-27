package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import nz.adjmunro.toolbelt.verticalmap.library.LibraryRule
import nz.adjmunro.toolbelt.verticalmap.library.askedQualifiers
import nz.adjmunro.toolbelt.verticalmap.library.classes
import nz.adjmunro.toolbelt.verticalmap.library.isInjected
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.resolveToCall
import org.jetbrains.kotlin.analysis.api.components.resolveToSymbol
import org.jetbrains.kotlin.analysis.api.components.resolveToSymbols
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaSmartCastedReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.calls
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.fullyExpandedType
import org.jetbrains.kotlin.analysis.api.types.receiverType
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClassLiteralExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtSuperExpression
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtTypeElement
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUnaryExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.isAncestor
import org.jetbrains.kotlin.psi.psiUtil.parents

/** What something is called on, before the type parameters of the class it is in are filled in. */
internal class ReadReceiver(
    val receiver: Receiver,
    val typeParameter: String? = null,
    /** The type parameters in [Asked.arguments], at the same positions. */
    private val open: List<String?> = emptyList(),
) {
    fun filledIn(typeArgument: (String) -> TypeArgument?): Receiver {
        val type = typeParameter?.let(typeArgument)?.place
        val asked = receiver.asked.copy(arguments = receiver.asked.arguments.mapIndexed { index, name -> name ?: open.getOrNull(index)?.let(typeArgument)?.name })
        return when (receiver) {
            is Receiver.Of -> receiver.copy(type = type ?: receiver.type, asked = asked)
            is Receiver.Parameter -> receiver.copy(type = type ?: receiver.type, asked = asked)
            else -> receiver
        }
    }
}

/** What a class fills in for a type parameter of one above it. */
internal class TypeArgument(
    /** Null for a class of a library. */
    val place: Place?,
    val name: String?,
)

/** A [Use] in the same state. */
internal sealed interface ReadUse {
    class OfLibrary(val use: LibraryUse) : ReadUse

    class Own(
        val target: Member,
        val receiver: ReadReceiver?,
        val isWrite: Boolean,
        val isStatement: Boolean = false,
        val hasBlock: Boolean = false,
        val passesParameter: Boolean = false,
        val arguments: Map<Int, ReadReceiver> = emptyMap(),
        val opening: Opening? = null,
        val screens: List<Step> = emptyList(),
    ) : ReadUse

    fun filledIn(typeArgument: (String) -> TypeArgument?): Use = when (this) {
        is OfLibrary -> use
        is Own -> OwnUse(
            target, receiver?.filledIn(typeArgument), isWrite, isStatement, hasBlock, passesParameter,
            arguments.mapValues { it.value.filledIn(typeArgument) }, opening, screens,
        )
    }
}

/**
 * Reads what a piece of code calls, reads and writes. For a type parameter of the class it is in, it can only
 * give the bound, as a subclass decides what the type is.
 */
internal class BodyReader(
    private val declaration: KtDeclaration,
    private val libraries: List<LibraryRule>,
    private val isOurs: (PsiElement) -> Boolean,
) {
    private val parameters: List<KtParameter> = (declaration as? KtNamedFunction)?.valueParameters.orEmpty()
    private val owner: KtClassOrObject? = declaration as? KtClassOrObject ?: declaration.ownerClass()

    /** Everything in [code]. */
    context(_: KaSession)
    fun read(code: List<KtElement>): List<ReadUse> = elements(code, words = null).flatMap { read(it) }

    /** [next] is null if [uses] has everything to the end. */
    class Part(val from: Int, val uses: List<ReadUse>, val next: Int?)

    /** What is in [code], or only where one of [words] is, starting with number [from] and for no longer than a read should take. */
    context(_: KaSession)
    fun readPart(code: List<KtElement>, words: Set<String>?, from: Int): Part {
        val start = TimeSource.Monotonic.markNow()
        val elements = elements(code, words)
        val uses = ArrayList<ReadUse>()
        for (number in from..elements.lastIndex) {
            if (number > from && start.elapsedNow() > READ) return Part(from, uses, number)
            uses += read(elements[number])
        }
        return Part(from, uses, next = null)
    }

    context(_: KaSession)
    private fun read(element: KtElement): List<ReadUse> {
        ProgressManager.checkCanceled()
        return when (element) {
            is KtCallExpression -> element.functionCall()?.let { listOfNotNull(use(element, it), calledProperty(element, it)) } ?: emptyList()
            is KtArrayAccessExpression -> element.functionCall()?.let { listOfNotNull(use(element, it)) } ?: emptyList()
            is KtSuperTypeCallEntry -> listOfNotNull(superConstructor(element))
            is KtCallableReferenceExpression -> listOfNotNull(reference(element))
            is KtNameReferenceExpression -> element.variableAccess()?.let { listOfNotNull(use(element, it)) } ?: emptyList()
            else -> emptyList()
        }
    }

    private fun elements(code: List<KtElement>, words: Set<String>?): List<KtElement> {
        val found = ArrayList<KtElement>()
        fun matches(name: String?) = words == null || name in words
        val visitor = object : KtTreeVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                if (matches(expression.calleeExpression?.text) || expression.calleeExpression !is KtNameReferenceExpression) found += expression
                super.visitCallExpression(expression)
            }

            override fun visitArrayAccessExpression(expression: KtArrayAccessExpression) {
                if (matches("get") || matches(expression.arrayExpression?.text)) found += expression
                super.visitArrayAccessExpression(expression)
            }

            override fun visitCallableReferenceExpression(expression: KtCallableReferenceExpression) {
                if (matches(expression.callableReference.getReferencedName())) found += expression
                expression.receiverExpression?.accept(this)
            }

            override fun visitSuperTypeCallEntry(call: KtSuperTypeCallEntry) {
                if (matches(call.typeAsUserType?.referencedName)) found += call
                super.visitSuperTypeCallEntry(call)
            }

            override fun visitReferenceExpression(expression: KtReferenceExpression) {
                if (expression is KtNameReferenceExpression && !expression.isCallee() && matches(expression.getReferencedName())) found += expression
                super.visitReferenceExpression(expression)
            }

            override fun visitTypeReference(typeReference: KtTypeReference) = Unit
            override fun visitAnnotationEntry(annotationEntry: KtAnnotationEntry) = Unit
        }
        code.forEach { it.accept(visitor) }
        return found
    }

    private fun KtNameReferenceExpression.isCallee() = (parent as? KtCallExpression)?.calleeExpression == this

    context(_: KaSession)
    private fun KtElement.functionCall(): KaFunctionCall<*>? = resolveToCall()?.calls?.firstNotNullOfOrNull { it as? KaFunctionCall<*> }

    context(_: KaSession)
    private fun KtElement.variableAccess(): KaVariableAccessCall? = resolveToCall()?.calls?.firstNotNullOfOrNull { it as? KaVariableAccessCall }

    context(_: KaSession)
    private fun use(element: KtElement, call: KaCallableMemberCall<*, *>): ReadUse? {
        val symbol = call.symbol
        val source = symbol.source ?: return library(symbol, element)?.let(ReadUse::OfLibrary)
        val target = source.onMap() ?: return null
        val applied = call.partiallyAppliedSymbol
        val receiver = if (symbol is KaConstructorSymbol) null else applied.dispatchReceiver?.let { receiver(it) }
        val arguments = HashMap<Int, ReadReceiver>()
        if (target is KtNamedFunction) {
            applied.extensionReceiver?.let { value ->
                if (symbol.receiverParameter?.returnType?.sourceClass()?.isOpenType() == true) receiver(value)?.let { arguments[Receiver.Parameter.EXTENSION] = it }
            }
            for ((argument, parameter) in (call as? KaFunctionCall<*>)?.valueArgumentMapping.orEmpty()) {
                if (parameter.returnType.sourceClass()?.isOpenType() != true) continue
                val index = target.valueParameters.indexOf(parameter.symbol.psi)
                if (index >= 0) argument.expressionType?.let { expression(argument, it) }?.let { arguments[index] = it }
            }
        }
        val opening = opening(element)
        return ReadUse.Own(
            target = target.toMember() ?: return null,
            receiver = receiver,
            isWrite = isWrite(element, call),
            isStatement = isStatement(element),
            hasBlock = (element as? KtCallExpression)?.lambdaArguments?.isNotEmpty() == true,
            passesParameter = passesParameter(element),
            arguments = arguments,
            opening = opening?.kind,
            screens = if (opening?.kind == Opening.NAVIGATION && !target.isComposable()) screens(element, opening.block) else emptyList(),
        )
    }

    /** `load` in `load()`, if that is a property with a function in it. */
    context(_: KaSession)
    private fun calledProperty(element: KtCallExpression, call: KaFunctionCall<*>): ReadUse? {
        if (call.symbol.callableId?.callableName?.asString() != "invoke") return null
        val name = element.calleeExpression as? KtNameReferenceExpression ?: return null
        val property = name.mainReference.resolveToSymbols().firstNotNullOfOrNull { it as? KaPropertySymbol }?.source?.onMap() ?: return null
        val on = (element.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == element }?.receiverExpression
        val receiver = if (on != null) expression(on, on.expressionType) else ReadReceiver(Receiver.Self).takeIf { property.ownerClass() != null }
        return ReadUse.Own(property.toMember() ?: return null, receiver, isWrite = false)
    }

    context(_: KaSession)
    private fun superConstructor(entry: KtSuperTypeCallEntry): ReadUse? {
        val type = entry.typeReference?.type?.sourceClass() ?: return null
        if (!isOurs(type)) return null
        return ReadUse.Own(target = type.toMember() ?: return null, receiver = ReadReceiver(Receiver.Super), isWrite = false)
    }

    /** `::load` counts as a call, whoever makes it in the end. */
    context(_: KaSession)
    private fun reference(expression: KtCallableReferenceExpression): ReadUse? {
        val symbol = expression.callableReference.mainReference.resolveToSymbol() as? KaCallableSymbol ?: return null
        val source = symbol.source ?: return library(symbol, expression)?.let(ReadUse::OfLibrary)
        val target = source.onMap() ?: return null
        val on = expression.receiverExpression
        val receiver = when {
            symbol is KaConstructorSymbol || target.ownerClass() == null -> null
            // `Books::load` takes the object later, and `::load` means its own.
            on == null -> ReadReceiver(Receiver.Self)
            else -> expression(on, on.expressionType ?: expression.receiverType) ?: ReadReceiver(Receiver.Of(target.ownerClass()!!.toPlace()))
        }
        val opening = opening(expression)
        return ReadUse.Own(
            target = target.toMember() ?: return null,
            receiver = receiver,
            isWrite = false,
            opening = opening?.kind,
            screens = if (opening?.kind == Opening.NAVIGATION) screens(expression, opening.block) else emptyList(),
        )
    }

    /** The class for a constructor. Null for something local, which is part of the code around it, or left out by rule 11. */
    private fun KtDeclaration.onMap(): KtDeclaration? {
        val declaration = when (this) {
            is KtConstructor<*> -> getContainingClassOrObject()
            is KtParameter -> takeIf { it.hasValOrVar() }
            // `Genre.CRIME` only names a value.
            is KtEnumEntry -> null
            else -> this
        }
        return declaration?.takeIf { !it.isInsideCode() && isOurs(it) }
    }

    context(_: KaSession)
    private fun library(symbol: KaCallableSymbol, element: KtElement): LibraryUse? {
        // The `copy` of a data class has no code to go to, but it is no library either. Nor is Java in the project.
        if (symbol.original.origin in PROJECT) return null
        val id = symbol.callableId
        val owner = id?.classId?.asSingleFqName()?.asString() ?: (symbol as? KaConstructorSymbol)?.containingClassId?.asSingleFqName()?.asString()
        val call = LibraryCall(
            name = id?.asSingleFqName()?.asString() ?: owner ?: return null,
            owner = owner,
            receiver = symbol.receiverParameter?.returnType?.className(),
            isFunction = symbol is KaNamedFunctionSymbol,
            isComposable = symbol.annotations.any { it.classId?.shortClassName?.asString() == "Composable" },
        )
        return LibraryUse(call, if (element is KtCallExpression) element.namedClasses() else emptyList(), passesParameter(element), isStatement(element))
    }

    /** `Sync` in `OneTimeWorkRequestBuilder<Sync>()` and `Builder(Sync::class.java)`. */
    context(_: KaSession)
    private fun KtCallExpression.namedClasses(): List<Place> {
        val literals = valueArgumentList?.arguments.orEmpty().flatMap { it.collectDescendantsOfType<KtClassLiteralExpression>() }
        val classes = typeArguments.mapNotNull { it.typeReference?.type?.sourceClass() } + literals.mapNotNull { it.receiverType?.sourceClass() }
        return classes.filter(isOurs).map { it.toPlace() }
    }

    context(_: KaSession)
    private fun receiver(value: KaReceiverValue): ReadReceiver? = when (value) {
        // After `is Books`, that is what it is.
        is KaSmartCastedReceiverValue -> value.type.sourceClass()?.let { of(it) } ?: receiver(value.original)
        is KaExplicitReceiverValue -> expression(value.expression, value.type)
        is KaImplicitReceiverValue -> when (val symbol = value.symbol) {
            is KaClassSymbol -> thisClass(symbol.source, value.type)
            is KaReceiverParameterSymbol -> if (symbol.owningCallableSymbol.psi == declaration) extensionReceiver(value.type) else blockReceiver(symbol.owningCallableSymbol.psi) ?: of(value.type)
            else -> of(value.type)
        }
        else -> of(value.type)
    }

    /** What [expression] is, as far as the code here shows. */
    context(_: KaSession)
    private fun expression(expression: KtExpression, type: KaType?): ReadReceiver? {
        when (expression) {
            is KtParenthesizedExpression -> return expression.expression?.let { expression(it, type) }
            is KtSuperExpression -> return ReadReceiver(Receiver.Super)
            is KtThisExpression -> return when (val target = expression.instanceReference.mainReference.resolve()) {
                is KtClassOrObject -> thisClass(target, type)
                is KtFunctionLiteral -> blockReceiver(target) ?: of(type)
                is KtDeclaration -> if (target == declaration) extensionReceiver(type) else of(type)
                else -> if (target != null && declaration.isAncestor(target) && (declaration as? KtNamedFunction)?.receiverTypeReference?.isAncestor(target) == true) extensionReceiver(type) else of(type)
            }
        }
        val name = (if (expression is KtQualifiedExpression) expression.selectorExpression else expression) as? KtNameReferenceExpression ?: return of(type, expression)
        val source = name.mainReference.resolve()
        if (expression == name) alias(source)?.let { return it }
        val index = parameters.indexOf(source as? PsiElement)
        if (index >= 0 && expression == name) {
            val place = type?.sourceClass()?.toPlace() ?: return null
            return ReadReceiver(Receiver.Parameter(index, place, asked(type, expression)), type.parameterName(), type.openArguments())
        }
        // Whoever reads `val books: Library = LocalBooks()` can see which one it is.
        val narrower = (source as? KtProperty)?.takeIf { !it.isVar && it.getter == null }?.initializer?.expressionType?.sourceClass()
        val found = of(type, expression) ?: return null
        val shown = (found.receiver as Receiver.Of).type
        val exact = narrower?.toPlace()?.takeIf { shown.isAbstract && !it.isAbstract } ?: shown
        return ReadReceiver(Receiver.Of(exact, found.receiver.asked), found.typeParameter, type?.openArguments().orEmpty())
    }

    /** What another name for the object itself stands for: `self` in `val self = this`, and `it` in `also { it.close() }`. */
    context(_: KaSession)
    private fun alias(source: PsiElement?): ReadReceiver? = when (source) {
        is KtProperty -> (source.initializer as? KtThisExpression)?.takeIf { source.isLocal && !source.isVar }?.let { expression(it, it.expressionType) }
        is KtFunctionLiteral -> blockReceiver(source, parameter = 0)
        is KtParameter -> (source.parent?.parent as? KtFunctionLiteral)?.let { block -> blockReceiver(block, block.valueParameters.indexOf(source)) }
        else -> null
    }

    /**
     * What `this` is in a block, or one of its parameters, if the function that runs the block says so. One that takes a `T` and a block for a `T`, as
     * `apply` and `with` do, has no other `T` to run it on. One for a certain class has to show that it uses its own `this`.
     * Without this, code in a base class would lead to every other class below it.
     */
    context(_: KaSession)
    private fun blockReceiver(block: PsiElement?, parameter: Int? = null): ReadReceiver? {
        val lambda = block?.parent as? KtLambdaExpression ?: return null
        val call = lambda.callItIsFor()?.functionCall() ?: return null
        val taken = call.valueArgumentMapping.entries.firstOrNull { it.key.isAncestor(lambda) }?.value?.symbol ?: return null
        val blockType = taken.returnType as? KaFunctionType ?: return null
        val wanted = (if (parameter == null) blockType.receiverType else blockType.parameterTypes.getOrNull(parameter)) ?: return null
        val on = call.extensionReceiver ?: call.dispatchReceiver
        if (wanted is KaTypeParameterType) {
            fun isWanted(type: KaType?) = (type as? KaTypeParameterType)?.symbol == wanted.symbol
            if (isWanted(call.symbol.receiverParameter?.returnType)) return on?.let { receiver(it) }
            val argument = call.valueArgumentMapping.entries.firstOrNull { isWanted(it.value.symbol.returnType) }?.key ?: return null
            return expression(argument, argument.expressionType)
        }
        val function = call.symbol.source.takeIf { parameter == null } as? KtNamedFunction ?: return null
        val isSameClass = wanted.sourceClass().let { it != null && it == on?.type?.sourceClass() || it == function.ownerClass() }
        return if (isSameClass && function.runsOnThis((taken.psi as? KtParameter)?.name)) on?.let { receiver(it) } else null
    }

    /** Whether it only calls [block], one of its parameters, as `block()`, `this.block()` or `block(this)`. */
    private fun KtNamedFunction.runsOnThis(block: String?): Boolean {
        val calls = bodyExpression?.collectDescendantsOfType<KtCallExpression> { it.calleeExpression?.text == block }.orEmpty()
        return calls.isNotEmpty() && calls.all { call ->
            val on = (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == call }?.receiverExpression
            on is KtThisExpression || on == null && call.valueArguments.firstOrNull()?.getArgumentExpression().let { it == null || it is KtThisExpression }
        }
    }

    context(_: KaSession)
    private fun extensionReceiver(type: KaType?): ReadReceiver? {
        val place = type?.sourceClass()?.toPlace() ?: return null
        return ReadReceiver(Receiver.Parameter(Receiver.Parameter.EXTENSION, place, asked(type, null)), type.parameterName(), type.openArguments())
    }

    /** `this` can also be the object around an inner class, or the one around a lambda or a local class. */
    context(_: KaSession)
    private fun thisClass(source: KtClassOrObject?, type: KaType?): ReadReceiver? = when {
        source == null -> of(type)
        owner != null && (source == owner) -> ReadReceiver(Receiver.Self)
        else -> of(source)
    }

    context(_: KaSession)
    private fun of(type: KaType?, expression: KtExpression? = null): ReadReceiver? {
        val source = type?.sourceClass() ?: return null
        return ReadReceiver(Receiver.Of(source.toPlace(), asked(type, expression)), type.parameterName(), type.openArguments())
    }

    private fun of(source: KtClassOrObject) = ReadReceiver(Receiver.Of(source.toPlace()))

    /** Which one of a type [expression] gives, as far as the code here shows. There is only a choice for an interface and the like. */
    context(_: KaSession)
    fun asked(type: KaType, expression: KtExpression?): Asked {
        val source = type.sourceClass()?.takeIf { it.isOpenType() || it.hasModifier(KtTokens.OPEN_KEYWORD) } ?: return Asked()
        val kept = expression?.let { keptIn(it) }
        // What it is kept in can be a `Lazy` or a set of them, but hardly something else.
        val keptType = (kept?.symbol as? KaCallableSymbol)?.returnType?.takeIf { source in it.classes() }
        if (kept == null || keptType == null) return Asked(arguments = type.argumentNames())
        return Asked(kept.askedQualifiers(), type.argumentNames(), keptType.isCollection(), kept.ownerClass()?.toPlace(), kept.name, kept.isInjected())
    }

    /** What a class passes to [keeper], the one above it, for its constructor parameter [name]. */
    context(_: KaSession)
    fun passedUp(keeper: KtClassOrObject, name: String): Asked? {
        val entry = owner?.superTypeListEntries.orEmpty().firstOrNull { it is KtSuperTypeCallEntry && it.typeReference?.type?.sourceClass() == keeper } ?: return null
        val argument = (entry as KtElement).functionCall()?.valueArgumentMapping?.entries?.firstOrNull { it.value.name.asString() == name }?.key ?: return null
        return argument.expressionType?.let { asked(it, argument) }
    }

    /** The property or parameter with the object in it: `books` in `books.get()`, and `all` in `all.forEach { it.close() }`. */
    context(_: KaSession)
    private fun keptIn(expression: KtExpression): KtCallableDeclaration? {
        val seen = HashSet<KtElement>()
        var next: KtElement? = expression
        while (next != null && seen.add(next)) {
            next = when (next) {
                is KtParenthesizedExpression -> next.expression
                is KtCallExpression -> next.calleeExpression
                is KtArrayAccessExpression -> next.arrayExpression
                is KtQualifiedExpression -> {
                    val selected = (next.selectorExpression as? KtNameReferenceExpression)?.mainReference?.resolve()
                    if (selected is KtCallableDeclaration && isOurs(selected)) return selected
                    next.receiverExpression
                }
                is KtNameReferenceExpression -> when (val source = next.mainReference.resolve()) {
                    is KtFunctionLiteral -> (source.parent as? KtLambdaExpression)?.givenBy()?.firstOrNull()
                    is KtParameter -> if (source.ownerDeclaration != null) return source else source.givenBy().firstOrNull()
                    is KtProperty -> {
                        val value = source.initializer ?: source.delegateExpression
                        val isAnotherName = value is KtNameReferenceExpression || source.isLocal && value is KtQualifiedExpression
                        if (isAnotherName && source.askedQualifiers().isEmpty()) value else return source
                    }
                    else -> null
                }
                else -> null
            }
        }
        return null
    }

    context(_: KaSession)
    private fun KaType.isCollection(): Boolean =
        className()?.startsWith("kotlin.collections.") == true || (fullyExpandedType as? KaClassType)?.typeArguments.orEmpty().any { it.type?.isCollection() == true }

    /** The names of the type parameters among its arguments, if the class it is in has them. */
    context(_: KaSession)
    private fun KaType.openArguments(): List<String?> = (fullyExpandedType as? KaClassType)?.typeArguments.orEmpty().map { it.type?.parameterName() }

    /** `T`, if that is what the class it is in calls the type. */
    private fun KaType.parameterName(): String? {
        val name = (this as? KaTypeParameterType)?.name?.asString()
            ?: (this as? KaDefinitelyNotNullType)?.original?.parameterName()
        return name?.takeIf { declared -> owner?.typeParameters.orEmpty().any { it.name == declared } }
    }

    private fun KtClassOrObject.isOpenType() = toPlace().isAbstract

    // What it does with the state of a ViewModel

    context(_: KaSession)
    private fun isWrite(element: KtElement, call: KaCallableMemberCall<*, *>): Boolean {
        if (call !is KaVariableAccessCall) return false
        if (call.kind is KaVariableAccessCall.Kind.Write) return true
        val whole = (element as KtExpression).whole()
        if (whole.isAssigned()) return true
        val parent = whole.parent
        if (parent is KtArrayAccessExpression && parent.arrayExpression == whole) return parent.isAssigned()
        // `state.value = x` and `state.update { x }` change what is in it, and not the property itself.
        val holds = call.symbol.returnType.className()?.substringAfterLast('.') in HOLDERS
        val with = (parent as? KtValueArgument)?.getStrictParentOfType<KtCallExpression>()?.takeIf { it.calleeExpression?.text == "with" }
        if (with != null) return holds && with.changesInBlock()
        val on = (parent as? KtQualifiedExpression)?.takeIf { it.receiverExpression == whole } ?: return false
        return when (val member = on.selectorExpression) {
            is KtNameReferenceExpression -> member.getReferencedName() == "value" && on.isAssigned()
            is KtCallExpression -> member.calleeExpression?.text in CHANGES && (holds || (call.symbol.source as? KtProperty)?.fieldDeclaration != null) ||
                holds && member.calleeExpression?.text in SCOPES && member.changesInBlock()
            else -> false
        }
    }

    /** `state.apply { value = x }` and `with(state) { update { x } }`: whether the block changes the object it is for. */
    private fun KtCallExpression.changesInBlock(): Boolean = lambdaArguments.any { argument ->
        argument.anyDescendantOfType<KtNameReferenceExpression> { name ->
            val member = if (name.isCallee()) name.parent as KtCallExpression else name
            val on = (member.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == member }
            val isOfBlock = on == null || on.receiverExpression is KtThisExpression || on.receiverExpression.text == "it"
            isOfBlock && if (member is KtCallExpression) name.getReferencedName() in CHANGES else name.getReferencedName() == "value" && member.whole().isAssigned()
        }
    }

    private fun KtExpression.isAssigned(): Boolean = when (val parent = parent) {
        is KtBinaryExpression -> parent.left == this && (parent.operationToken == KtTokens.EQ || parent.operationToken in KtTokens.AUGMENTED_ASSIGNMENTS)
        is KtUnaryExpression -> parent.operationToken == KtTokens.PLUSPLUS || parent.operationToken == KtTokens.MINUSMINUS
        else -> false
    }

    /** As in `fun show(books: List<Book>) { state.value = books }`, which only writes what somebody else has found. */
    private fun passesParameter(element: KtElement): Boolean {
        val names = parameters.mapNotNullTo(HashSet()) { it.name }
        if (names.isEmpty()) return false
        var statement: PsiElement = element
        while (statement.parent.let { it is KtQualifiedExpression || it is KtBinaryExpression || it is KtArrayAccessExpression }) statement = statement.parent
        return statement.anyDescendantOfType<KtNameReferenceExpression> { it.getReferencedName() in names }
    }

    /** Also for the body of an `if`, and for the last line of a block, whose value may not be used either. */
    private fun isStatement(element: KtElement): Boolean {
        var whole: PsiElement = element
        while (whole.parent is KtQualifiedExpression) whole = whole.parent
        return whole.parent.let { it is KtBlockExpression || it is KtContainerNodeForControlStructureBody }
    }

    // Screens

    private class OpeningBlock(val kind: Opening, val block: KtLambdaExpression)

    /** The nearest block around [element] that a library shows as a screen. */
    context(_: KaSession)
    private fun opening(element: KtElement): OpeningBlock? {
        for (block in element.parents.takeWhile { it != declaration }.filterIsInstance<KtLambdaExpression>()) {
            val call = block.callItIsFor() ?: continue
            val symbol = call.functionCall()?.symbol?.takeIf { it.source == null } ?: continue
            val library = library(symbol, call)?.call ?: continue
            libraries.firstNotNullOfOrNull { it.opening(library) }?.let { return OpeningBlock(it, block) }
        }
        return null
    }

    /** The composables in [block] that get to see [element], directly or through a variable. */
    context(_: KaSession)
    private fun screens(element: KtElement, block: KtLambdaExpression): List<Step> {
        val names = HashSet<String>()
        val variables = block.collectDescendantsOfType<KtProperty>()
        var from = listOf(element)
        while (from.isNotEmpty()) {
            val found = variables.filter { variable -> variable.name !in names && from.any { variable.isAncestor(it, strict = true) } }
            found.mapNotNullTo(names) { it.name }
            from = found.flatMap { variable -> block.collectDescendantsOfType<KtNameReferenceExpression> { it.getReferencedName() == variable.name } }
        }
        return block.collectDescendantsOfType<KtCallExpression>().filter { call ->
            val arguments = call.valueArgumentList?.arguments.orEmpty()
            arguments.any { argument -> argument.isAncestor(element) || argument.anyDescendantOfType<KtNameReferenceExpression> { it.getReferencedName() in names } }
        }.mapNotNull { call ->
            val target = call.functionCall()?.symbol?.source?.onMap() as? KtNamedFunction
            target?.takeIf { it.isComposable() }?.toMember()?.let { Step(it.writtenIn, it) }
        }.distinct()
    }

    // Arguments

    /** Where the value of an argument is from: what it uses, and the parameters of this function that it passes on. */
    class Origin(val uses: List<ReadUse>, val parameters: Set<Int>)

    /** For each parameter of [callee] where [call] sets it, unless it takes a function. */
    context(_: KaSession)
    fun origins(call: KtCallExpression, callee: KtNamedFunction): Map<Int, Origin> {
        val resolved = call.functionCall() ?: return emptyMap()
        if (resolved.symbol.source != callee) return emptyMap()
        val origins = HashMap<Int, Origin>()
        for ((argument, parameter) in resolved.valueArgumentMapping) {
            val index = callee.valueParameters.indexOf(parameter.symbol.psi)
            if (index < 0 || callee.valueParameters[index].typeReference?.typeElement.isFunctionType()) continue
            origins[index] = origin(argument)
        }
        return origins
    }

    private fun KtTypeElement?.isFunctionType(): Boolean = when (this) {
        is KtFunctionType -> true
        is KtNullableType -> innerType.isFunctionType()
        else -> false
    }

    context(_: KaSession)
    private fun origin(expression: KtExpression): Origin {
        val uses = ArrayList<ReadUse>()
        val passed = HashSet<Int>()
        val seen = HashSet<PsiElement>()
        val open = ArrayDeque<KtElement>(listOf(expression))
        while (open.isNotEmpty()) {
            val next = open.removeFirst()
            if (!seen.add(next)) continue
            uses += read(listOf(next))
            for (name in next.collectDescendantsOfType<KtNameReferenceExpression>()) {
                val source = name.mainReference.resolve() ?: continue
                if (!declaration.isAncestor(source)) continue
                when (source) {
                    is KtProperty -> open += listOfNotNull(source.initializer, source.delegateExpression)
                    is KtParameter -> {
                        val index = parameters.indexOf(source)
                        if (index >= 0) passed += index else open += source.givenBy()
                    }
                }
            }
        }
        return Origin(uses, passed)
    }

    /** What the parameter of a lambda or a loop gets its value from: `books` in `items(books) { book -> … }`. */
    private fun KtParameter.givenBy(): List<KtElement> {
        val loop = parent as? KtForExpression
        if (loop != null) return listOfNotNull(loop.loopRange)
        return getStrictParentOfType<KtLambdaExpression>()?.givenBy().orEmpty()
    }

    private fun KtLambdaExpression.givenBy(): List<KtElement> {
        val call = callItIsFor() ?: return emptyList()
        val receiver = (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == call }?.receiverExpression
        return listOfNotNull(receiver) + call.valueArgumentList?.arguments.orEmpty().mapNotNull { it.getArgumentExpression() }.filter { it !is KtLambdaExpression }
    }
}

/** The call that this lambda is an argument of. */
private fun KtLambdaExpression.callItIsFor(): KtCallExpression? {
    val argument = parents.firstOrNull { it !is KtLabeledExpression && it !is KtAnnotatedExpression } as? KtValueArgument
    val parent = argument?.parent
    return (if (parent is KtValueArgumentList) parent.parent else parent) as? KtCallExpression
}

private val READ = 20.milliseconds

private val PROJECT = setOf(KaSymbolOrigin.SOURCE, KaSymbolOrigin.SOURCE_MEMBER_GENERATED, KaSymbolOrigin.JAVA_SOURCE, KaSymbolOrigin.PLUGIN)

/** What a property of these holds is state, however the property itself is declared. */
internal val HOLDERS = setOf(
    "MutableStateFlow", "MutableState", "MutableIntState", "MutableLongState", "MutableFloatState", "MutableDoubleState",
    "MutableLiveData", "MediatorLiveData", "SnapshotStateList", "SnapshotStateMap",
)

private val SCOPES = setOf("apply", "also", "run", "let")

private val CHANGES = setOf(
    "emit", "tryEmit", "update", "updateAndGet", "getAndUpdate", "compareAndSet", "postValue", "setValue", "addSource",
    "add", "addAll", "remove", "removeAll", "removeAt", "removeIf", "clear", "set", "put", "putAll",
)
