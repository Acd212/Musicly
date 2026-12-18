package com.alvaro.musicly.data.youtube

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

/**
 * Implementación de [Downloader] para NewPipe Extractor usando OkHttp.
 * Reenvía método, cabeceras y cuerpo de cada petición tal y como los pide el extractor.
 */
class NewPipeDownloader(
    private val client: OkHttpClient = OkHttpClient(),
) : Downloader() {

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

        client.newCall(httpRequest).execute().use { response ->
            if (response.code == 429) {
                throw ReCaptchaException(
                    "YouTube ha pedido una verificación (captcha)",
                    request.url(),
                )
            }
            return Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                response.body?.string(),
                response.request.url.toString(),
            )
        }
    }
}
