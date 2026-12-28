package com.maddyhome.idea.vim.state

import com.maddyhome.idea.vim.state.mode.Mode

class VimStateMachine {
    var mode: Mode = Mode.NORMAL()
}
