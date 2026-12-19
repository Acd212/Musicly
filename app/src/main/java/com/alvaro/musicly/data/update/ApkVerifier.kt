package com.alvaro.musicly.data.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest

/**
 * Verifica que un APK descargado es realmente una actualización de Musicly:
 * mismo paquete, versión superior y firmado con el mismo certificado.
 */
object ApkVerifier {

    fun verify(context: Context, apk: File): Result<Unit> = runCatching {
        require(apk.isFile && apk.length() > 0) { "APK vacío" }
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: error("APK ilegible")
        require(archive.packageName == context.packageName) { "Paquete distinto" }
        val installed = pm.getPackageInfo(context.packageName, flags)
        require(
            PackageInfoCompat.getLongVersionCode(archive) >
                PackageInfoCompat.getLongVersionCode(installed),
        ) { "La versión del APK no es superior a la instalada" }
        val current = signerDigests(installed)
        val candidate = signerDigests(archive)
        require(current.isNotEmpty() && current == candidate) { "Firma distinta" }
    }

    /** SHA-256 (hex) de cada certificado de firma del paquete. */
    private fun signerDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            info.signatures.orEmpty()
        }
        return signatures.map { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }
}
