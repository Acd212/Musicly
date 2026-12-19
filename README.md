# Musicly

Reproductor de música local para Android con búsqueda y descarga de audio de YouTube.

- Reproduce MP3, FLAC, M4A/AAC, OGG/Opus y WAV desde el almacenamiento (incluida microSD).
- Biblioteca con búsqueda, favoritos, historial, listas de reproducción (M3U), cola persistente y vista en lista o tarjetas.
- Edición de etiquetas y carátulas (galería, URL o cámara), búsqueda de metadatos online (MusicBrainz / Cover Art Archive, iTunes y Deezer).
- Ecualizador, volumen extra hasta 200 %, temporizador de apagado, letras (incrustadas o `.lrc`/`.txt`), velocidad de reproducción.
- YouTube: búsqueda, streaming de solo audio, cola y descargas de audio en MP3 (LAME) o formato original, con selector de bitrate.
- Copia de seguridad/restauración de la base de datos y ajustes.

No se publica en Play Store; se distribuye como APK firmado por sideload.

### Permisos

La app usa `MANAGE_EXTERNAL_STORAGE` para editar etiquetas y carátulas por ruta
directa y gestionar la música en cualquier carpeta o microSD. Es un permiso
amplio, aceptado conscientemente al ser una app personal distribuida por
sideload. `REQUEST_INSTALL_PACKAGES` se usa solo para el actualizador interno,
que verifica firma, paquete y versión del APK antes de instalarlo.

## Requisitos para compilar

- JDK 21 (no usar versiones más nuevas para Android).
- Android SDK con la plataforma 36 y build-tools.
- NDK 28.2.13676358 y CMake 3.22.1 (para LAME).
- `ANDROID_HOME` apuntando al SDK.

## Compilar

```bash
# 1. Descargar las herramientas que no están en el repo (LAME 3.100)
scripts/descargar-herramientas

# 2. Compilar (debug o release)
scripts/compilar assembleDebug
scripts/compilar assembleRelease
```

El APK queda en `APK/` con la versión en el nombre (`Musicly-2.1.1.apk` en release,
`Musicly-2.1.1-debug.apk` en debug) y la salida intermedia en `Cache/` (regenerable).

## Licencia

Este proyecto se distribuye bajo **GNU GPL v3** (ver `LICENSE`), porque integra
[NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPLv3).

Créditos y licencias de terceros:

- NewPipe Extractor - GPLv3.
- LAME 3.100 - LGPL.
- jaudiotagger (fork de Adrien Poupa) - LGPL.
- AndroidX, Media3, Material Components, OkHttp, Coil - Apache License 2.0.
- Fuentes Righteous y Poppins - SIL Open Font License.

Uso personal exclusivo. Descargar de YouTube puede ir contra sus términos de servicio.
