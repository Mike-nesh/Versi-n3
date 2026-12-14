package com.thapp.gamebooster.infrastructure.adb_wireless.handoff

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.thapp.gamebooster.core.shell.AdbShellHandoffProtocol

class AdbShellHandoffProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ok = method == AdbShellBridgeRegistry.REGISTER &&
            Binder.getCallingUid() == 2000 &&
            AdbShellBridgeRegistry.register(
                Binder.getCallingUid(),
                arg,
                extras?.getLong(AdbShellBridgeRegistry.EXTRA_GENERATION, -1L) ?: -1L,
                extras?.getBinder(AdbShellBridgeRegistry.EXTRA_BINDER),
            )
        return Bundle().apply {
            putBoolean(AdbShellHandoffProtocol.EXTRA_ACCEPTED, ok)
            if (ok) putBinder(
                AdbShellHandoffProtocol.EXTRA_CLIENT_LEASE,
                AdbShellBridgeRegistry.appProcessLease(),
            )
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
                        selectionArgs: Array<out String>?): Int = 0
}
