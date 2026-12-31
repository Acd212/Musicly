# Musicly

Reproductor de música local para Android con YouTube Music anónimo, búsqueda (también por enlace pegado de YouTube) y descarga de audio de YouTube.

- Reproduce MP3, FLAC, M4A/AAC, OGG/Opus y WAV desde el almacenamiento (incluida microSD).
- Biblioteca con búsqueda, favoritos, historial, listas de reproducción (M3U), cola persistente y vista en lista o tarjetas.
- Edición de etiquetas y carátulas (galería, URL o cámara), búsqueda de metadatos online (MusicBrainz / Cover Art Archive, iTunes y Deezer).
- Ecualizador, volumen extra hasta 200 %, temporizador de apagado, letras (incrustadas o `.lrc`/`.txt`), velocidad de reproducción.
- YouTube Music anónimo: Inicio (con buscador integrado), Explorar, Biblioteca y Ajustes, filtros de canciones, álbumes, listas y artistas, con detalle de álbum/lista/artista, reproducción en cola y descargas. El buscador también acepta enlaces pegados de YouTube (vídeo y/o lista).
- YouTube: búsqueda por texto o por enlace pegado (vídeo/lista), streaming de solo audio, cola y descargas de audio en MP3 (LAME) o formato original, con selector de bitrate.
- Nube (Google Drive): enlaza carpetas públicas, streaming, árbol jerárquico en Carpetas y descarga con disponibilidad offline.
- Copia de seguridad/restauración de la base de datos y ajustes.
- Icono adaptativo para API 26+ (fondo con degradado oscuro, primer plano con degradado rosa/violeta/cian y variante monocroma) con PNG legacy por densidad para versiones anteriores.

No se publica en Play Store; se distribuye como APK firmado por sideload.

### Novedades 3.7.2

- Nuevo identificador de paquete `com.acd212.musicly`: al ser distinto del anterior, se instala como app independiente (reinstalación limpia).
- Limpieza de scripts de entorno para no depender de rutas locales.

### Novedades 3.7.1

- Navegación entre pantallas centralizada con `Navigator` (`singleTop`/`singleTask`/`REORDER_TO_FRONT`): al volver desde una notificación se abre la biblioteca y el reproductor ya no se cierra solo al cambiar de pista (auto-cierre corregido con un margen cancelable).
- Teclado en Android 16 corregido en la búsqueda de YouTube (el inset de IME se aplica solo al contenedor de resultados, sin IME en la raíz) y eliminado el parpadeo del foco/cursor en los buscadores offline y de YouTube.
- Seguridad: la clave API de Google Drive se guarda cifrada con `EncryptedSharedPreferences` (con migración desde el texto plano) y la actualización in-app exige SHA-256 y lo compara en tiempo constante.
- Rendimiento: listas con `DiffUtil`/`ListAdapter` sin `notifyDataSetChanged`, sondeo del reproductor solo cuando está iniciado y reproduciendo, debounce de escaneo y firma de render en la pantalla principal, y refresco diferencial de la cola.

### Permisos

La app usa `MANAGE_EXTERNAL_STORAGE` para editar etiquetas y carátulas por ruta
directa y gestionar la música en cualquier carpeta o microSD. Es un permiso
amplio, aceptado conscientemente al ser una app personal distribuida por
sideload. `REQUEST_INSTALL_PACKAGES` se usa solo para el actualizador interno,
que verifica firma, paquete y versión del APK antes de instalarlo.

### YouTube Music (modo anónimo)

La pantalla de YouTube Music no requiere cuenta ni inicio de sesión y no usa
cookies. Tiene cuatro pestañas: **Inicio**, **Explorar**, **Biblioteca** y
**Ajustes** (icono de engranaje).

- **Inicio y Explorar:** descubrimiento anónimo mediante la API web interna de
  YouTube Music (`WEB_REMIX` de InnerTube), con carruseles horizontales y listas
  de canciones. Si Inicio falla, se usa el kiosco `trending_music` de NewPipe
  Extractor como respaldo, con opción de reintentar.
