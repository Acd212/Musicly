package com.acd212.musicly.data.youtube

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.util.concurrent.ConcurrentHashMap

/**
 * Implementación de [Downloader] para NewPipe Extractor usando OkHttp.
 * Reenvía método, cabeceras y cuerpo de cada petición tal y como los pide el extractor.
 *
 * Además registra las llamadas HTTP marcadas como de búsqueda (ver
 * [withinSearchCall]) para poder cancelar solo esas al iniciar otra búsqueda:
 * el extractor ejecuta de forma bloqueante en el hilo llamante, así que el
 * trabajo de corutina cancelado no liberaría el hilo ni la petición por sí solo.
 * Las llamadas que no son de búsqueda (resolución de audio, portada…) no se
 * registran ni se cancelan aquí.
 */
class NewPipeDownloader(
    private val client: OkHttpClient = OkHttpClient(),
) : Downloader() {

    private val searchCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()
    private val searchCallThread = ThreadLocal<Boolean>()

    /**
     * Ejecuta [block] marcando en el hilo actual que las llamadas HTTP que haga
     * el extractor durante la ejecución son de búsqueda cancelables. La marca
     * se restaura al salir, incluso si ya había una marca exterior.
     */
    fun <T> withinSearchCall(block: () -> T): T {
        val previous = searchCallThread.get()
        searchCallThread.set(true)
        return try {
            block()
        } finally {
            if (previous == null) {
                searchCallThread.remove()
            } else {
                searchCallThread.set(previous)
            }
        }
    }

    /** Cancela las llamadas de búsqueda en curso registradas en este momento. */
    fun cancelCurrentSearchCalls() {
        searchCalls.toList().forEach { call -> runCatching { call.cancel() } }
    }

    /** Alias de [cancelCurrentSearchCalls]: cancela la petición de búsqueda actual. */
    fun cancelCurrent() = cancelCurrentSearchCalls()

    override fun execute(request: Request): Response {
        val method = request.httpMethod()
        val data = request.dataToSend()
        // El Content-Type lo aporta el propio extractor en las cabeceras; el cuerpo
        // no debe imponer uno propio.
        val body = when {
            method == "GET" || method == "HEAD" -> null
            data != null -> data.toRequestBody(null)
            else -> ByteArray(0).toRequestBody(null)
        }

        val httpRequest = okhttp3.Request.Builder()
            .url(request.url())
            .method(method, body)
            .apply {
                request.headers().forEach { (name, values) ->
                    values.forEach { value -> addHeader(name, value) }
                }
            }
            .build()

        val call = client.newCall(httpRequest)
        val isSearchCall = searchCallThread.get() == true
        if (isSearchCall) searchCalls.add(call)
        return try {
            call.execute().use { response ->
                if (response.code == 429) {
                    throw ReCaptchaException(
                        "YouTube ha pedido una verificación (captcha)",
                        request.url(),
                    )
                }
                Response(
                    response.code,
                    response.message,
                    response.headers.toMultimap(),
                    response.body?.string(),
                    response.request.url.toString(),
                )
            }
        } finally {
            if (isSearchCall) searchCalls.remove(call)
        }
    }
}
