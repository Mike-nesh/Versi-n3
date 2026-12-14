package com.thapp.gamebooster.session.di

import com.thapp.gamebooster.core.session.GameSessionGate
import com.thapp.gamebooster.session.GameSessionManager
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class SessionGateModule {
    @Binds
    abstract fun bindGameSessionGate(implementation: GameSessionManager): GameSessionGate
}
