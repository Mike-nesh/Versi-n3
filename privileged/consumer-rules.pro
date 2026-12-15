# :privileged AAR consumer rules. Root Binder is a separate process
# created by libsu; names of the AIDL contract are external ABI.
#
# Match generated names exactly rather than keeping the whole IPC package.
-keep class com.thapp.gamebooster.privileged.ipc.ICommandService { *; }
-keep class com.thapp.gamebooster.privileged.ipc.ICommandService$Stub { *; }
-keep class com.thapp.gamebooster.privileged.ipc.ICommandService$Stub$Proxy { *; }

# A separate AIDL bridge is declared but may be unused in a given variant;
# keep its wire identifier stable when external Binder consumers bind it.
-keep class com.thapp.gamebooster.binder.IPrivilegedBridge { *; }
-keep class com.thapp.gamebooster.binder.IPrivilegedBridge$Stub { *; }
-keep class com.thapp.gamebooster.binder.IPrivilegedBridge$Stub$Proxy { *; }

# libsu binds this class by component/descriptor in the elevated process.
# Preserve the name and public no-arg ctor, not unrelated domain classes.
-keep class com.thapp.gamebooster.privileged.ipc.TypedRootService {
    public <init>();
    public android.os.IBinder onBind(android.content.Intent);
}

# Android's Binder dispatcher may invoke these AIDL overrides dynamically.
-keep class com.thapp.gamebooster.privileged.ipc.CommandServiceBinder {
    public java.lang.String[] execute(byte[], long);
    public void destroy();
}

# Rust ADB + IPC/Codec JNI bindings are registered dynamically in libgb_vpn_core.so via
# RegisterNatives against literal class and method signatures.
-keep class com.thapp.gamebooster.privileged.adb.NativeAdbCore { *; }
-keep class com.thapp.gamebooster.infrastructure.ipc.NativeIpcBridge { *; }
