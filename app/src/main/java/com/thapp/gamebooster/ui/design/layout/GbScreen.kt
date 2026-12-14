package com.thapp.gamebooster.ui.design.layout

import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.thapp.gamebooster.ui.design.components.GbEmptyState
import com.thapp.gamebooster.ui.design.components.GbErrorState
import com.thapp.gamebooster.ui.design.components.GbLoading
import com.thapp.gamebooster.ui.design.components.GbNoPermissionState
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.design.components.GbUnsupportedState

/** Estado de la ventana. Todo lo que no sea `Content` sustituye al cuerpo bajo el encabezado y el hero. */
sealed interface GbScreenState {
    object Content : GbScreenState
    object Loading : GbScreenState
    class Empty(val title: String, val message: String? = null) : GbScreenState
    class Error(val message: String, val onRetry: () -> Unit) : GbScreenState
    class NoPermission(val message: String, val actionLabel: String, val onAction: () -> Unit) : GbScreenState
    class Unsupported(val message: String) : GbScreenState
}

/**
 * Plantilla de ventana (anatomía estándar): encabezado → mensaje → hero → cuerpo con los estados
 * completos. El cuerpo (`content`) son secciones de `GbFeed`; la sección «Avanzado» va la última.
 */
@Composable
@Suppress("FunctionNaming", "LongParameterList")
fun GbScreen(
    eyebrow: String,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    state: GbScreenState = GbScreenState.Content,
    message: String? = null,
    messageKind: GbNoticeKind = GbNoticeKind.Info,
    singleColumn: Boolean = false,
    hero: (@Composable () -> Unit)? = null,
    content: LazyGridScope.() -> Unit,
) {
    GbFeed(modifier, singleColumn = singleColumn) {
        fullItem("gb_heading") { ScreenHeading(eyebrow, title, subtitle) }
        message?.let { text -> fullItem("gb_message") { GbNotice(text, kind = messageKind) } }
        hero?.let { slot -> fullItem("gb_hero") { slot() } }
        when (state) {
            GbScreenState.Content -> content()
            GbScreenState.Loading -> fullItem("gb_state") { GbLoading() }
            is GbScreenState.Empty -> fullItem("gb_state") { GbEmptyState(state.title, message = state.message) }
            is GbScreenState.Error -> fullItem("gb_state") { GbErrorState(state.message, state.onRetry) }
            is GbScreenState.NoPermission ->
                fullItem("gb_state") { GbNoPermissionState(state.message, state.actionLabel, state.onAction) }
            is GbScreenState.Unsupported -> fullItem("gb_state") { GbUnsupportedState(state.message) }
        }
    }
}
