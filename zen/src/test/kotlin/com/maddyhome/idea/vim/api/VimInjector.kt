package com.maddyhome.idea.vim.api

import com.maddyhome.idea.vim.state.VimStateMachine

class VimInjector {
    val vimState = VimStateMachine()
}

/** The file's name matters, because zen mode looks this up in `VimInjectorKt`. */
val injector = VimInjector()
