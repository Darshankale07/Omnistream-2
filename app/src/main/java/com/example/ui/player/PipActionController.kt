package com.example.ui.player

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

enum class PipRemoteCommand {
    TOGGLE_PLAY_PAUSE,
    FORWARD_10S,
}

/**
 * Lightweight in-process command bus connecting MainActivity Picture-in-Picture RemoteAction
 * broadcasts to the active PlayerViewModel.
 */
class PipActionController {
    private val _commands = MutableSharedFlow<PipRemoteCommand>(extraBufferCapacity = 8)
    val commands: SharedFlow<PipRemoteCommand> = _commands.asSharedFlow()

    fun dispatch(command: PipRemoteCommand) {
        _commands.tryEmit(command)
    }
}
