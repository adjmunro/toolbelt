package nz.adjmunro.toolbelt.brackets

import com.intellij.json.JsonElementTypes
import com.intellij.json.JsonLanguage
import com.intellij.lang.Language
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lang.java.JavaLanguage
import com.intellij.lang.xml.XMLLanguage
import com.intellij.psi.JavaTokenType
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.source.tree.JavaElementType
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet
import com.intellij.psi.xml.XmlTokenType
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.plugins.groovy.GroovyLanguage
import org.jetbrains.plugins.groovy.lang.psi.GroovyElementTypes
import org.jetbrains.yaml.YAMLLanguage
import org.jetbrains.yaml.YAMLTokenTypes
import org.toml.lang.TomlLanguage
import org.toml.lang.psi.TomlElementTypes

enum class BracketKind { ROUND, SQUARE, CURLY, ANGLE, TAG }

/** What one token type means to the scanner. */
enum class Role(val kind: BracketKind, val opens: Boolean) {
    ROUND_OPEN(BracketKind.ROUND, true),
    ROUND_CLOSE(BracketKind.ROUND, false),
    SQUARE_OPEN(BracketKind.SQUARE, true),
    SQUARE_CLOSE(BracketKind.SQUARE, false),
    CURLY_OPEN(BracketKind.CURLY, true),
    CURLY_CLOSE(BracketKind.CURLY, false),

    /** Only a bracket when its parent is one of [BracketGrammar.angleParents]. */
    ANGLE_OPEN(BracketKind.ANGLE, true),
    ANGLE_CLOSE(BracketKind.ANGLE, false),

    TAG_START(BracketKind.TAG, true),
    TAG_NAME(BracketKind.TAG, true),
    TAG_END(BracketKind.TAG, true),
    TAG_CLOSE_START(BracketKind.TAG, false),
    TAG_EMPTY_END(BracketKind.TAG, false),
}

