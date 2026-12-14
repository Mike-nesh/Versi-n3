package com.thapp.gamebooster.privileged.shell

import android.content.Context
import android.os.Build
import android.os.Process

internal object ShellSystemContextProvider {
    private const val SHELL_PACKAGE = "com.android.shell"

    fun getSystemContext(): Context? {
        if (Process.myUid() != Process.SHELL_UID) return null

        return try {

            val threadClass = Class.forName("android.app.ActivityThread")
            val thread = threadClass.getDeclaredMethod("currentActivityThread")
                .invoke(null) ?: return null
            val systemContext = threadClass.getDeclaredMethod("getSystemContext")
                .invoke(thread) as? Context ?: return null

            val shellContext = systemContext.createPackageContext(SHELL_PACKAGE, 0)
            if (hasShellIdentity(
                    packageName = shellContext.packageName,
                    attributionPackage = shellContext.attributionPackage(),
                )
            ) shellContext else null
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun Context.attributionPackage(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) opPackageName else packageName

    internal fun hasShellIdentity(packageName: String, attributionPackage: String): Boolean =
        packageName == SHELL_PACKAGE && attributionPackage == SHELL_PACKAGE
}
