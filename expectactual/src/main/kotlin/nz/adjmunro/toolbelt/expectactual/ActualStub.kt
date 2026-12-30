package nz.adjmunro.toolbelt.expectactual

import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.renderer.types.impl.KaTypeRendererForSource
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.symbol
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.render
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.resolve.ImportPath
import org.jetbrains.kotlin.types.Variance

/** Source text for an `actual`, and the imports it needs. */
internal data class ActualStub(val text: String, val imports: List<ImportPath>)

/**
 * Writes an `actual` for an `expect` from its source text, so types keep the names and aliases the author
 * used. The Kotlin plugin has a generator too, but it is internal API and keeps every annotation.
 */
internal class ActualStubWriter(private val forJvm: Boolean, private val names: TargetNames? = null) {
    /** Needs a read action in smart mode, off the EDT. */
    fun write(expect: KtNamedDeclaration): ActualStub {
        val text = fileOptIn(expect) + declaration(expect)
        return ActualStub(text, importsFor(expect, text))
    }

    /** An opt-in for the whole expect file covers the declaration too, so the stub needs it on itself. */
    private fun fileOptIn(expect: KtNamedDeclaration): String {
        // Two OptIn annotations on one declaration are an error. modifiers() adds the file's markers to its own.
        if (expect.annotationEntries.any { it.isOptIn() }) return ""
        val markers = fileMarkers(expect)
        return if (markers.isEmpty()) "" else "@OptIn(${markers.joinToString()})\n"
    }

    private fun fileMarkers(expect: KtModifierListOwner): List<String> {
        val file = expect.containingFile as KtFile
        val present = names?.file?.annotationEntries.orEmpty().filter { it.isOptIn() }.flatMap(::markersOf)
        return file.annotationEntries.filter { it.isOptIn() }.flatMap(::markersOf).distinct() - present.toSet()
    }

    private fun markersOf(optIn: KtAnnotationEntry): List<String> = optIn.valueArguments.mapNotNull { text(it.getArgumentExpression()).ifEmpty { null } }

    private fun KtAnnotationEntry.isOptIn() = shortName?.asString() == "OptIn"

    private fun annotation(entry: KtAnnotationEntry): String {
        if (!entry.isOptIn() || (entry.parent.parent as? KtDeclaration)?.parent !is KtFile) return text(entry)
        val markers = markersOf(entry) + fileMarkers(entry.parent.parent as KtModifierListOwner)
        return "@OptIn(${markers.distinct().joinToString()})"
    }

    private fun declaration(declaration: KtDeclaration): String = when (declaration) {
        is KtNamedFunction -> function(declaration)
        is KtProperty -> property(declaration)
        is KtClassOrObject -> classOrObject(declaration)
        is KtSecondaryConstructor -> secondaryConstructor(declaration)
        else -> ""
    }

    private fun function(function: KtNamedFunction): String {
        val header = modifiers(function) + header(function)
        return if (hasBody(function)) "$header {\n$TODO\n}" else header
    }

    private fun property(property: KtProperty): String {
        val header = modifiers(property) + header(property)
        if (!hasBody(property)) return header
        val setter = if (!property.isVar) "" else {
            val visibility = property.setter?.let(::modifierWords).orEmpty().joinToString("") { "$it " }
            "\n${visibility}set(value) {\n$TODO\n}"
        }
        return "$header\nget() = $TODO$setter"
    }

    private fun secondaryConstructor(constructor: KtSecondaryConstructor): String {
        val primary = constructor.containingClassOrObject?.primaryConstructor
        // Named, or the call could mean this same constructor.
        val delegation = primary?.let { " : this(${it.valueParameters.joinToString { parameter -> "${parameter.name} = $TODO" }})" }.orEmpty()
        return modifiers(constructor) + "constructor" + text(constructor.valueParameterList) + "$delegation {\n$TODO\n}"
    }

    private fun classOrObject(declaration: KtClassOrObject): String = buildString {
        append(modifiers(declaration))
        append(text(declaration.getDeclarationKeyword()))
        declaration.nameIdentifier?.let { append(' ').append(it.text) }
        append(text(declaration.typeParameterList))
        declaration.primaryConstructor?.let { append(' ').append(modifiers(it)).append("constructor").append(text(it.valueParameterList)) }
        if (declaration.superTypeListEntries.isNotEmpty()) {
            append(" : ").append(declaration.superTypeListEntries.joinToString { text(it) + superConstructorCall(declaration, it.typeReference) })
        }
        (declaration as? KtClass)?.typeConstraintList?.let { append(" where ").append(text(it)) }

        val entries = declaration.declarations.filterIsInstance<KtEnumEntry>()
        // A nested type alias can't be expect or actual.
        val members = declaration.declarations.filter { it !is KtEnumEntry && it !is KtTypeAlias }.map(::declaration).filter { it.isNotEmpty() } +
            inheritedMembers(declaration)
        if (entries.isEmpty() && members.isEmpty()) return@buildString
        append(" {\n")
        if (entries.isNotEmpty()) append(entries.joinToString(", ") { it.name.orEmpty() }).append(if (members.isEmpty()) "\n" else ";\n\n")
        append(members.joinToString("\n\n"))
        append("\n}")
    }

