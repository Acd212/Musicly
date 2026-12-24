package com.alvaro.musicly.data.ytmusic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YtMusicParserMixTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun parse(text: String): JsonObject =
        json.parseToJsonElement(text) as JsonObject

    @Test
    fun `extrae pistas del playlistPanelRenderer de next`() {
        val root = parse(
            """
            {
              "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                  "tabbedRenderer": {
                    "watchNextTabbedResultsRenderer": {
                      "tabs": [
                        {
                          "tabRenderer": {
                            "content": {
                              "musicQueueRenderer": {
                                "content": {
                                  "playlistPanelRenderer": {
                                    "title": "Mix de prueba",
                                    "contents": [
                                      {
                                        "playlistPanelVideoRenderer": {
                                          "videoId": "dQw4w9WgXcQ",
                                          "title": {
                                            "runs": [
                                              { "text": "Never " },
                                              { "text": "Gonna Give You Up" }
                                            ]
                                          },
                                          "longBylineText": {
                                            "runs": [
                                              { "text": "Rick Astley" }
                                            ]
                                          },
                                          "lengthText": { "simpleText": "3:33" },
                                          "thumbnail": {
                                            "thumbnails": [
                                              {
                                                "url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                                                "width": 480,
                                                "height": 360
                                              },
                                              {
                                                "url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg",
                                                "width": 1280,
                                                "height": 720
                                              }
                                            ]
                                          }
                                        }
                                      },
                                      {
                                        "playlistPanelVideoRenderer": {
                                          "videoId": "9bZkp7q19f0",
                                          "title": { "simpleText": "Gangnam Style" },
                                          "shortBylineText": {
                                            "runs": [
                                              { "text": "PSY" }
                                            ]
                                          },
                                          "lengthText": { "simpleText": "1:02:03" },
                                          "thumbnail": {
                                            "thumbnails": [
                                              {
                                                "url": "https://i.ytimg.com/vi/9bZkp7q19f0/hqdefault.jpg",
                                                "width": 480,
                                                "height": 360
                                              }
                                            ]
                                          }
                                        }
                                      }
                                    ]
                                  }
                                }
                              }
                            }
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        )

        val detalle = YtMusicParser.mixDetail(root)

        assertEquals("Mix de prueba", detalle.title)
        assertEquals(2, detalle.songs.size)

        val primera = detalle.songs[0]
        assertEquals("dQw4w9WgXcQ", primera.videoId)
        assertEquals("Never Gonna Give You Up", primera.title)
        assertEquals("Rick Astley", primera.artists)
        assertNull(primera.album)
        assertEquals(213L, primera.durationSeconds)
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg",
            primera.thumbnailUrl,
        )

        val segunda = detalle.songs[1]
        assertEquals("9bZkp7q19f0", segunda.videoId)
        assertEquals("Gangnam Style", segunda.title)
        assertEquals("PSY", segunda.artists)
        assertEquals(3723L, segunda.durationSeconds)
        assertEquals(
            "https://i.ytimg.com/vi/9bZkp7q19f0/hqdefault.jpg",
            segunda.thumbnailUrl,
        )
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg",
            detalle.thumbnailUrl,
        )
    }

    @Test
    fun `tolera campos ausentes y entradas invalidas o duplicadas`() {
        val root = parse(
            """
            {
              "playlistPanelRenderer": {
                "contents": [
                  {
                    "playlistPanelVideoRenderer": {
                      "title": { "simpleText": "Sin videoId" }
                    }
                  },
                  {
                    "playlistPanelVideoRenderer": {
                      "videoId": "dQw4w9WgXcQ",
                      "title": { "simpleText": "Primera" }
                    }
                  },
                  {
                    "playlistPanelVideoRenderer": {
                      "videoId": "dQw4w9WgXcQ",
                      "title": { "simpleText": "Duplicada" }
                    }
                  },
                  {
                    "playlistPanelVideoRenderer": {
                      "videoId": "9bZkp7q19f0",
                      "title": { "simpleText": "Sin duracion ni artista" },
                      "lengthText": { "simpleText": "no es duracion" }
                    }
                  }
                ]
              }
            }
            """.trimIndent(),
        )

        val detalle = YtMusicParser.mixDetail(root)

        assertEquals("", detalle.title)
        assertEquals(2, detalle.songs.size)
        assertEquals("dQw4w9WgXcQ", detalle.songs[0].videoId)
        assertEquals("Primera", detalle.songs[0].title)
        assertEquals("", detalle.songs[0].artists)
        assertEquals(0L, detalle.songs[0].durationSeconds)
        assertNull(detalle.songs[0].thumbnailUrl)
        assertEquals("9bZkp7q19f0", detalle.songs[1].videoId)
        assertEquals(0L, detalle.songs[1].durationSeconds)
    }

    @Test
    fun `respuesta vacia no rompe`() {
        val detalle = YtMusicParser.mixDetail(parse("{}"))
        assertEquals("", detalle.title)
        assertEquals(emptyList<YtMusicSong>(), detalle.songs)
        assertNull(detalle.thumbnailUrl)
    }
}
