package com.alvaro.musicly.util

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Lecturas con límite para datos externos (red, backups, listas, carátulas).
 * Evita cargar en memoria archivos enormes o malformados.
 */

const val MB = 1024L * 1024L

/** Lee todo el stream en memoria; falla si supera [maxBytes]. */
fun InputStream.readLimited(maxBytes: Long): ByteArray {
    val out = ByteArrayOutputStream()
    copyLimited(out, maxBytes)
    return out.toByteArray()
}

/** Copia el stream a [out]; falla si supera [maxBytes]. Devuelve los bytes copiados. */
fun InputStream.copyLimited(out: OutputStream, maxBytes: Long): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) throw IOException("El contenido supera el límite permitido")
        out.write(buffer, 0, read)
    }
    return total
}
