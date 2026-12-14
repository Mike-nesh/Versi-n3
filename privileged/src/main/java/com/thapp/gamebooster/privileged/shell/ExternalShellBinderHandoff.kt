package com.thapp.gamebooster.privileged.shell

import android.content.AttributionSource
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import com.thapp.gamebooster.core.shell.AdbShellHandoffProtocol

internal object ExternalShellBinderHandoff {
    private const val AUTHORITY = AdbShellHandoffProtocol.AUTHORITY
    private const val SHELL_PACKAGE = AdbShellHandoffProtocol.SHELL_PACKAGE
    private const val REGISTER_METHOD = AdbShellHandoffProtocol.REGISTER
    private const val PROVIDER_TAG = AdbShellHandoffProtocol.PROVIDER_TAG

    fun register(token: String, binder: IBinder, generation: Long): IBinder? {
        check(Process.myUid() == Process.SHELL_UID)

        val request = Bundle().apply {
            putBinder(AdbShellHandoffProtocol.EXTRA_BINDER, binder)
            putLong(AdbShellHandoffProtocol.EXTRA_GENERATION, generation)
        }
        val manager = activityManager()
        val leaseToken = Binder()
        val holder = acquireProvider(manager, leaseToken)

        return withProviderLease(
            resource = holder,
            release = { releaseProvider(manager, leaseToken) },
        ) { providerHolder ->
            val provider = providerHolder.javaClass.getDeclaredField("provider")
                .apply { isAccessible = true }
                .get(providerHolder)
                ?: throw IllegalStateException("Handoff provider missing")

            val response = callRegistration(provider, token, request) as? Bundle
            if (response?.getBoolean(AdbShellHandoffProtocol.EXTRA_ACCEPTED) == true) {
                response.getBinder(AdbShellHandoffProtocol.EXTRA_CLIENT_LEASE)
            } else {
                null
            }
        }
    }

    private fun activityManager(): Any =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Class.forName("android.app.ActivityManager")
                .getDeclaredMethod("getService")
                .invoke(null)
        } else {
            Class.forName("android.app.ActivityManagerNative")
                .getDeclaredMethod("getDefault")
                .invoke(null)
        } ?: throw IllegalStateException("ActivityManager unavailable")

    private fun acquireProvider(manager: Any, leaseToken: IBinder): Any {

        val acquire = runCatching {
            manager.javaClass.getMethod(
                "getContentProviderExternal",
                String::class.java,
                Int::class.javaPrimitiveType,
                IBinder::class.java,
                String::class.java,
            )
        }.getOrElse {
            manager.javaClass.getMethod(
                "getContentProviderExternal",
                String::class.java,
                Int::class.javaPrimitiveType,
                IBinder::class.java,
            )
        }
        val holder = if (acquire.parameterCount == 4) {
            acquire.invoke(manager, AUTHORITY, 0, leaseToken, PROVIDER_TAG)
        } else {
            acquire.invoke(manager, AUTHORITY, 0, leaseToken)
        }
        return holder ?: throw IllegalStateException("Handoff provider not found")
    }

    private fun callRegistration(provider: Any, token: String, request: Bundle): Any? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val shellSource = AttributionSource.Builder(Process.SHELL_UID)
                .setPackageName(SHELL_PACKAGE)
                .build()
            val method = provider.javaClass.getMethod(
                "call",
                AttributionSource::class.java,
                String::class.java,
                String::class.java,
                String::class.java,
                Bundle::class.java,
            )
            method.invoke(provider, shellSource, AUTHORITY, REGISTER_METHOD, token, request)
        } else when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {

                val method = provider.javaClass.getMethod(
                    "call",
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    Bundle::class.java,
                )
                method.invoke(
                    provider, SHELL_PACKAGE, null, AUTHORITY, REGISTER_METHOD, token, request,
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {

                val method = provider.javaClass.getMethod(
                    "call",
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    Bundle::class.java,
                )
                method.invoke(provider, SHELL_PACKAGE, AUTHORITY, REGISTER_METHOD, token, request)
            }
            else -> {

                val method = provider.javaClass.getMethod(
                    "call",
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    Bundle::class.java,
                )
                method.invoke(provider, SHELL_PACKAGE, REGISTER_METHOD, token, request)
            }
        }
    }

    private fun releaseProvider(manager: Any, leaseToken: IBinder) {
        runCatching {
            val release = manager.javaClass.methods.firstOrNull {
                it.name == "removeContentProviderExternalAsUser" && it.parameterCount == 3
            } ?: manager.javaClass.methods.firstOrNull {
                it.name == "removeContentProviderExternal" && it.parameterCount == 2
            } ?: throw NoSuchMethodException("External provider release unavailable")
            if (release.parameterCount == 3) {
                release.invoke(manager, AUTHORITY, leaseToken, 0)
            } else {
                release.invoke(manager, AUTHORITY, leaseToken)
            }
        }
    }
}

internal inline fun <T : Any, R> withProviderLease(
    resource: T,
    release: () -> Unit,
    action: (T) -> R,
): R = try {
    action(resource)
} finally {
    release()
}