class BracketGrammar private constructor(
    language: Language,
    private val roles: Map<IElementType, Role>,
    val angleParents: TokenSet = TokenSet.EMPTY,
    /** Elements where `[[` is one bracket, not two nested ones. */
    val doubledIn: TokenSet = TokenSet.EMPTY,
    /** Nesting is shown by indentation, so guides follow lines and not brackets. */
    val indentScoped: Boolean = false,
) {
    // KDoc and Javadoc links parse into real bracket tokens, so comments must not be entered at all.
    val comments: TokenSet = LanguageParserDefinitions.INSTANCE.forLanguage(language)?.commentTokens ?: TokenSet.EMPTY

    fun role(type: IElementType): Role? = roles[type]

    companion object {
        private val kotlin by lazy {
            BracketGrammar(
                KotlinLanguage.INSTANCE,
                mapOf(
                    KtTokens.LPAR to Role.ROUND_OPEN,
                    KtTokens.RPAR to Role.ROUND_CLOSE,
                    KtTokens.LBRACKET to Role.SQUARE_OPEN,
                    KtTokens.RBRACKET to Role.SQUARE_CLOSE,
                    KtTokens.LBRACE to Role.CURLY_OPEN,
                    KtTokens.RBRACE to Role.CURLY_CLOSE,
                    KtTokens.LONG_TEMPLATE_ENTRY_START to Role.CURLY_OPEN,
                    KtTokens.LONG_TEMPLATE_ENTRY_END to Role.CURLY_CLOSE,
                    KtTokens.LT to Role.ANGLE_OPEN,
                    KtTokens.GT to Role.ANGLE_CLOSE,
                ),
                TokenSet.create(KtNodeTypes.TYPE_ARGUMENT_LIST, KtNodeTypes.TYPE_PARAMETER_LIST),
            )
        }
        private val java by lazy {
            BracketGrammar(
                JavaLanguage.INSTANCE,
                mapOf(
                    JavaTokenType.LPARENTH to Role.ROUND_OPEN,
                    JavaTokenType.RPARENTH to Role.ROUND_CLOSE,
                    JavaTokenType.LBRACKET to Role.SQUARE_OPEN,
                    JavaTokenType.RBRACKET to Role.SQUARE_CLOSE,
                    JavaTokenType.LBRACE to Role.CURLY_OPEN,
                    JavaTokenType.RBRACE to Role.CURLY_CLOSE,
                    JavaTokenType.LT to Role.ANGLE_OPEN,
                    JavaTokenType.GT to Role.ANGLE_CLOSE,
                ),
                TokenSet.create(JavaElementType.REFERENCE_PARAMETER_LIST, JavaElementType.TYPE_PARAMETER_LIST),
            )
        }
        private val groovy by lazy {
            BracketGrammar(
                GroovyLanguage,
                mapOf(
                    GroovyElementTypes.T_LPAREN to Role.ROUND_OPEN,
                    GroovyElementTypes.T_RPAREN to Role.ROUND_CLOSE,
                    GroovyElementTypes.T_LBRACK to Role.SQUARE_OPEN,
                    GroovyElementTypes.T_RBRACK to Role.SQUARE_CLOSE,
                    GroovyElementTypes.T_LBRACE to Role.CURLY_OPEN,
                    GroovyElementTypes.T_RBRACE to Role.CURLY_CLOSE,
                    GroovyElementTypes.T_LT to Role.ANGLE_OPEN,
                    GroovyElementTypes.T_GT to Role.ANGLE_CLOSE,
                ),
                TokenSet.create(GroovyElementTypes.TYPE_ARGUMENT_LIST, GroovyElementTypes.TYPE_PARAMETER_LIST),
            )
        }
        private val json by lazy {
            BracketGrammar(
                JsonLanguage.INSTANCE,
                mapOf(
                    JsonElementTypes.L_BRACKET to Role.SQUARE_OPEN,
                    JsonElementTypes.R_BRACKET to Role.SQUARE_CLOSE,
                    JsonElementTypes.L_CURLY to Role.CURLY_OPEN,
                    JsonElementTypes.R_CURLY to Role.CURLY_CLOSE,
                ),
            )
        }
        private val toml by lazy {
            BracketGrammar(
                TomlLanguage,
                mapOf(
                    TomlElementTypes.L_BRACKET to Role.SQUARE_OPEN,
                    TomlElementTypes.R_BRACKET to Role.SQUARE_CLOSE,
                    TomlElementTypes.L_CURLY to Role.CURLY_OPEN,
                    TomlElementTypes.R_CURLY to Role.CURLY_CLOSE,
                ),
                doubledIn = TokenSet.create(TomlElementTypes.TABLE_HEADER),
            )
        }
        private val yaml by lazy {
            BracketGrammar(
                YAMLLanguage.INSTANCE,
                mapOf(
                    YAMLTokenTypes.LBRACKET to Role.SQUARE_OPEN,
                    YAMLTokenTypes.RBRACKET to Role.SQUARE_CLOSE,
                    YAMLTokenTypes.LBRACE to Role.CURLY_OPEN,
                    YAMLTokenTypes.RBRACE to Role.CURLY_CLOSE,
                ),
                indentScoped = true,
            )
        }
        private val xml by lazy {
            BracketGrammar(
                XMLLanguage.INSTANCE,
                mapOf(
                    XmlTokenType.XML_START_TAG_START to Role.TAG_START,
                    XmlTokenType.XML_NAME to Role.TAG_NAME,
                    XmlTokenType.XML_TAG_NAME to Role.TAG_NAME,
                    XmlTokenType.XML_TAG_END to Role.TAG_END,
                    XmlTokenType.XML_END_TAG_START to Role.TAG_CLOSE_START,
                    XmlTokenType.XML_EMPTY_ELEMENT_END to Role.TAG_EMPTY_END,
                ),
            )
        }

        /** The grammar for [file], or null when the language is out of scope. HTML is a kind of XML here. */
        fun of(file: PsiFile): BracketGrammar? {
            val language = file.viewProvider.baseLanguage
            return when {
                language.isKindOf(KotlinLanguage.INSTANCE) -> kotlin
                language.isKindOf(JavaLanguage.INSTANCE) -> java
                language.isKindOf(GroovyLanguage) -> groovy
                language.isKindOf(XMLLanguage.INSTANCE) -> xml
                language.isKindOf(JsonLanguage.INSTANCE) -> json
                language.isKindOf(TomlLanguage) -> toml
                language.isKindOf(YAMLLanguage.INSTANCE) -> yaml
                else -> null
            }
        }
    }
}
