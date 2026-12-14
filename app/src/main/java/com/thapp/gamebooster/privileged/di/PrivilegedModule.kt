package com.thapp.gamebooster.privileged.di

import com.thapp.gamebooster.core.shell.ShellRunner
import com.thapp.gamebooster.privileged.PrivilegedExecutor
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class PrivilegedModule {

    @Binds
    @Singleton
    abstract fun bindShellRunner(
        executor: PrivilegedExecutor,
    ): ShellRunner
}
