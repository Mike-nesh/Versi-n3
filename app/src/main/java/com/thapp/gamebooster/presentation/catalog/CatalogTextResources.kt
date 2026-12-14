package com.thapp.gamebooster.presentation.catalog

import android.content.Context
import androidx.annotation.StringRes
import com.thapp.gamebooster.core.operation.CatalogTextKey

private val catalogTextResources = catalogTextResources0 + catalogTextResources1 + catalogTextResources2

@StringRes
fun CatalogTextKey.resourceId(): Int = catalogTextResources.getValue(this)

fun Context.catalogText(key: CatalogTextKey): String = getString(key.resourceId())
