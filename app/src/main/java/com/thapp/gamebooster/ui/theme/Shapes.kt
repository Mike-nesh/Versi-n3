package com.thapp.gamebooster.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes

/** Formas con nombre de rol. Los radios salen de `Dimens`. */
object GbShapes {
    val Tag = RoundedCornerShape(Dimens.RadiusTag)
    val Small = RoundedCornerShape(Dimens.RadiusSm)
    val Control = RoundedCornerShape(Dimens.RadiusControl)
    val Medium = RoundedCornerShape(Dimens.RadiusMd)
    val Panel = RoundedCornerShape(Dimens.RadiusPanel)
    val Large = RoundedCornerShape(Dimens.RadiusLg)
    val Round = CircleShape
}

/** Mismas formas para los componentes Material que sigan en uso (small 10 · medium 16 · large 22). */
internal val GameBoosterShapes = Shapes(
    small = GbShapes.Small,
    medium = GbShapes.Medium,
    large = GbShapes.Large,
)
