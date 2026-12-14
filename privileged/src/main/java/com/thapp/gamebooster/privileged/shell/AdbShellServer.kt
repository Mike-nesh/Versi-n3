package com.thapp.gamebooster.privileged.shell

import android.os.IBinder
import android.os.Looper
import android.os.Process

object AdbShellServer {
    @JvmStatic
    fun main(args: Array<String>) {
        if (Process.myUid() != Process.SHELL_UID) return
        val launch = ShellServerLaunchArguments.parse(args) ?: return
        try {
            if (Looper.myLooper() == null) Looper.prepareMainLooper()

            runCatching {
                val clazz = Class.forName("android.app.ActivityThread")
                val current = clazz.getDeclaredMethod("currentActivityThread").invoke(null)
                if (current == null) {
                    clazz.getDeclaredMethod("systemMain").apply {
                        isAccessible = true
                    }.invoke(null)
                }
            }
            val service = AdbShellBinder(launch.appUid, launch.generation)
            val clientLease = ExternalShellBinderHandoff.register(
                launch.token,
                service.asBinder(),
                launch.generation,
            ) ?: return
            val appProcessDied = IBinder.DeathRecipient {
                Thread({
                    repeat(5) {
                        if (runCatching { service.rollbackAll() }.getOrDefault(false)) {
                            kotlin.system.exitProcess(0)
                        }
                        try { Thread.sleep(1_000) } catch (_: InterruptedException) { }
                    }
                    kotlin.system.exitProcess(2)
                }, "gb-shell-app-death-rollback").start()
            }
            clientLease.linkToDeath(appProcessDied, 0)
            if (!clientLease.isBinderAlive) {
                appProcessDied.binderDied()
                return
            }
            Looper.loop()
        } catch (_: Throwable) {
        }
    }

}
