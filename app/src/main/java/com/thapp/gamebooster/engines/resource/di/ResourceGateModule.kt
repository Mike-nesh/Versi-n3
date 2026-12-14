package com.thapp.gamebooster.engines.resource.di

import com.thapp.gamebooster.core.resource.BackgroundWorkGate
import com.thapp.gamebooster.engines.resource.ResourceEfficiencyEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class ResourceGateModule {
    @Binds
    abstract fun bindBackgroundWorkGate(implementation: ResourceEfficiencyEngine): BackgroundWorkGate
}
