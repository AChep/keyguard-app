package com.artemchep.keyguard.android.ipc

import android.content.Context
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import com.artemchep.keyguard.android.util.getAndroidPackageSigningCertificates
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.util.toHex
import com.artemchep.keyguard.util.foundation.crypto.sha256

internal data class AndroidIpcCaller(
    val uid: Int,
    val pid: Int,
    val packageName: String,
    val appLabel: String,
    val certificateDigests: List<String>,
) {
    val principal: String = buildString {
        append(packageName)
        append(':')
        append(certificateDigests.joinToString(","))
    }
}

internal data class AndroidIpcPackageIdentity(
    val uid: Int,
    val packageName: String,
    val appLabel: String,
    val certificateDigests: List<String>,
)

internal fun captureAndroidIpcCaller(
    context: Context,
): AndroidIpcCaller? = resolveAndroidIpcCaller(
    uid = Binder.getCallingUid(),
    pid = Binder.getCallingPid(),
    packagesForUid = { context.packageManager.getPackagesForUid(it) },
    resolvePackage = { resolveAndroidIpcPackageIdentity(context, it) },
)

// PackageManager can throw during either lookup. Both providers must reject
// the request just as they would for an unknown caller.
internal fun resolveAndroidIpcCaller(
    uid: Int,
    pid: Int,
    packagesForUid: (Int) -> Array<out String>?,
    resolvePackage: (String) -> AndroidIpcPackageIdentity?,
): AndroidIpcCaller? = runCatchingNonFatal {
    // A shared UID cannot be attributed to one application safely.
    packagesForUid(uid)
        .orEmpty()
        .distinct()
        .singleOrNull()
        ?.let(resolvePackage)
        ?.takeIf { it.uid == uid }
        ?.let {
            AndroidIpcCaller(
                uid = uid,
                pid = pid,
                packageName = it.packageName,
                appLabel = it.appLabel,
                certificateDigests = it.certificateDigests,
            )
        }
}.getOrNull()

internal fun resolveAndroidIpcPackageIdentity(
    context: Context,
    packageName: String,
): AndroidIpcPackageIdentity? = runCatchingNonFatal {
    val packageManager = context.packageManager
    val certificateDigests = getSigningCertificateDigests(
        packageManager = packageManager,
        packageName = packageName,
    ) ?: return@runCatchingNonFatal null
    val applicationInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.getApplicationInfo(
            packageName,
            PackageManager.ApplicationInfoFlags.of(0),
        )
    } else {
        @Suppress("DEPRECATION")
        packageManager.getApplicationInfo(packageName, 0)
    }
    val appLabel = packageManager
        .getApplicationLabel(applicationInfo)
        .toString()
        .takeIf { it.isNotBlank() }
        ?: packageName
    AndroidIpcPackageIdentity(
        uid = applicationInfo.uid,
        packageName = packageName,
        appLabel = appLabel,
        certificateDigests = certificateDigests,
    )
}.getOrNull()

internal fun isCurrentAndroidIpcCaller(
    context: Context,
    caller: AndroidIpcCaller,
): Boolean {
    val identity = resolveAndroidIpcPackageIdentity(
        context = context,
        packageName = caller.packageName,
    ) ?: return false
    return identity.uid == caller.uid &&
            identity.certificateDigests == caller.certificateDigests
}

private fun getSigningCertificateDigests(
    packageManager: PackageManager,
    packageName: String,
): List<String>? = packageManager
    .getAndroidPackageSigningCertificates(packageName)
    ?.currentOrHistory
    ?.map { certificate ->
        sha256(certificate).toHex()
    }
    ?.distinct()
    ?.sorted()
    ?.takeIf { it.isNotEmpty() }
