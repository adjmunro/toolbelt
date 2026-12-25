package nz.adjmunro.toolbelt.projectpaths

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrAssignmentExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrMethodCall
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrNewExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.literals.GrLiteral

/** What a settings script says by itself, without running it. */
internal data class SettingsScript(
    /** Full paths, without the parents Gradle creates for them. */
    val includes: Set<String>,
    /** Custom `projectDir` by path, relative to the settings directory. Null when it can't be read. */
    val projectDirs: Map<String, String?>,
    val buildFileNames: Map<String, String>,
    /** A `projectDir` is set for some project we can't name, so any directory might be anywhere. */
    val movesUnknownProjects: Boolean,
    /** Projects may be included by code we can't read, such as a loop, a helper or an applied script. */
    val hidesIncludes: Boolean,
) {
    companion object {
        fun parse(file: PsiFile): SettingsScript {
            val includes = LinkedHashSet<String>()
            val projectDirs = HashMap<String, String?>()
            val buildFileNames = HashMap<String, String>()
            var movesUnknownProjects = false
            var hidesIncludes = false

            fun isRead(argument: PsiElement?) =
                argument != null && pathLiteral(argument, inSettings = true)?.kind == CallKind.INCLUDE

            fun call(name: String?, arguments: List<PsiElement?>, argumentNames: List<String?>) {
                when (name) {
                    "include" -> if (!arguments.all(::isRead)) hidesIncludes = true
                    "includeFlat" -> hidesIncludes = true
                    "apply" -> if ("from" in argumentNames) hidesIncludes = true
                    "setProjectDir" -> movesUnknownProjects = true
                }
            }

            fun assign(property: String, target: String?, value: () -> String?) {
                if (property == "buildFileName") {
                    if (target != null) value()?.let { buildFileNames[target] = it }
                } else if (target == null) {
                    movesUnknownProjects = true
                } else {
                    projectDirs[target] = value()
                }
            }

            PsiTreeUtil.processElements(file) { element ->
                pathLiteral(element, inSettings = true)
                    ?.takeIf { it.kind == CallKind.INCLUDE }
                    ?.absolutePath(null)
                    ?.let { includes += it }

                when (element) {
                    is KtBinaryExpression -> if (element.operationToken == KtTokens.EQ) {
                        val left = element.left
                        val property = when (left) {
                            is KtQualifiedExpression -> (left.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
                            is KtNameReferenceExpression -> left.getReferencedName()
                            else -> null
                        }
                        if (property in ASSIGNED_PROPERTIES) {
                            val target = (left as? KtQualifiedExpression)?.receiverExpression?.let(::kotlinTarget)
                            assign(property!!, target) { element.right?.let { kotlinFile(it, property) } }
                        }
                    }
                    is GrAssignmentExpression -> {
                        val left = element.lValue as? GrReferenceExpression
                        val property = left?.referenceName
                        if (property in ASSIGNED_PROPERTIES) {
                            val target = left!!.qualifierExpression?.let(::groovyTarget)
                            assign(property!!, target) { element.rValue?.let { groovyFile(it, property) } }
                        }
                    }
                    is KtCallExpression -> call(
                        element.calleeName(),
                        element.valueArguments.map { it.getArgumentExpression() },
                        element.valueArguments.map { it.getArgumentName()?.asName?.asString() },
                    )
                    // `forEach(::include)`
                    is KtCallableReferenceExpression ->
                        if (element.callableReference.getReferencedName() == "include") hidesIncludes = true
                    is GrMethodCall -> call(
                        (element.invokedExpression as? GrReferenceExpression)?.referenceName,
                        element.expressionArguments.toList(),
                        element.namedArguments.map { it.labelName },
                    )
                    // `each(this.&include)`
                    is GrReferenceExpression -> if (element.referenceName == "include" &&
                        (element.parent as? GrMethodCall)?.invokedExpression != element
                    ) {
                        hidesIncludes = true
                    }
                }
                true
            }
            return SettingsScript(includes, projectDirs, buildFileNames, movesUnknownProjects, hidesIncludes)
        }

        private val ASSIGNED_PROPERTIES = setOf("projectDir", "buildFileName")

        /** The path in `project(":a").projectDir`, or `:` for `rootProject.buildFileName`. */
        private fun kotlinTarget(receiver: KtExpression): String? {
            val last = if (receiver is KtQualifiedExpression) receiver.selectorExpression else receiver
            if (last is KtNameReferenceExpression && last.getReferencedName() == "rootProject") return ":"
            val call = last as? KtCallExpression ?: return null
            val argument = call.valueArguments.singleOrNull()?.getArgumentExpression() ?: return null
            return pathLiteral(argument, inSettings = true)?.absolutePath(null)
        }

        private fun groovyTarget(receiver: GrExpression): String? {
            if (receiver is GrReferenceExpression && receiver.referenceName == "rootProject") return ":"
            val argument = (receiver as? GrMethodCall)?.expressionArguments?.singleOrNull() ?: return null
            return pathLiteral(argument, inSettings = true)?.absolutePath(null)
        }

        /** Reads `file("x")`, `File(rootDir, "x")`, `rootDir.resolve("x")` and a plain `"x"`. */
        private fun kotlinFile(value: KtExpression, property: String): String? {
            if (value is KtStringTemplateExpression) return value.plainValue().takeIf { property == "buildFileName" }
            val call = (if (value is KtQualifiedExpression) value.selectorExpression else value) as? KtCallExpression
                ?: return null
            val arguments = call.valueArguments.map { it.getArgumentExpression() }
            val path = when (call.calleeName()) {
                "file" -> arguments.singleOrNull()
                "File" -> arguments.takeIf { it.size == 2 && it[0]?.text in SETTINGS_DIRS }?.get(1)
                "resolve" -> arguments.singleOrNull()
                    .takeIf { (value as? KtQualifiedExpression)?.receiverExpression?.text in SETTINGS_DIRS }
                else -> null
            }
            return (path as? KtStringTemplateExpression)?.plainValue()
        }

        private fun groovyFile(value: GrExpression, property: String): String? {
            fun GrExpression.string() = (this as? GrLiteral)?.value as? String
            return when (value) {
                is GrLiteral -> value.string().takeIf { property == "buildFileName" }
                is GrMethodCall -> value.expressionArguments.singleOrNull()
                    ?.takeIf { (value.invokedExpression as? GrReferenceExpression)?.referenceName == "file" }
                    ?.string()
                is GrNewExpression -> {
                    val arguments = value.argumentList?.expressionArguments
                    arguments?.takeIf {
                        value.referenceElement?.referenceName == "File" && it.size == 2 && it[0].text in SETTINGS_DIRS
                    }?.get(1)?.string()
                }
                else -> null
            }
        }

        private val SETTINGS_DIRS = setOf("rootDir", "settingsDir", "rootProject.projectDir")
    }
}

/** Every `include` literal in a settings script. */
internal fun includeLiterals(file: PsiElement): List<PathLiteral> =
    PsiTreeUtil.collectElements(file) { true }
        .mapNotNull { pathLiteral(it, inSettings = true) }
        .filter { it.kind == CallKind.INCLUDE }