- **Buscar (integrado en Inicio):** el buscador está arriba en Inicio, con
  filtros de **Canciones**, **Álbumes**, **Listas** y **Artistas**. La búsqueda
  de canciones usa NewPipe Extractor; álbumes, listas y artistas usan InnerTube.
  También acepta un enlace de YouTube pegado (`youtube.com/watch?v=`,
  `youtu.be/`, `music.youtube.com`, `m.youtube.com`, `/shorts/`, `/live/`,
  `/embed/` o `playlist?list=`, con o sin esquema y con parámetros extra):
  se ignora el filtro de chips y el vídeo se abre como canción
  reproducible/descargable y la lista como tarjeta que abre su detalle; si
  falla solo la lista se muestra la canción, y un enlace sin ID válido
  muestra un error específico. Los enlaces de **Mix/Radio** (`list=RD...`) se
  resuelven por el endpoint `next` de InnerTube, porque YouTube rechaza
  abrirlos con `browse`/NewPipe, y su tarjeta abre la lista con las pistas
  (primera página, ~50). El texto normal se busca como siempre.
- **Detalle:** álbumes, listas y artistas tienen pantalla propia con pistas,
  «Reproducir todo», añadir a cola y descargar.
- **Reproducción y descargas:** reutilizan la cola, el reproductor y el sistema
  de descargas existentes (MP3 con LAME o formato original, con bitrate y
  ubicación configurables). La extracción de audio y las descargas usan NewPipe
  Extractor.
- **Biblioteca:** muestra las descargas completadas de YouTube Music y también
  las canciones locales guardadas en `Music/Musicly` (aunque se limpien las
  descargas terminadas o se cierre la app). Cada canción muestra su carátula
  local, se puede reproducir sin conexión y tiene botón para añadir a la cola.
  En el menú de desbordamiento (⋮) de la Biblioteca aparecen **«Añadir todas a la
  cola»** (cuando hay canciones), **Temporizador** y **Efectos de sonido**.
- **Menú superior:** **Cola**, **Descargas** y el desbordamiento con
  **Historial** (además de las acciones extra solo en Biblioteca). **Ajustes**
  abre desde su pestaña con el engranaje.

### Nube (Google Drive)

La integración con la Nube está **desactivada por defecto** y no hace peticiones
de red hasta activarla. Se configura en **Ajustes → Nube**:

- Activa el interruptor y guarda una **clave API de Google Cloud** restringida a
  **Google Drive API** (no se usa OAuth ni inicio de sesión).
- La clave se guarda cifrada con `EncryptedSharedPreferences` privadas
  (`musicly_cloud`, con migración automática desde el texto plano), queda
  excluida de las copias de seguridad y nunca se escribe en los logs.
- Solo se admiten **enlaces públicos a carpetas** de Drive. La sincronización es
  recursiva (incluye subcarpetas) y las canciones aparecen en la biblioteca con
  icono de nube; en Carpetas se navega el árbol real con migas y contadores.

Las pistas en streaming son de solo lectura. Al **descargarlas** pasan a ser
canciones locales editables (sin duplicados y conservando el icono de nube) en
`Music/Musicly/Nube/Google Drive/<ruta>`; editar sus etiquetas nunca modifica la
copia en Drive. Sin conexión, el streaming se atenúa con el motivo y no se
reproduce, mientras que las copias descargadas siguen disponibles. Si una copia
desaparece de Drive, la siguiente sincronización le quita el icono pero conserva
el archivo local; desenlazar una carpeta deja las copias como canciones locales
normales. OneDrive no está incluido en esta versión.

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

El APK queda en `APK/` con la versión en el nombre (`Musicly-3.7.2.apk` en release,
`Musicly-3.7.2-debug.apk` en debug) y la salida intermedia en `Cache/` (regenerable).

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
