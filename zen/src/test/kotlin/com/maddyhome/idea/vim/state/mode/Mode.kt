package com.maddyhome.idea.vim.state.mode

interface Mode {
    /** After Ctrl-O it is normal mode for one command, with insert or replace mode pending. */
    class NORMAL(val isInsertPending: Boolean = false, val isReplacePending: Boolean = false) : Mode

    class INSERT : Mode
}