    /** The `typeParameters` that every declaration has in 2026.2 is gone in 2026.3. The ones on these classes are in both. */
    private fun isGeneric(member: KaCallableSymbol): Boolean = when (member) {
        is KaNamedFunctionSymbol -> member.typeParameters.isNotEmpty()
        is KaPropertySymbol -> member.typeParameters.isNotEmpty()
        else -> false
    }

    /**
     * Overrides for what a concrete class inherits without a body. An expect class may leave them out, the
     * actual one may not. Generic members are left to the IDE's own "Implement members" fix.
     */
    @OptIn(KaExperimentalApi::class)
    private fun inheritedMembers(owner: KtClassOrObject): List<String> {
        if (owner.superTypeListEntries.isEmpty() || owner is KtClass && owner.isInterface()) return emptyList()
        if (owner.hasModifier(KtTokens.ABSTRACT_KEYWORD) || owner.hasModifier(KtTokens.SEALED_KEYWORD)) return emptyList()
        return analyze(owner) {
            val symbol = owner.symbol as? KaClassSymbol ?: return@analyze emptyList()
            symbol.memberScope.callables
                .filter { it.modality == KaSymbolModality.ABSTRACT && !isGeneric(it) }
                .mapNotNull { member ->
                    val receiver = member.receiverParameter?.let { "${sourceOf(it.returnType)}." }.orEmpty()
                    when (member) {
                        is KaNamedFunctionSymbol -> {
                            val words = listOfNotNull("override", "suspend".takeIf { member.isSuspend }).joinToString(" ")
                            val parameters = member.valueParameters.joinToString { parameter ->
                                "vararg ".takeIf { parameter.isVararg }.orEmpty() + "${parameter.name.render()}: ${sourceOf(parameter.returnType)}"
                            }
                            val type = if (member.returnType.isUnitType) "" else ": ${sourceOf(member.returnType)}"
                            "$words fun $receiver${member.name.render()}($parameters)$type {\n$TODO\n}"
                        }
                        is KaPropertySymbol -> {
                            val setter = if (member.isVal) "" else "\nset(value) {\n$TODO\n}"
                            "override ${if (member.isVal) "val" else "var"} $receiver${member.name.render()}: ${sourceOf(member.returnType)}\nget() = $TODO$setter"
                        }
                        else -> null
                    }
                }.toList()
        }
    }

    /** Full names, as the expect's file may not import them, except for Kotlin's own. */
    @OptIn(KaExperimentalApi::class)
    private fun KaSession.sourceOf(type: KaType): String =
        type.lowerBoundIfFlexible().render(KaTypeRendererForSource.WITH_QUALIFIED_NAMES, Variance.INVARIANT).replace(KOTLIN_PACKAGES, "")

    /** An expect class can't call its superclass's constructor. The actual one has to. */
    private fun superConstructorCall(owner: KtClassOrObject, type: KtTypeReference?): String {
        if (type == null || owner is KtClass && owner.isInterface()) return ""
        if (owner.primaryConstructor == null && owner.secondaryConstructors.isNotEmpty()) return ""
        val isClass = analyze(type) { (type.type.symbol as? KaClassSymbol)?.classKind == KaClassKind.CLASS }
        return if (isClass) "()" else ""
    }

    private fun hasBody(declaration: KtDeclaration): Boolean {
        if (declaration.hasModifier(KtTokens.ABSTRACT_KEYWORD) || declaration.hasModifier(KtTokens.EXTERNAL_KEYWORD)) return false
        val owner = declaration.containingClassOrObject
        // In an expect interface, only a member marked open has a default body in the actual one.
        return !(owner is KtClass && owner.isInterface()) || declaration.hasModifier(KtTokens.OPEN_KEYWORD)
    }

