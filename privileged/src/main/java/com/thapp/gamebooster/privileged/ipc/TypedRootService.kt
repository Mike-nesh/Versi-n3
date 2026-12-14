package com.thapp.gamebooster.privileged.ipc

import android.content.Intent
import android.os.IBinder
import androidx.annotation.Keep
import com.topjohnwu.superuser.ipc.RootService

@Keep
class TypedRootService : RootService() {
    override fun onBind(intent: Intent): IBinder = CommandServiceBinder(this)
}
