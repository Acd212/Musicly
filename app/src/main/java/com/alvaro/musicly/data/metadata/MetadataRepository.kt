package com.alvaro.musicly.data.metadata

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.alvaro.musicly.data.network.SafeUrls
import com.alvaro.musicly.util.MB
import com.alvaro.musicly.util.readLimited
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class MetadataCandidate(
    val id: String,
    val source: String,
    val title: String,
    val artist: String,
    val album: String?,
    val year: Int?,
    val trackNumber: Int?,
    val discNumber: Int?,
    val genre: String?,
    val coverUrl: String?,
    val score: Int = 0,
)

@Serializable
private data class MbSearchResponse(
    val recordings: List<MbRecording> = emptyList(),
)

@Serializable
private data class MbRecording(
    val id: String = "",
    val title: String = "",
    val score: Int? = null,
    @SerialName("artist-credit") val artistCredit: List<MbArtistCredit> = emptyList(),
    val releases: List<MbRelease> = emptyList(),
)

@Serializable
private data class MbArtistCredit(
    val name: String = "",
    val joinphrase: String? = null,
)

@Serializable
private data class MbRelease(
    val id: String = "",
    val title: String = "",
    val date: String? = null,
    val country: String? = null,
    val status: String? = null,
    @SerialName("release-group") val releaseGroup: MbReleaseGroup? = null,
    val media: List<MbMedium> = emptyList(),
)

@Serializable
private data class MbReleaseGroup(
    val id: String = "",
    @SerialName("primary-type") val primaryType: String? = null,
)

@Serializable
private data class MbMedium(
    val position: Int? = null,
    val track: List<MbTrack> = emptyList(),
)

@Serializable
private data class MbTrack(
    val number: String? = null,
)

@Serializable
private data class DeezerSearchResponse(
    val data: List<DeezerTrack> = emptyList(),
)

@Serializable
private data class DeezerTrack(
    val title: String = "",
    val artist: DeezerArtist? = null,
    val album: DeezerAlbum? = null,
    val score: Int? = null,
)

@Serializable
private data class DeezerArtist(
    val name: String = "",
)

@Serializable
private data class DeezerAlbum(
    val title: String = "",
    @SerialName("cover_big") val coverBig: String? = null,
    @SerialName("cover_xl") val coverXl: String? = null,
    @SerialName("cover_medium") val coverMedium: String? = null,
)

@Serializable
private data class ItunesResponse(
    val results: List<ItunesTrack> = emptyList(),
)

@Serializable
private data class ItunesTrack(
    val trackName: String? = null,
    val artistName: String? = null,
    @SerialName("collectionName") val collectionName: String? = null,
    @SerialName("releaseDate") val releaseDate: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val artworkUrl100: String? = null,
    @SerialName("primaryGenreName") val genre: String? = null,
)

/**
 * Búsqueda de metadatos: MusicBrainz (principal) con portada de Cover Art
 * Archive, e iTunes Search API y Deezer como respaldos (portada y campos).
 */
