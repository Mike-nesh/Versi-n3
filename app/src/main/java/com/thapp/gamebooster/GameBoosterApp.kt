package com.thapp.gamebooster

import android.app.Application
import com.thapp.gamebooster.session.profile.GameProfileRepository
import com.thapp.gamebooster.ui.profiles.ActiveProfileBus
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class GameBoosterApp : Application() {
    @Inject lateinit var profileRepository: GameProfileRepository
    @Inject lateinit var coordinator: com.thapp.gamebooster.session.SessionCoordinator
    private val recoveryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        ActiveProfileBus.bindProfileRepository(profileRepository)

        recoveryScope.launch {
            try {
                coordinator.recoverOnStartup()
            } catch (error: Exception) {
                android.util.Log.e("GameBoosterRecovery", "Pending recovery; record retained", error)
            }

        }
    }
}
