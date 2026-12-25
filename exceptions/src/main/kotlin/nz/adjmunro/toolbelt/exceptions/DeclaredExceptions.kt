package nz.adjmunro.toolbelt.exceptions

import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySetterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSamConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.findClass
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.asJava.LightClassUtil
import org.jetbrains.kotlin.asJava.toLightMethods
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.org.objectweb.asm.ClassReader
import org.jetbrains.org.objectweb.asm.ClassVisitor
import org.jetbrains.org.objectweb.asm.MethodVisitor
import org.jetbrains.org.objectweb.asm.Opcodes
import org.jetbrains.org.objectweb.asm.Type

internal val THROWS = setOf(ClassId.fromString("kotlin/Throws"), ClassId.fromString("kotlin/jvm/Throws"))

context(_: KaSession)
internal fun KaCallableSymbol.hasThrowsAnnotation(): Boolean = annotations.any { it.classId in THROWS }

/**
 * What a function, constructor or accessor says it throws: `@Throws`, Java's `throws`, and the
 * `expect` declaration's when this is an `actual`. [typeArgument] fills in a generic `throws X`.
 */
context(_: KaSession)
internal fun declaredExceptions(
    symbol: KaCallableSymbol,
    useSite: KtElement,
    typeArgument: (String) -> KaType? = { null },
): List<ExceptionType> {
    // `Interceptor { }` creates an object. Its source is the interface, whose method may well throw.
    if (symbol is KaSamConstructorSymbol) return emptyList()
    val annotated = symbol.annotations.filter { it.classId in THROWS }
        .flatMap { annotation -> annotation.arguments.flatMap { it.expression.classLiterals() } }
    val fromPsi = when (val psi = symbol.psi) {
        is PsiMethod -> psi.throwsList.referencedTypes.mapNotNull { thrown ->
            val typeParameter = thrown.resolve() as? PsiTypeParameter
            if (typeParameter != null) typeArgument(typeParameter.name.orEmpty()) else thrown.toKotlinType(useSite)
        }
        // @Throws isn't kept in class files, but the compiler turns it into a throws clause that is.
        is KtDeclaration -> if (annotated.isEmpty() && psi.isCompiledAndMayThrow()) {
            compiledExceptions(psi, setter = symbol is KaPropertySetterSymbol).mapNotNull { findClass(it)?.defaultType }
        } else {
            emptyList()
        }
        else -> emptyList()
    }
    val expected = symbol.expectedDeclarations().flatMap { declaredExceptions(it, useSite, typeArgument) }
    return ((annotated + fromPsi).mapNotNull { it.asException() } + expected).distinct()
}

private fun KaAnnotationValue.classLiterals(): List<KaType> = when (this) {
    is KaAnnotationValue.ArrayValue -> values.flatMap { it.classLiterals() }
    is KaAnnotationValue.ClassLiteralValue -> listOf(type)
    else -> emptyList()
}

/** Building a light class costs milliseconds, and in the stdlib only `kotlin.io.path` declares anything. */
private fun KtDeclaration.isCompiledAndMayThrow(): Boolean {
    val file = containingKtFile
    if (!file.isCompiled) return false
    val packageName = file.packageFqName.asString()
    return packageName == "kotlin.io.path" || packageName != "kotlin" && !packageName.startsWith("kotlin.")
}

private class CompiledExceptions(val main: List<ClassId>, val setter: List<ClassId>)

private fun compiledExceptions(declaration: KtDeclaration, setter: Boolean): List<ClassId> {
    val cached = CachedValuesManager.getCachedValue(declaration) {
        val property = declaration as? KtProperty ?: (declaration as? KtPropertyAccessor)?.property
        val accessors = property?.let(LightClassUtil::getLightClassPropertyMethods)
        val result = if (accessors != null) {
            CompiledExceptions(listOfNotNull(accessors.getter).thrownClasses(), listOfNotNull(accessors.setter).thrownClasses())
        } else {
            val methods = declaration.toLightMethods()
            CompiledExceptions(if (methods.isEmpty()) facadePartExceptions(declaration) else methods.thrownClasses(), emptyList())
        }
        CachedValueProvider.Result.create(result, ProjectRootModificationTracker.getInstance(declaration.project))
    }
    return if (setter) cached.setter else cached.main
}

/**
 * `kotlin.io.path` and Okio's `File.source()` come from a `@JvmMultifileClass`, whose light class has no
 * methods. Their code is in `PathsKt__PathUtilsKt.class` and the like, next to the facade.
 */
private fun facadePartExceptions(declaration: KtDeclaration): List<ClassId> {
    val function = declaration as? KtNamedFunction ?: return emptyList()
    val facade = function.takeIf { it.isTopLevel }?.containingKtFile?.virtualFile ?: return emptyList()
    val parameters = function.valueParameters.size +
        (if (function.receiverTypeReference != null) 1 else 0) +
        (if (function.hasModifier(KtTokens.SUSPEND_KEYWORD)) 1 else 0)
    val thrown = LinkedHashSet<String>()
    val visitor = object : ClassVisitor(Opcodes.API_VERSION) {
        override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<String>?): MethodVisitor? {
            if (name == function.name && Type.getArgumentCount(descriptor) == parameters) thrown += exceptions.orEmpty()
            return null
        }
    }
    facade.parent.children
        .filter { it.extension == "class" && it.name.startsWith(facade.nameWithoutExtension + "__") }
        .forEach { ClassReader(it.contentsToByteArray()).accept(visitor, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG) }
    val psiFacade = JavaPsiFacade.getInstance(function.project)
    return thrown.mapNotNull { psiFacade.findClass(it.replace('/', '.').replace('$', '.'), function.resolveScope)?.toClassId() }
}

private fun List<PsiMethod>.thrownClasses(): List<ClassId> =
    flatMap { it.throwsList.referencedTypes.asList() }.mapNotNull(PsiClassType::resolve).mapNotNull(PsiClass::toClassId).distinct()

private fun PsiClass.toClassId(): ClassId? {
    val name = qualifiedName ?: return null
    val outer = containingClass
    if (outer != null) return outer.toClassId()?.createNestedClassId(Name.identifier(this.name ?: return null))
    return if (name == "java.lang.Throwable") THROWABLE else ClassId.topLevel(FqName(name))
}
