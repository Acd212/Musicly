package com.alvaro.musicly.data.download

import android.content.Context
import com.alvaro.musicly.R

/** Texto de estado de una descarga para notificación y lista. */
object DownloadStatusFormatter {

    fun format(context: Context, item: DownloadItem): String = when (item.status) {
        DownloadStatus.PENDING -> context.getString(R.string.download_status_pending)
        DownloadStatus.DOWNLOADING ->
            context.getString(R.string.download_status_downloading, item.progress)
        DownloadStatus.CONVERTING ->
            context.getString(R.string.download_status_converting, item.progress)
        DownloadStatus.TAGGING -> context.getString(R.string.download_status_tagging)
        DownloadStatus.PAUSED -> context.getString(R.string.download_status_paused)
        DownloadStatus.COMPLETED -> item.error?.takeIf { it.isNotBlank() }?.let {
            context.getString(R.string.download_status_completed_warning, it)
        } ?: context.getString(R.string.download_status_completed)
        DownloadStatus.FAILED -> context.getString(
            R.string.download_status_failed,
            item.error.orEmpty(),
        )
        DownloadStatus.CANCELLED -> context.getString(R.string.download_status_cancelled)
    }
}
