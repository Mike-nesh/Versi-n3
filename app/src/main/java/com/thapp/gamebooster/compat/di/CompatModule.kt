package com.thapp.gamebooster.compat.di

import com.thapp.gamebooster.compat.oem.GenericOemAdapter
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CompatModule {

    @Provides
    @Singleton
    fun provideGenericOemAdapter(
        @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
    ): GenericOemAdapter = GenericOemAdapter { id, args ->
        if (args.isEmpty()) context.getString(id) else context.getString(id, *args)
    }
}
