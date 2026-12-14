package com.thapp.gamebooster.privileged.di

import com.thapp.gamebooster.compat.model.AuthorizationStatusReader
import com.thapp.gamebooster.privileged.AuthorizationStateProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class AuthorizationReaderModule {
    @Binds
    abstract fun bindAuthorizationStatusReader(implementation: AuthorizationStateProvider): AuthorizationStatusReader
}
