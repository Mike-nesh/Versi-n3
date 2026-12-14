package com.thapp.gamebooster.presentation

import android.content.Context
import androidx.annotation.StringRes
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject

fun interface AppStrings {
    fun get(@StringRes id: Int, vararg arguments: Any?): String
}

class AndroidAppStrings @Inject constructor(@ApplicationContext private val context: Context) : AppStrings {
    override fun get(id: Int, vararg arguments: Any?): String = context.getString(id, *arguments)
}

@Module
@InstallIn(SingletonComponent::class)
internal interface AppStringsModule {
    @Binds fun bindStrings(strings: AndroidAppStrings): AppStrings
}
