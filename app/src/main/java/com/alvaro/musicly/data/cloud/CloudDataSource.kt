package com.alvaro.musicly.data.cloud

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import com.alvaro.musicly.data.youtube.YouTubeHttp
import java.io.IOException

/**
 * Convierte las URIs `musicly-cloud://gdrive/<remoteId>` en la URL HTTPS real
 * de Google Drive usando la clave personal del usuario, solo si Nube está
 * activada y con clave. El resto de URIs pasan por DefaultDataSource.
 */
@OptIn(UnstableApi::class)
class CloudDataSourceFactory(
    private val settings: CloudSettings,
    private val network: NetworkMonitor,
    private val client: GoogleDriveClient,
    private val defaultFactory: DataSource.Factory,
    private val cloudHttpFactory: DefaultHttpDataSource.Factory,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = CloudDataSource(
        settings = settings,
        network = network,
        client = client,
        defaultFactory = defaultFactory,
        cloudHttpFactory = cloudHttpFactory,
    )
}

@OptIn(UnstableApi::class)
private class CloudDataSource(
    private val settings: CloudSettings,
    private val network: NetworkMonitor,
    private val client: GoogleDriveClient,
    private val defaultFactory: DataSource.Factory,
    private val cloudHttpFactory: DefaultHttpDataSource.Factory,
) : DataSource {

    private val listeners = mutableListOf<TransferListener>()
    private var delegate: DataSource? = null
    private var currentUri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
    }

    private fun attach(listenerTarget: DataSource) {
        if (listeners.isEmpty()) return
        listenerTarget.addTransferListener(object : TransferListener {
            override fun onTransferInitializing(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
            ) {
                listeners.toList().forEach {
                    it.onTransferInitializing(source, dataSpec, isNetwork)
                }
            }

            override fun onTransferStart(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
            ) {
                listeners.toList().forEach { it.onTransferStart(source, dataSpec, isNetwork) }
            }

            override fun onBytesTransferred(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
                bytesTransferred: Int,
            ) {
                listeners.toList().forEach {
                    it.onBytesTransferred(source, dataSpec, isNetwork, bytesTransferred)
                }
            }

            override fun onTransferEnd(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
            ) {
                listeners.toList().forEach { it.onTransferEnd(source, dataSpec, isNetwork) }
            }
        })
    }

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        val remoteId = CloudIds.remoteIdFromUri(uri.toString())
        if (remoteId == null) {
            val fallback = defaultFactory.createDataSource()
            attach(fallback)
            delegate = fallback
            currentUri = uri
            return fallback.open(dataSpec)
        }
        if (!settings.isEnabled || settings.apiKey.isBlank()) {
            throw IOException("Nube desactivada")
        }
        if (!network.isOnlineNow) throw IOException("Sin conexión")
        val url = try {
            client.mediaUrl(remoteId, settings.apiKey)
        } catch (e: Exception) {
            throw IOException("No se pudo preparar el audio de Drive", e)
        }
        val httpsUri = Uri.parse(url.toString())
        val cloud = cloudHttpFactory.createDataSource()
        attach(cloud)
        delegate = cloud
        currentUri = httpsUri
        return cloud.open(dataSpec.withUri(httpsUri))
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = currentUri

    override fun getResponseHeaders(): Map<String, List<String>> =
        delegate?.responseHeaders ?: emptyMap()

    override fun close() {
        val current = delegate
        delegate = null
        currentUri = null
        current?.close()
    }
}

/** Fábrica para el reproductor: URIs locales, YouTube y Google Drive. */
@OptIn(UnstableApi::class)
fun buildPlaybackDataSourceFactory(
    context: Context,
    settings: CloudSettings,
    network: NetworkMonitor,
    client: GoogleDriveClient,
    youtubeHttpFactory: DefaultHttpDataSource.Factory,
): DataSource.Factory {
    val defaultFactory = DefaultDataSource.Factory(context, youtubeHttpFactory)
    val cloudHttpFactory = DefaultHttpDataSource.Factory()
        .setUserAgent(YouTubeHttp.USER_AGENT)
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(30_000)
        .setAllowCrossProtocolRedirects(true)
    return CloudDataSourceFactory(
        settings = settings,
        network = network,
        client = client,
        defaultFactory = defaultFactory,
        cloudHttpFactory = cloudHttpFactory,
    )
}
