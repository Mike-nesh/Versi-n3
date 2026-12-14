package com.thapp.gamebooster.core.mvi

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

abstract class MviViewModel<S : UiState, I : UiIntent, E : UiEffect>(
    initialState: S,
) : ViewModel() {

    private val mutableUiState = MutableStateFlow(initialState)

    val uiState: StateFlow<S> = mutableUiState.asStateFlow()
    protected val uiSubscriptionCount = mutableUiState.subscriptionCount

    private val mutableUiEffect = MutableSharedFlow<E>(
        replay = 0,
        extraBufferCapacity = EFFECT_BUFFER_CAPACITY,
    )

    val uiEffect: SharedFlow<E> = mutableUiEffect.asSharedFlow()

    internal val currentState: S
        get() = mutableUiState.value

    internal fun setState(
        reducer: S.() -> S,
    ) {
        mutableUiState.update { current -> current.reducer() }
    }

    internal fun emitEffect(
        effect: E,
    ) {
        mutableUiEffect.tryEmit(effect)
    }

    abstract fun onIntent(
        intent: I,
    )

    private companion object {
        const val EFFECT_BUFFER_CAPACITY = 8
    }
}
