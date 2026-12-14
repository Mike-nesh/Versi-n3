package com.thapp.gamebooster.ui.games

internal data class GameCardActions(
    val onPlay: () -> Unit,
    val onOpen: () -> Unit,
    val onProfile: () -> Unit,
    val onNeverOptimize: (Boolean) -> Unit,
    val onDeleteProfile: () -> Unit,
    val onRemove: () -> Unit,
)
