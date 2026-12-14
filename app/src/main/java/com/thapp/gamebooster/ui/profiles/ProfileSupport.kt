@file:Suppress("MatchingDeclarationName")

package com.thapp.gamebooster.ui.profiles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.thapp.gamebooster.R
import com.thapp.gamebooster.compat.report.CompatibilityFormatter
import com.thapp.gamebooster.domain.models.compat.FeatureSupport
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.TextSecondary

class ProfilesActions(
    val onOpenGames: () -> Unit = {},
    val onOpenAdb: () -> Unit = {},
    val onOpenVpn: () -> Unit = {},
)

fun OptionSupport?.isSelectable(): Boolean = this == null || allowsSelection

@Composable
@Suppress("FunctionNaming")
fun SupportNote(option: OptionSupport?, onOpenAdb: () -> Unit) {
    if (option == null || option.support == FeatureSupport.SUPPORTED) return
    val context = LocalContext.current
    val formatter = remember(context) { CompatibilityFormatter(context) }
    Column(Modifier, verticalArrangement = Arrangement.spacedBy(Dimens.SpacingSmall)) {
        GbBadge(formatter.featureSupport(option.support), BoosterAmber)
        if (option.reason.isNotBlank()) {
            Text(option.reason, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        }
        Text(
            stringResource(
                when (option.support) {
                    FeatureSupport.REQUIRES_SHELL -> R.string.profiles_enable_shell
                    FeatureSupport.REQUIRES_ROOT -> R.string.profiles_enable_root
                    FeatureSupport.UNVERIFIED -> R.string.profiles_enable_unverified
                    else -> R.string.profiles_enable_none
                },
            ),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        if (option.support == FeatureSupport.REQUIRES_SHELL) {
            GbButton(stringResource(R.string.common_open_adb_assistant), onOpenAdb, kind = GbButtonKind.Secondary)
        }
    }
}
