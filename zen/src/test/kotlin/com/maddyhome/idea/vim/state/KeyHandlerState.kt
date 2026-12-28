package com.maddyhome.idea.vim.state

class KeyHandlerState {
    val mappingState = MappingState()
    val commandBuilder = CommandBuilder()
}

class MappingState {
    var hasKeys = false
}

class CommandBuilder {
    var isHalfTyped = false

    fun isBuildingMultiKeyCommand() = isHalfTyped
}
