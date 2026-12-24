package dev.toolbelt.brackets

import com.intellij.lang.ASTNode
import com.intellij.openapi.editor.Document
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiCompiledFile
import com.intellij.psi.PsiFile
import it.unimi.dsi.fastutil.ints.IntArrayList

/**
 * Builds a [BracketModel] in one walk over the syntax tree, so the cost is linear in the file's length.
 * Needs a read action and a committed document.
 */
class BracketScanner private constructor(
    private val grammar: BracketGrammar,
    private val document: Document,
    private val settings: BracketsSettings.Data,
    private val tabSize: Int,
) {
    private val text = document.immutableCharSequence

    private val starts = IntArrayList()
    private val ends = IntArrayList()
    private val roles = ArrayList<Role>()

    /** For tags: which tag a token belongs to. */
    private val tagOfToken = IntArrayList()
    private val tags = ArrayList<Tag>()
    private val openTags = ArrayList<Tag>()

    private class Tag(val node: ASTNode, val index: Int, val parent: Int, val start: Int) {
        var closeStart = -1
        var end = -1
        val isClosed get() = end >= 0
    }

    private fun scan(root: ASTNode): BracketModel {
        collect(root)
        val pairs = if (tags.isEmpty()) matchBrackets() else matchTags()
        val brackets = colouredRanges(pairs.depths)
        val scopes = pairs.scopes()
        return when {
            !settings.guides -> BracketModel(document.modificationStamp, brackets, scopes, Ranges.EMPTY, Scopes.EMPTY, IntArray(0))
            grammar.indentScoped -> withIndentGuides(brackets, scopes)
            else -> withBracketGuides(brackets, scopes, pairs)
        }
    }

    // Walking the tree

    private fun collect(root: ASTNode) {
        // Summing leaf lengths keeps this linear. ASTNode.getStartOffset walks up and left on each call.
        var offset = 0
        var node = root
        var visited = 0
        while (true) {
            if (++visited and 0x3FF == 0) ProgressManager.checkCanceled()
            val child = if (grammar.comments.contains(node.elementType)) null else node.firstChildNode
            if (child != null) {
                node = child
                continue
            }
            val length = node.textLength
            val role = if (length > 0) grammar.role(node.elementType) else null
            if (role != null) addToken(node, role, offset, length)
            offset += length
            while (node !== root && node.treeNext == null) node = node.treeParent
            if (node === root) return
            node = node.treeNext
        }
    }

    private fun addToken(node: ASTNode, role: Role, offset: Int, length: Int) {
        val parent = node.treeParent ?: return
        when (role.kind) {
            BracketKind.ANGLE -> if (!grammar.angleParents.contains(parent.elementType)) return
            BracketKind.TAG -> return addTagToken(parent, role, offset, length)
            BracketKind.SQUARE -> if (grammar.doubledIn.contains(parent.elementType)) {
                val last = starts.size - 1
                if (last >= 0 && roles[last] == role && ends.getInt(last) == offset) {
                    ends.set(last, offset + length)
                    return
                }
            }
            else -> {}
        }
        // Kotlin's template opener is `${`, or `$${` with more dollars. Only the brace is a bracket.
        add(role, offset + length - 1, offset + length, -1)
    }

    private fun add(role: Role, start: Int, end: Int, tag: Int) {
        starts.add(start)
        ends.add(end)
        roles.add(role)
        tagOfToken.add(tag)
    }

    private fun addTagToken(parent: ASTNode, role: Role, offset: Int, length: Int) {
        if (role == Role.TAG_START) {
            openTags.add(Tag(parent, tags.size, openTagAround(parent)?.index ?: -1, offset).also { tags.add(it) })
        }
        // Anything else that shares these token types, such as an attribute name, has another parent.
        val tag = openTags.lastOrNull { it.node === parent } ?: return
        add(role, offset, offset + length, tag.index)
        when (role) {
            Role.TAG_CLOSE_START -> tag.closeStart = offset
            Role.TAG_EMPTY_END -> {
                tag.closeStart = offset
                tag.end = offset + length
            }
            Role.TAG_END -> if (tag.closeStart >= 0) tag.end = offset + length
            else -> {}
        }
    }

    /** Drops tags that ended before [node] and returns the one around it. */
    private fun openTagAround(node: ASTNode): Tag? {
        while (openTags.isNotEmpty()) {
            val candidate = openTags.last()
            var ancestor = node.treeParent
            // Only non-tag elements, such as an XML document or an outer template, can sit between two tags.
            while (ancestor != null && ancestor !== candidate.node && ancestor.elementType !== node.elementType) {
                ancestor = ancestor.treeParent
            }
            if (ancestor === candidate.node) return candidate
            openTags.removeLast()
        }
        return null
    }

    // Pairing

    /** [depths] has one entry per token, -1 for a bracket without a partner. */
    private inner class Pairs(
        val depths: IntArray,
        val openStarts: IntArray,
        val openEnds: IntArray,
        val closeStarts: IntArray,
        val closeEnds: IntArray,
        val parents: IntArray,
        val pairDepths: IntArray,
    ) {
        fun scopes() = Scopes(openStarts, closeEnds, openEnds, closeStarts, parents)
    }

    private fun matchTags(): Pairs {
        // A tag that isn't closed yet adds no level. Otherwise typing `<a>` would recolour all that follows it.
        val levels = IntArray(tags.size)
        val scopeOf = IntArray(tags.size)
        var scopeCount = 0
        for (tag in tags) {
            val parent = tag.parent
            levels[tag.index] = if (parent < 0) 0 else levels[parent] + if (tags[parent].isClosed) 1 else 0
            scopeOf[tag.index] = if (tag.isClosed) scopeCount++ else if (parent < 0) -1 else scopeOf[parent]
        }
        val closed = tags.filter { it.isClosed }
        return Pairs(
            depths = IntArray(starts.size) { levels[tagOfToken.getInt(it)] },
            openStarts = IntArray(scopeCount) { closed[it].start },
            openEnds = IntArray(scopeCount) { closed[it].start + 1 },
            closeStarts = IntArray(scopeCount) { closed[it].closeStart },
            closeEnds = IntArray(scopeCount) { closed[it].end },
            parents = IntArray(scopeCount) { if (closed[it].parent < 0) -1 else scopeOf[closed[it].parent] },
            pairDepths = IntArray(scopeCount) { levels[closed[it].index] },
        )
    }

    private fun matchBrackets(): Pairs {
        val partner = matchStrictly() ?: matchWithRecovery()
        val depths = IntArray(starts.size) { -1 }
        val openTokens = IntArrayList()
        val parents = IntArrayList()
        val stack = IntArrayList()
        for (token in 0 until starts.size) {
            if (partner[token] < 0) continue
            if (roles[token].opens) {
                depths[token] = stack.size
                parents.add(if (stack.isEmpty) -1 else stack.topInt())
                stack.push(openTokens.size)
                openTokens.add(token)
            } else {
                stack.popInt()
                depths[token] = stack.size
            }
        }
        val count = openTokens.size
        fun open(pair: Int) = openTokens.getInt(pair)
        fun close(pair: Int) = partner[open(pair)]
        return Pairs(
            depths = depths,
            openStarts = IntArray(count) { starts.getInt(open(it)) },
            openEnds = IntArray(count) { ends.getInt(open(it)) },
            closeStarts = IntArray(count) { starts.getInt(close(it)) },
            closeEnds = IntArray(count) { ends.getInt(close(it)) },
            parents = parents.toIntArray(),
            pairDepths = IntArray(count) { depths[open(it)] },
        )
    }

    /** The partner of each token, or null if the file isn't balanced. */
    private fun matchStrictly(): IntArray? {
        val partner = IntArray(starts.size) { -1 }
        val stack = IntArrayList()
        for (token in 0 until starts.size) {
            if (roles[token].opens) {
                stack.push(token)
            } else {
                if (stack.isEmpty) return null
                val open = stack.popInt()
                if (roles[open].kind != roles[token].kind) return null
                partner[open] = token
                partner[token] = open
            }
        }
        return partner.takeIf { stack.isEmpty }
    }

    private fun matchWithRecovery(): IntArray {
        val lines = IntArray(starts.size) { document.getLineNumber(starts.getInt(it)) }
        val indents = IntArray(starts.size) { indentOf(lines[it]) }
        val startsLine = BooleanArray(starts.size) { starts.getInt(it) == contentStart(lines[it]) }
        return BracketRecovery(roles, lines, indents, startsLine).match()
    }

    private fun colouredRanges(depths: IntArray): Ranges {
        val result = Ranges.Builder()
        for (token in 0 until starts.size) {
            if (depths[token] < 0 || !settings.colours(roles[token].kind)) continue
            result.add(starts.getInt(token), ends.getInt(token), depths[token] % BracketColors.COUNT)
        }
        return result.build()
    }

    // Guides

    private fun withBracketGuides(brackets: Ranges, scopes: Scopes, pairs: Pairs): BracketModel {
        val guideEnds = IntArray(document.lineCount)
        val guideStarts = IntArray(scopes.size) { -1 }
        // Inner pairs first. When `foo(bar {` opens two pairs on one line, the inner one takes the guide and
        // the outer one only gets the lines after it, if any. Two guides would be drawn on top of each other.
        for (pair in scopes.size - 1 downTo 0) {
            val openLine = document.getLineNumber(pairs.openStarts[pair])
            val closeLine = document.getLineNumber(pairs.closeStarts[pair])
            var line = openLine
            while (line < closeLine && guideEnds[line] > line) line = guideEnds[line]
            if (line >= closeLine) continue
            // A closing bracket at the start of the next line leaves nothing to draw beside.
            if (line + 1 == closeLine && contentStart(closeLine) == pairs.closeStarts[pair]) continue
            guideStarts[pair] = contentStart(line)
            guideEnds[openLine] = closeLine
        }
        val order = (0 until scopes.size).filter { guideStarts[it] >= 0 }.sortedBy { guideStarts[it] }
        val guides = Ranges.Builder()
        val guideOfScope = IntArray(scopes.size) { -1 }
        order.forEachIndexed { index, pair ->
            guideOfScope[pair] = index
            guides.add(guideStarts[pair], pairs.closeStarts[pair], pairs.pairDepths[pair] % BracketColors.COUNT)
        }
        return BracketModel(document.modificationStamp, brackets, scopes, guides.build(), scopes, guideOfScope)
    }

    /** One guide per block of lines indented further than the line above the block. */
    private fun withIndentGuides(brackets: Ranges, scopes: Scopes): BracketModel {
        val lines = IntArrayList() // first line of each block, outermost first
        val indents = IntArrayList()
        val parents = IntArrayList()
        val lastLines = IntArrayList()
        val depths = IntArrayList()
        val stack = IntArrayList()
        var previous = -1
        fun closeUntil(indent: Int) {
            while (!stack.isEmpty && indents.getInt(stack.topInt()) >= indent) lastLines.set(stack.popInt(), previous)
        }
        for (line in 0 until document.lineCount) {
            if (line and 0x3FF == 0) ProgressManager.checkCanceled()
            val content = contentStart(line)
            if (content >= document.getLineEndOffset(line) || text[content] == '#') continue
            val indent = indentOf(line)
            closeUntil(indent)
            parents.add(if (stack.isEmpty) -1 else stack.topInt())
            depths.add(stack.size)
            stack.push(lines.size)
            lines.add(line)
            indents.add(indent)
            lastLines.add(line)
            previous = line
        }
        closeUntil(-1)

        val guides = Ranges.Builder()
        val guideOfScope = IntArray(lines.size) { -1 }
        for (block in 0 until lines.size) {
            if (lastLines.getInt(block) == lines.getInt(block)) continue
            guideOfScope[block] = guides.size
            guides.add(
                contentStart(lines.getInt(block)),
                document.getLineEndOffset(lastLines.getInt(block)),
                depths.getInt(block) % BracketColors.COUNT,
            )
        }
        val blockStarts = IntArray(lines.size) { document.getLineStartOffset(lines.getInt(it)) }
        val blockEnds = IntArray(lines.size) { document.getLineEndOffset(lastLines.getInt(it)) }
        val blocks = Scopes(blockStarts, blockEnds, blockStarts, blockEnds, parents.toIntArray())
        return BracketModel(document.modificationStamp, brackets, scopes, guides.build(), blocks, guideOfScope)
    }

    // Lines

    private fun contentStart(line: Int): Int = Indents.contentStart(text, document.getLineStartOffset(line), document.getLineEndOffset(line))

    private fun indentOf(line: Int): Int = Indents.columns(text, document.getLineStartOffset(line), contentStart(line), tabSize)

    companion object {
        /** An empty model when [file]'s language is out of scope or the document is over the size limit. */
        fun scan(file: PsiFile, document: Document, settings: BracketsSettings.Data, tabSize: Int): BracketModel {
            val grammar = BracketGrammar.of(file)?.takeIf { settings.fits(document) }
            val main = file.viewProvider.getPsi(file.viewProvider.baseLanguage) ?: file
            // A Java class file has no tree of its own, only its decompiled text does.
            val root = ((main as? PsiCompiledFile)?.decompiledPsiFile ?: main).node
            if (grammar == null || root == null || root.textLength != document.textLength) {
                return BracketModel.empty(document.modificationStamp)
            }
            return BracketScanner(grammar, document, settings, tabSize).scan(root)
        }
    }
}

object Indents {
    /** Offset of the first character in the line that isn't a space or a tab, or [end]. */
    fun contentStart(text: CharSequence, start: Int, end: Int): Int {
        var offset = start
        while (offset < end && (text[offset] == ' ' || text[offset] == '\t')) offset++
        return offset
    }

    /** Width of the white space from [start] to [end], in columns. */
    fun columns(text: CharSequence, start: Int, end: Int, tabSize: Int): Int {
        var column = 0
        for (offset in start until end) column += if (text[offset] == '\t') tabSize - column % tabSize else 1
        return column
    }
}
