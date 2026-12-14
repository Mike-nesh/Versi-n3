package com.thapp.gamebooster.ui.permissions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.engines.authorization.RootAuthorizationUseCase
import com.thapp.gamebooster.privileged.root.RootEngineState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class RootAuthorizationViewModel @Inject constructor(
    private val authorization: RootAuthorizationUseCase,
) : ViewModel() {
    val state: StateFlow<RootEngineState> = authorization.state
    private val mutableError = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = mutableError.asStateFlow()

    fun verify() {
        if (state.value.status == com.thapp.gamebooster.privileged.root.RootVerificationStatus.CONNECTING) return
        mutableError.value = null
        viewModelScope.launch {
            try {
                authorization.verify()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableError.value = error.message?.takeIf { it.isNotBlank() } ?: state.value.message
            }
        }
    }

    fun release() {
        if (state.value.status == com.thapp.gamebooster.privileged.root.RootVerificationStatus.CONNECTING) return
        mutableError.value = null
        viewModelScope.launch {
            try {
                authorization.release()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableError.value = error.message?.takeIf { it.isNotBlank() } ?: state.value.message
            }
        }
    }
}
