package eu.kanade.tachiyomi.data.updater

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.IOException

internal object OtaArchiveVerifier {
    // Preflight only; Android's PackageInstaller remains the final signature authority.
    @Suppress("DEPRECATION")
    fun verify(context: Context, file: File): Long {
        val manager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val current = manager.getPackageInfo(context.packageName, flags)
        val candidate = manager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: throw IOException("Invalid update APK")
        if (candidate.packageName != current.packageName ||
            PackageInfoCompat.getLongVersionCode(candidate) <= PackageInfoCompat.getLongVersionCode(current)
        ) throw IOException("Update APK package or version does not match")

        fun activeSigners(info: PackageInfo): Set<String> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners.orEmpty()
            } else {
                info.signatures.orEmpty()
            }.map { it.toCharsString() }.toSet()

        val installed = activeSigners(current)
        val next = activeSigners(candidate)
        val lineage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            candidate.signingInfo?.hasMultipleSigners() == false
        ) {
            candidate.signingInfo?.signingCertificateHistory.orEmpty().map { it.toCharsString() }.toSet()
        } else {
            emptySet()
        }
        if (!UpdateSigningPolicy.accepts(installed, next, lineage)) throw IOException("Update APK signer does not match")
        return PackageInfoCompat.getLongVersionCode(candidate)
    }

}
