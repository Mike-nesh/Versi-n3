package com.thapp.gamebooster.ui.permissions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.TextSecondary

@Composable
@Suppress("FunctionNaming")
fun PermissionItem(
    item: PermissionUiModel,
    onOpenSystemSettings: (PermissionId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val granted = item.status == PermissionStatus.GRANTED
    val label = when (item.status) {
        PermissionStatus.GRANTED -> R.string.screen_granted
        PermissionStatus.NOT_GRANTED -> R.string.screen_not_granted
        PermissionStatus.NOT_AVAILABLE -> R.string.common_unavailable
        PermissionStatus.REQUIRES_USER_ACTION -> R.string.screen_attention_needed
    }
    GbPanel(modifier, accent = if (granted) BoosterGreen else BoosterAmber) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(item.titleRes),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            GbBadge(stringResource(label), if (granted) BoosterGreen else BoosterAmber)
        }
        Text(stringResource(item.descriptionRes), color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
        GbButton(
            stringResource(if (granted) R.string.screen_review_permission else R.string.screen_open_settings),
            { onOpenSystemSettings(item.id) },
            enabled = item.canOpenSystemSettings,
            kind = GbButtonKind.secondaryIf(granted),
        )
    }
}
