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

# app_process loads this main class by its literal FQCN from the authenticated
# shell bootstrap command, even when the APK is optimized with R8.
-keep class com.thapp.gamebooster.privileged.shell.AdbShellServer {
    public static void main(java.lang.String[]);
}
# AIDL descriptors are a cross-process wire ABI, not private implementation.
-keep class com.thapp.gamebooster.privileged.adb.IAdbPrivilegedService { *; }
-keep class com.thapp.gamebooster.privileged.adb.IAdbPrivilegedService$Stub { *; }
-keep class com.thapp.gamebooster.privileged.adb.IAdbPrivilegedService$Stub$Proxy { *; }

# GBMD framing in GbmdCodec and LocalSocketClientAdapter is numerical wire
# encoding without JNI or reflection; keeping their Kotlin names is
# unnecessary. No third-party Shizuku service classes are retained.
