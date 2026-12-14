package com.thapp.gamebooster.privileged.adb

import java.security.cert.CertificateException

internal const val ADB_SERVER_IDENTITY_CHANGED = "ADB TLS server identity changed"

internal class AdbServerIdentityChangedException :
    CertificateException(ADB_SERVER_IDENTITY_CHANGED)

internal fun Throwable.hasChangedAdbServerIdentity(): Boolean =
    generateSequence(this) { it.cause }
        .take(MAX_CAUSE_DEPTH)
        .any { cause ->
            cause is AdbServerIdentityChangedException ||
                (cause is CertificateException &&
                    cause.message == ADB_SERVER_IDENTITY_CHANGED)
        }

private const val MAX_CAUSE_DEPTH = 8
