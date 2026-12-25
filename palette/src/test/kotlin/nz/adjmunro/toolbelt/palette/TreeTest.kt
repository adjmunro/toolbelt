package nz.adjmunro.toolbelt.palette

import junit.framework.TestCase

class TreeTest : TestCase() {
    fun `test dropping on any edge of any cell splits it`() {
        val tree = tree("(a | b)")!!
        assertEquals("((c | a) | b)", tree.join(Node("c"), Side.LEFT, "a").text())
        assertEquals("((a | c) | b)", tree.join(Node("c"), Side.RIGHT, "a").text())
        assertEquals("(a | (c / b))", tree.join(Node("c"), Side.TOP, "b").text())
        assertEquals("(a | (b / c))", tree.join(Node("c"), Side.BOTTOM, "b").text())
        assertEquals("a whole tree at once", "(a | (b / (c | d)))", tree.join(tree("(c | d)")!!, Side.BOTTOM, "b").text())
        assertEquals("next to everything", "(c / (a | b))", tree.join(Node("c"), Side.TOP).text())
    }

    fun `test the newcomer gets its share on either side`() {
        assertEquals(0.2f, Node("a").join(Node("b"), Side.LEFT, share = 0.2f).share, 0.001f)
        assertEquals(0.8f, Node("a").join(Node("b"), Side.RIGHT, share = 0.2f).share, 0.001f)
    }

    fun `test taking one out gives its space to its neighbour`() {
        val tree = tree("((a / b) | (c | d))")!!
        assertEquals("(b | (c | d))", tree.without(listOf("a")).text())
        assertEquals("(c | d)", tree.without(listOf("a", "b")).text())
        assertEquals("d", tree.without(listOf("a", "b", "c")).text())
        assertNull(tree.without(listOf("a", "b", "c", "d")))
    }

    fun `test new ones go next to the largest, on its longer side`() {
        val texts = listOf("a", "b", "c", "d", "e").runningFold(null as Node?) { tree, id -> tree.withAdded(id, 1600, 1000) }.drop(1).map { it.text() }
        assertEquals(listOf("a", "(a | b)", "((a / c) | b)", "((a / c) | (b / d))", "(((a | e) / c) | (b / d))"), texts)
        assertEquals("in a tall window", "(a / b)", tree("a").withAdded("b", 500, 900).text())
        assertEquals("a hidden one takes no space", "(~a | (b | c))", tree("(~a | b)").withAdded("c").text())
        assertEquals("(~a | b)", tree("~a").withAdded("b").text())
    }

    fun `test a divider is found by its path`() {
        val tree = tree("((a / b) | c)")!!.withShare(emptyList(), 0.7f).withShare(listOf(0), 0.2f)
        assertEquals(0.7f, tree.share)
        assertEquals(0.2f, tree.parts[0].share)
    }

    fun `test sizes and hiding don't change the arrangement`() {
        val tree = tree("((a / b) | c)")!!
        assertEquals(tree.shape(), tree.withShare(listOf(0), 0.2f).withVisible("b", false).shape())
        assertFalse(tree.shape() == tree("((a | b) | c)")!!.shape())
        assertFalse(tree.shape() == tree("((a / c) | b)")!!.shape())
    }

    fun `test a broken tree is repaired`() {
        val broken = Node(share = 40f, parts = listOf(Node("a"), Node(parts = listOf(Node("a"), Node(""), Node("b"), Node("c")))))
        val repaired = broken.repaired()!!
        assertEquals("(a | (b | c))", repaired.text())
        assertEquals(0.95f, repaired.share)
        assertNull(Node("").repaired())
        assertEquals(0.5f, Node(share = Float.NaN, parts = listOf(Node("a"), Node("b"))).repaired()!!.share)
    }
}