class MetadataRepository(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .addNetworkInterceptor(SafeUrls.validatingInterceptor(SafeUrls.COVER_HOSTS))
        .build(),
) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    suspend fun search(title: String, artist: String): Result<List<MetadataCandidate>> =
        withContext(Dispatchers.IO) {
            var anySuccess = false
            val results = mutableListOf<MetadataCandidate>()

            runCatching { searchMusicBrainz(title, artist) }
                .onSuccess {
                    anySuccess = true
                    results += it
                }
            // MusicBrainz limita a ~1 petición/s; los respaldos se consultan después.
            runCatching { searchItunes(title, artist) }
                .onSuccess {
                    anySuccess = true
                    results += it
                }
            runCatching { searchDeezer(title, artist) }
                .onSuccess {
                    anySuccess = true
                    results += it
                }

            if (!anySuccess) {
                Result.failure(IllegalStateException("Sin conexión o servicios no disponibles"))
            } else {
                Result.success(results.sortedByDescending { it.score })
            }
        }

    fun fetchCover(url: String): ByteArray? = runCatching {
        val safeUrl = SafeUrls.requireSafe(url, SafeUrls.COVER_HOSTS)
        val request = Request.Builder().url(safeUrl).header("User-Agent", USER_AGENT).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body ?: return@use null
            if (body.contentLength() > MAX_COVER_BYTES) return@use null
            body.byteStream().readLimited(MAX_COVER_BYTES)
        }
    }.getOrNull()

    private fun ResponseBody.limitedString(): String =
        byteStream().readLimited(MAX_JSON_BYTES).toString(Charsets.UTF_8)

    private fun searchMusicBrainz(title: String, artist: String): List<MetadataCandidate> {
        val query = buildString {
            append("recording:\"")
            append(title.replace("\"", " "))
            append("\"")
            if (artist.isNotBlank()) {
                append(" AND artist:\"")
                append(artist.replace("\"", " "))
                append("\"")
            }
        }
        val url = "https://musicbrainz.org/ws/2/recording/?query=" +
            URLEncoder.encode(query, "UTF-8") +
            "&fmt=json&limit=10"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()
        val body = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("MusicBrainz HTTP ${response.code}")
            response.body?.limitedString().orEmpty()
        }
        val parsed = json.decodeFromString(MbSearchResponse.serializer(), body)
        return parsed.recordings.mapNotNull { recording ->
            val recordingTitle = recording.title.trim().ifEmpty { return@mapNotNull null }
            val artistName = recording.artistCredit.joinToString("") { credit ->
                credit.name + (credit.joinphrase ?: "")
            }.trim()
            val release = chooseRelease(recording.releases)
            val album = release?.title?.takeIf { it.isNotBlank() }
            val year = release?.date?.take(4)?.toIntOrNull()
            val trackNumber = release?.media?.firstOrNull()?.track?.firstOrNull()?.number
                ?.toIntOrNull()
            val discNumber = release?.media?.firstOrNull()?.position
            val releaseGroupId = release?.releaseGroup?.id?.takeIf { it.isNotBlank() }
            MetadataCandidate(
                id = "mb:${recording.id}",
                source = "MusicBrainz",
                title = recordingTitle,
                artist = artistName,
                album = album,
                year = year,
                trackNumber = trackNumber,
                discNumber = discNumber,
                genre = null,
                coverUrl = releaseGroupId?.let {
                    "https://coverartarchive.org/release-group/$it/front-500"
                },
                score = recording.score ?: 0,
            )
        }
    }

    private fun chooseRelease(releases: List<MbRelease>): MbRelease? {
        if (releases.isEmpty()) return null
        return releases.firstOrNull { release ->
            release.releaseGroup?.primaryType in PREFERRED_RELEASE_TYPES &&
                release.media.any { medium ->
                    medium.track.any { it.number?.toIntOrNull() != null }
                }
        } ?: releases.firstOrNull { it.releaseGroup?.primaryType in PREFERRED_RELEASE_TYPES }
            ?: releases.first()
    }

    private fun searchItunes(title: String, artist: String): List<MetadataCandidate> {
        val term = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
        val url = "https://itunes.apple.com/search?term=" +
            URLEncoder.encode(term, "UTF-8") +
            "&entity=song&limit=10"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        val body = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("iTunes HTTP ${response.code}")
            response.body?.limitedString().orEmpty()
        }
        val parsed = json.decodeFromString(ItunesResponse.serializer(), body)
        return parsed.results.mapNotNull { track ->
            val trackTitle = track.trackName?.trim().orEmpty()
            if (trackTitle.isEmpty()) return@mapNotNull null
            MetadataCandidate(
                id = "itunes:${trackTitle}:${track.artistName}:${track.collectionName}",
                source = "iTunes",
                title = trackTitle,
                artist = track.artistName?.trim().orEmpty(),
                album = track.collectionName?.trim()?.takeIf { it.isNotEmpty() },
                year = track.releaseDate?.take(4)?.toIntOrNull(),
                trackNumber = track.trackNumber,
                discNumber = track.discNumber,
                genre = track.genre?.trim()?.takeIf { it.isNotEmpty() },
                coverUrl = track.artworkUrl100?.replace("100x100bb", "600x600bb"),
                score = 85,
            )
        }
    }

    private fun searchDeezer(title: String, artist: String): List<MetadataCandidate> {
        val term = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
        val url = "https://api.deezer.com/search?q=" +
            URLEncoder.encode(term, "UTF-8") +
            "&limit=10"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()
        val body = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Deezer HTTP ${response.code}")
            response.body?.limitedString().orEmpty()
        }
        val parsed = json.decodeFromString(DeezerSearchResponse.serializer(), body)
        return parsed.data.mapNotNull { track ->
            val trackTitle = track.title.trim()
            if (trackTitle.isEmpty()) return@mapNotNull null
            val albumTitle = track.album?.title?.trim()?.takeIf { it.isNotEmpty() }
            val coverUrl = track.album?.let { album ->
                album.coverXl?.takeIf { it.isNotBlank() }
                    ?: album.coverBig?.takeIf { it.isNotBlank() }
                    ?: album.coverMedium
            }
            MetadataCandidate(
                id = "deezer:${trackTitle}:${track.artist?.name.orEmpty()}:${albumTitle.orEmpty()}",
                source = "Deezer",
                title = trackTitle,
                artist = track.artist?.name?.trim().orEmpty(),
                album = albumTitle,
                year = null,
                trackNumber = null,
                discNumber = null,
                genre = null,
                coverUrl = coverUrl,
                score = track.score ?: 80,
            )
        }
    }

    private companion object {
        const val USER_AGENT = "Musicly/0.1.0 ( personal music app )"
        const val MAX_COVER_BYTES = 10 * MB
        const val MAX_JSON_BYTES = 2 * MB
        val PREFERRED_RELEASE_TYPES = setOf("Album", "Single", "EP")
    }
}
