package com.thapp.gamebooster.ui.adb

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.R
import com.thapp.gamebooster.infrastructure.adb_wireless.DaemonProcessLauncher
import com.thapp.gamebooster.infrastructure.adb_wireless.MasterDaemonStart
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class MasterDaemonDiagnosticsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val daemon: DaemonProcessLauncher,
) : ViewModel() {
    private val mutableStatus = MutableStateFlow(context.getString(R.string.adb_daemon_status_unverified))
    val status = mutableStatus.asStateFlow()
    private val mutableWorking = MutableStateFlow(false)
    val working = mutableWorking.asStateFlow()

    fun inspectMasterDaemon() = launchWork { mutableStatus.value = daemon.status() }

    fun inspectGbmd() = launchWork {
        mutableStatus.value = try {
            daemon.inspectGbmdProtocol()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            context.getString(R.string.adb_daemon_status_gbmd_unavailable, error.javaClass.simpleName)
        } catch (error: IllegalStateException) {
            context.getString(R.string.adb_daemon_status_gbmd_unavailable, error.javaClass.simpleName)
        } catch (error: SecurityException) {
            context.getString(R.string.adb_daemon_status_gbmd_unavailable, error.javaClass.simpleName)
        }
    }

    fun installAndStartConfirmed() = launchWork {
        mutableStatus.value = context.getString(R.string.adb_daemon_status_verifying_root)
        mutableStatus.value = try {
            startMessage(
                daemon.installAndStartByUserAction(true),
                R.string.adb_daemon_status_spawned_root,
                R.string.adb_daemon_status_failed_root,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            context.getString(R.string.adb_daemon_status_error, error.message ?: error.javaClass.simpleName)
        } catch (error: IllegalStateException) {
            context.getString(R.string.adb_daemon_status_error, error.message ?: error.javaClass.simpleName)
        } catch (error: SecurityException) {
            context.getString(R.string.adb_daemon_status_error, error.message ?: error.javaClass.simpleName)
        }
    }

    fun installAndStartAdbConfirmed() = launchWork {
        mutableStatus.value = context.getString(R.string.adb_daemon_status_verifying_adb)
        mutableStatus.value = try {
            startMessage(
                daemon.installAndStartViaAdbByUserAction(true),
                R.string.adb_daemon_status_spawned_adb,
                R.string.adb_daemon_status_failed_adb,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            context.getString(R.string.adb_daemon_status_error, error.javaClass.simpleName)
        } catch (error: IllegalStateException) {
            context.getString(R.string.adb_daemon_status_error, error.javaClass.simpleName)
        } catch (error: SecurityException) {
            context.getString(R.string.adb_daemon_status_error, error.javaClass.simpleName)
        }
    }

    fun shutdownConfirmed() = launchWork {
        mutableStatus.value = context.getString(
            if (daemon.shutdownByUserAction(true)) R.string.adb_daemon_status_stopped
            else R.string.adb_daemon_status_stop_failed,
        )
    }

    private fun startMessage(result: MasterDaemonStart, spawned: Int, failed: Int): String = when (result) {
        MasterDaemonStart.ConsentRequired -> context.getString(R.string.adb_daemon_status_consent)
        MasterDaemonStart.BinaryMissing -> context.getString(R.string.adb_daemon_status_missing)
        MasterDaemonStart.BinaryUntrusted -> context.getString(R.string.adb_daemon_status_untrusted)
        is MasterDaemonStart.Spawned -> context.getString(spawned, result.details)
        is MasterDaemonStart.Failure -> context.getString(failed, result.reason)
    }

    private fun launchWork(block: suspend () -> Unit) {
        if (mutableWorking.value) return
        viewModelScope.launch {
            mutableWorking.value = true
            try {
                block()
            } finally {
                mutableWorking.value = false
            }
        }
    }
}
