package com.thapp.gamebooster.ui.boost

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.thapp.gamebooster.R

private const val HEADER_TOP_ARGB = 0xFF302663
private const val HEADER_MIDDLE_ARGB = 0xFF142843
private const val HEADER_BOTTOM_ARGB = 0xFF0A1923
private const val HEADER_ACCENT_ARGB = 0xFF97FFF1
private const val HEADER_SUBTITLE_ARGB = 0xFFD0D9EB

private val LaunchHeaderGradient = listOf(
    Color(HEADER_TOP_ARGB),
    Color(HEADER_MIDDLE_ARGB),
    Color(HEADER_BOTTOM_ARGB),
)
private val LaunchHeaderAccent = Color(HEADER_ACCENT_ARGB)
private val LaunchHeaderSubtitle = Color(HEADER_SUBTITLE_ARGB)

@Composable
internal fun LaunchDeckHeader(title: String, subtitle: String) {
    Column(
        modifier = Modifier.fillMaxWidth().clip(CutCornerShape(topEnd = 20.dp))
            .background(Brush.linearGradient(LaunchHeaderGradient))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.app_name).uppercase(),
                Modifier.weight(1f),
                color = LaunchHeaderAccent,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp,
                style = MaterialTheme.typography.labelLarge,
            )
            Image(painterResource(R.drawable.deck_controller), null, Modifier.size(90.dp, 48.dp))
        }
        Text(title, Modifier.semantics { heading() }, color = Color.White,
            fontWeight = FontWeight.Black, style = MaterialTheme.typography.headlineLarge)
        Text(subtitle, color = LaunchHeaderSubtitle, style = MaterialTheme.typography.bodyMedium)
    }
}