    /** Annotations and keywords, with `actual` after the visibility, where the coding conventions put it. */
    private fun modifiers(declaration: KtModifierListOwner): String {
        val annotations = declaration.annotationEntries.filter { it.shortName?.asString() !in DROPPED_ANNOTATIONS }.map(::annotation).toMutableList()
        val words = modifierWords(declaration)
        if (forJvm && "value" in words && declaration.annotationEntries.none { it.shortName?.asString() == "JvmInline" }) annotations += "@JvmInline"
        val (visibility, others) = words.partition { it in VISIBILITIES }
        return annotations.joinToString("") { "$it\n" } + (visibility + "actual" + others).joinToString("") { "$it " }
    }

    private fun modifierWords(declaration: KtModifierListOwner): List<String> =
        generateSequence(declaration.modifierList?.firstChild) { it.nextSibling }
            .filter { it.node.elementType in KtTokens.MODIFIER_KEYWORDS && it.node.elementType != KtTokens.EXPECT_KEYWORD }
            .map { it.text }.toList()

    /** From `fun` or `val` to the end, without default arguments. */
    private fun header(declaration: KtDeclaration): String {
        val modifiers = declaration.modifierList
        return OneLine(skip = { it === modifiers || isAccessor(it) || isDefaultValue(it) }, replace = ::fullName).add(declaration).toString()
    }

    private fun text(element: PsiElement?): String =
        OneLine(
            skip = ::isDefaultValue,
            // `val` in a constructor declares a member, which needs its own `actual`.
            before = { leaf -> "actual".takeIf { (leaf.parent as? KtParameter)?.valOrVarKeyword === leaf } },
            replace = ::fullName,
        ).add(element).toString()

    /** The full name, where the short one would mean something else in the actual's file. */
    private fun fullName(leaf: PsiElement): String? {
        val reference = leaf.parent as? KtSimpleNameExpression ?: return null
        if (names == null || !reference.isFirstInName()) return null
        val name = resolved(reference) ?: return null
        val written = reference.getReferencedName()
        return if (names.isTaken(written, name, importOf(reference, name) != null)) name.render() else null
    }

    private fun KtSimpleNameExpression.isFirstInName(): Boolean = when (val parent = parent) {
        is KtUserType -> parent.qualifier == null
        is KtQualifiedExpression -> parent.receiverExpression === this
        else -> true
    }

    private fun resolved(reference: KtSimpleNameExpression): FqName? = reference.mainReference.resolve()?.let(::fqNameOf)

    private fun isAccessor(element: PsiElement) = element is KtPropertyAccessor

    private fun isDefaultValue(element: PsiElement): Boolean {
        val parameter = element.parent as? KtParameter ?: return false
        return element === parameter.defaultValue || element === parameter.equalsToken
    }

    /** The expect file's own imports that the stub uses. A star import becomes the exact name. */
    private fun importsFor(expect: KtNamedDeclaration, text: String): List<ImportPath> {
        val words = WORD.findAll(text).mapTo(HashSet()) { it.value }
        val optIns = expect.containingKtFile.annotationEntries.filter { it.isOptIn() }
        return (listOf(expect) + optIns).flatMap { it.collectDescendantsOfType<KtSimpleNameExpression>() }
            .filter { it.getReferencedName() in words && it.isFirstInName() }
            .mapNotNull { reference ->
                val name = resolved(reference)
                importOf(reference, name)?.takeIf { name == null || names?.isTaken(reference.getReferencedName(), name, true) != true }
            }
            .distinct()
    }

    /** The import in the expect's file that [reference] relies on, or null if it needs none. */
    private fun importOf(reference: KtSimpleNameExpression, name: FqName?): ImportPath? {
        val paths = reference.containingKtFile.importDirectives.mapNotNull { it.importPath }
        val written = reference.getReferencedName()
        return paths.firstOrNull { !it.isAllUnder && it.importedName?.asString() == written }
            ?: name?.takeIf { paths.any { path -> path.isAllUnder && path.fqName == it.parentOrNull() } }?.let { ImportPath(it, false) }
    }

    private fun FqName.parentOrNull(): FqName? = if (isRoot) null else parent()

    private companion object {
        const val TODO = "TODO(\"Not yet implemented\")"
        val VISIBILITIES = setOf("public", "protected", "internal", "private")

        /**
         * The compiler warns if an actual lacks an annotation its expect has, so the rest are kept.
         * OptionalExpectation only means something on the expect, and Suppress is about the expect's own code.
         */
        val DROPPED_ANNOTATIONS = setOf("OptionalExpectation", "Suppress")
        /** Imported by default. */
        val KOTLIN_PACKAGES = Regex("""(?<![\w.])kotlin\.(collections\.)?(?=[A-Z])""")
        val WORD = Regex("""[\p{L}_][\p{L}\p{N}_]*""")
    }
}
