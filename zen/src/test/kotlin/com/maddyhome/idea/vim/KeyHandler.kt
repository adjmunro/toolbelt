package com.maddyhome.idea.vim

import com.maddyhome.idea.vim.state.KeyHandlerState

/** IdeaVim isn't in the tests. These have the names that zen mode looks up in it, and nothing of its code. */
class KeyHandler {
    val keyHandlerState = KeyHandlerState()

    companion object {
        private val handler = KeyHandler()

        /** What a version that works in another way might do. */
        var failure: Throwable? = null

        @JvmStatic
        fun getInstance(): KeyHandler = failure?.let { throw it } ?: handler
    }
}
