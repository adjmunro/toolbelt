package nz.adjmunro.toolbelt.expectactual

import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotation
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction

/** Joins source text on one line, without comments and with single spaces. */
internal class OneLine(
    private val skip: (PsiElement) -> Boolean = { false },
    private val before: (PsiElement) -> String? = { null },
    private val replace: (PsiElement) -> String? = { null },
) {
    private val out = StringBuilder()
    private var space = false

    fun add(element: PsiElement?): OneLine {
        when {
            element == null || element is PsiComment || skip(element) -> Unit
            element is PsiWhiteSpace -> space = true
            element.firstChild == null -> token(element)
            else -> {
                before(element)?.let { word(it) }
                var child = element.firstChild
                while (child != null) {
                    add(child)
                    child = child.nextSibling
                }
            }
        }
        return this
    }

    fun word(text: String) {
        if (text.isEmpty()) return
        if (out.isNotEmpty()) out.append(' ')
        out.append(text).append(' ')
        space = false
    }

    private fun token(leaf: PsiElement) {
        if (leaf.textLength == 0) return
        before(leaf)?.let { word(it) }
        val closes = leaf.node.elementType.let { it == KtTokens.COMMA || it == KtTokens.RPAR }
        if (space && !closes && out.isNotEmpty() && !out.endsWith("(") && !out.endsWith(" ")) out.append(' ')
        out.append(replace(leaf) ?: leaf.text)
        space = false
    }

    override fun toString(): String = out.toString().trim()
}

/** `expect fun greet(name: String = "you"): String`. No KDoc, annotations or class body. */
internal fun signatureOf(declaration: KtDeclaration): String {
    val body = (declaration as? KtClassOrObject)?.body
    return OneLine(skip = { it === body || it is KtAnnotationEntry || it is KtAnnotation }).add(declaration).toString()
}

/** `greet(name: String): String` or `Platform`: what tells overloads apart in a list. */
internal fun labelOf(declaration: KtDeclaration): String {
    if (declaration is KtConstructor<*>) return "constructor" + OneLine().add(declaration.valueParameterList)
    if (declaration !is KtCallableDeclaration) {
        return (declaration as? KtNamedDeclaration)?.name ?: signatureOf(declaration)
    }
    val receiver = declaration.receiverTypeReference?.let { "${OneLine().add(it)}." }.orEmpty()
    val parameters = (declaration as? KtNamedFunction)?.valueParameterList?.let { OneLine().add(it).toString() }.orEmpty()
    val type = declaration.typeReference?.let { ": ${OneLine().add(it)}" }.orEmpty()
    return receiver + declaration.name.orEmpty() + parameters + type
}
