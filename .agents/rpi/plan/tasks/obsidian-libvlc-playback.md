# Tareas: reproducción integrada con LibVLC

**Ruta:** Direct inline
**Estado:** Needs your decision
**Plan padre:** `.agents/rpi/plan/tasks/obsidian-parity-completion.md`
**Decisión aprobada:** LibVLC empaquetado; reproducción local de audio y vídeo; macOS primero con puente JNI y `libvlc_video_set_callbacks` a Compose. No usar peers internos de JBR; aceptar posible menor aceleración/rendimiento de vídeo.

## Objetivo

Reproducir adjuntos locales de audio y vídeo dentro de Onyx, con controles y ciclo de vida por host. Mantener el fallback para archivos que no sean medios y no iniciar una reproducción hasta una acción explícita de la persona usuaria.

## Criterios de aceptación

- Audio y vídeo locales se reproducen dentro de la nota en Android, desktop e iOS.
- En desktop macOS, `libvlc_video_set_callbacks` envía frames de hasta 1280×720 a Compose; no se usa el peer interno de JBR.
- El renderer compartido clasifica medios; el binding nativo y el render del vídeo permanecen detrás del contrato del host.
- El reproductor solo abre rutas normalizadas dentro del vault abierto, muestra errores de carga y libera recursos al cerrar o retirar el reproductor.
- Los archivos que no sean medios conservan la tarjeta y la acción de apertura externa.
- Cada distribución registra versiones, ABI/plataformas y licencias de LibVLC y sus módulos redistribuidos; los binarios no se copian al repositorio sin una decisión de packaging.
- Cada cambio de comportamiento sigue RED → GREEN → REFACTOR y se valida con el runner de la plataforma afectada.

## Cortes de trabajo

- [x] `RPI-001` — Android: clasificación compartida de adjuntos, controles Compose y binding oficial `libvlc-all`; audio/vídeo local, error visible y liberación al retirar la vista.
  - `./kotlin test --platform jvm -m sharedLogic && ./kotlin test --platform jvm -m sharedUI` — 412/412; `./kotlin build -m androidApp` y `git diff --check` pasaron.
  - Emulador Android: el WAV llegó al evento `Playing` y el MP4 mostró frames; Play/Pause actualizó el árbol semántico, volver a la nota creó reproductores nuevos y `adb logcat -b crash -d` no reportó fallos. No capturé la salida acústica del emulador.
  - Se retiraron los archivos de QA del vault de prueba; el vault volvió a sus cuatro notas originales.
- [x] `RPI-002` — Desktop macOS arm64: puente JNI a LibVLC; vídeo por `libvlc_video_set_callbacks` hacia Compose, salida RV32 hasta 1280×720 y software decode. El `.app` incluye el runtime y avisos; la configuración de FFmpeg y las dependencias del binario se revisan en RPI-004.
  - `./kotlin test -m desktopApp` — 19/19; `./kotlin test -m sharedUI` — 414/414 JVM + 3/3 Android; `./kotlin test -m sharedLogic` — 218/218.
  - Smoke runner JNI temporal contra `Contents/app-content/libvlc`: audio Play/Pause/Resume; SMPTE video 1280×720 con siete colores correctos y pausa/reanudación.
  - `bash tools/package-desktop-macos.sh`, `git diff --check` y `bash -n` de ambos scripts pasaron. No capturé la salida acústica.
- [x] `RPI-003` — iOS: integrar el paquete binario SPM oficial `VLCKit` `4.0.0-a27` en SwiftUI; validar reproducción y cierre en simulador.
  - `xcodebuild test -project iosApp/module.xcodeproj -scheme app -destination 'platform=iOS Simulator,id=09F35392-4BF2-4166-8564-BCF0A5FD8E69' CODE_SIGNING_ALLOWED=NO` — 50/50 XCTest.
  - XCTest generó audio WAV y vídeo H.264, alcanzó `playing` con VLCKit y liberó el reproductor; el vídeo decodificó con Video Toolbox en una superficie adjunta a `UIWindow`.
  - `./kotlin test --platform jvm -m sharedLogic` — 219/219; `git diff --check` pasó.
  - El dispositivo físico iPhone 16 Pro Max figura como `unavailable` en `xcrun devicectl list devices`; no se hizo QA en hardware.
- [ ] `RPI-004` — Integración: revisión técnica y avisos incluidos en los paquetes Android, desktop macOS e iOS; auditoría completa de licencias pendiente.
  - Evidencia de binario: AAR Maven Central SHA-1 `fc6f64f07720ed2fe3d69e955ad20afe81c85e0b`; sus bibliotecas arm64 coinciden byte por byte con las del APK extraído. El `libvlc.so` exacto exporta símbolos `dvdread`/`dvdnav`.
  - Evidencia de licencia Android: el commit `0c32e70aff29b01a67f5c734f9f7fd72070bbe7b` de `libvlcjni`, contemporáneo al artefacto 3.7.8, fija VLC `84177b2273abc5c4300234e6e18b55a4d2dd5a03` y usa por defecto `AVLC_CONTRIB_LICENSE=g`, que habilita DVDread. El `libvlc.so` del AAR contiene funciones DVDread/DVDnav; el POM no registra el commit de build y declara LGPL-2.1. La discrepancia requiere confirmación de VideoLAN y revisión legal, no es una conclusión legal de esta auditoría.
  - iOS: `Package.swift` fija el XCFramework `VLCKit-4.0-20261203-1741.zip` por checksum, pero no la revisión VLC que produjo sus bibliotecas estáticas. `compileAndBuildVLCKit.sh` clona VLC `master` y recibe `TESTEDHASH` del entorno; no se encontró un valor versionado en el script ni en CI. El binario contiene símbolos locales de opciones x264, lo que no demuestra que la biblioteca x264 esté enlazada.
  - macOS: `otool -L` no muestra FFmpeg dinámico; el plugin avcodec contiene cadenas x264 y no se conoce su configuración estática exacta.
  - Android: `./kotlin build -m androidApp` pasó; `./kotlin run -m androidApp -d emulator-5554` inició la app. El APK extraído pesa 83.089.208 bytes, SHA-256 `e43a922638511a2a953fbed082745b29adf885830687446b2d11be3a1fae10f7`; los dos archivos de licencia/aviso coinciden byte por byte con `androidApp/assets/licenses/`.
  - iOS: `xcodebuild test -project iosApp/module.xcodeproj -scheme app -destination 'platform=iOS Simulator,id=09F35392-4BF2-4166-8564-BCF0A5FD8E69' CODE_SIGNING_ALLOWED=NO` pasó 50/50; el bundle del simulador contiene ambos recursos idénticos a `iosApp/src/`.
  - Desktop: `./kotlin test -m desktopApp` pasó 19/19; `bash tools/package-desktop-macos.sh` regeneró el `.app` arm64 y ambos recursos del runtime coinciden byte por byte con `desktopApp/native/macos/licenses/`.
  - No se construyó ni validó un AAB Android de release. La verificación cubre el APK debug instalado en el emulador, no una publicación release.
  - La distribución pública queda bloqueada por la discrepancia Android y por la procedencia/configuración incompletas de x264/FFmpeg en los tres hosts. No declarar cumplimiento legal.
  - Se enviaron consultas técnicas separadas a las listas de Android e iOS el 2026-12-16; ambas aparecen en la carpeta de enviados. Se omiten los datos de cuenta y los identificadores de mensaje de esta copia pública.
  - VideoLAN dirige preguntas de desarrolladores a sus listas, que solo aceptan inglés y pueden moderar mensajes de no suscriptores. Su página indica que las cuestiones legales deben enviarse por correo postal y no por email/fax.
  - Próximo: esperar respuesta o rebote. Si no llega nada en unos días, comprobar moderación y requisitos de suscripción antes de reenviar. Mantener bloqueada la distribución pública hasta resolver la procedencia y completar la revisión legal.

### RPI-003 — iOS (validado en simulador)

- Aprobado por el usuario después del merge de RPI-002.
- El usuario eligió VLCKit oficial y aceptó la descarga SPM del XCFramework (~902 MiB).
- La opción VLCKit verificada es el tag oficial `4.0.0-a27`; el objeto anotado del tag es `9433847ff212503cbe79b85e22833ae332e2797c` y resuelve al commit `b6c74182c7b73b497b0072ac6730a290508881ec`, como fija `Package.resolved`. Su `Package.swift` publica el producto binario SPM `VLCKit`, mínimo iOS 15, checksum `0b64fb3008c1a4d8d8733d96e3ac726522fc814a4f026a0b1ac94bbd7bb4533d`; el archivo del XCFramework mide 946.104.876 bytes (~902 MiB).
- El target de Onyx usa iOS 18. RPI-003 agrega audio/vídeo al renderer SwiftUI, que antes solo mostraba imágenes locales.
- Las pruebas XCTest validan archivos regulares dentro del vault, rechazan rutas absolutas, traversal, directorios y symlinks externos, y comprueban inicio explícito, pausa/reanudación, error y liberación de recursos.
- El simulador iPhone 18 Pro reproduce WAV y vídeo H.264 generados por las pruebas. No se pudo validar el dispositivo físico porque el iPhone 16 Pro Max conectado figura como no disponible.
- La integración de VLCKit no sustituye la auditoría de licencias/dependencias de la distribución; RPI-004 sigue siendo necesaria.

## Evidencia inicial

- Android oficial publica `org.videolan.android:libvlc-all:3.7.8` como AAR bajo LGPL-2.1; el proyecto limita el APK a `arm64-v8a` y `minSdk 26`.
- VLCJ tiene licencia GPL-3-or-later y no incluye las bibliotecas nativas de LibVLC; Onyx no declara un archivo `LICENSE`. Se eligió un puente JNI directo para este corte. LibVLC sigue requiriendo un runtime nativo empaquetado y un inventario de licencias de sus módulos.
- El tarball oficial VLC 3.0.24 confirma LGPL-2.1 en los fuentes de acceso local, WAV/MP4, LPCM, conversión PCM (`audio_filter/converter/format.c`), mixer float, AUHAL, `swscale.c` y salida por memoria (`libvmem_plugin.dylib`). Se desactiva VideoToolbox con `:avcodec-hw=none`; FFmpeg 8.1.2 se compila sin `--enable-gpl`, sujeto a validar dependencias del binario.
- El equipo local es macOS arm64, con VLC.app 3.0.24, headers de LibVLC y 339 plugins instalados. No se encontró un inventario de licencias por plugin en la app; el paquete debe usar una allowlist auditada y excluir los módulos GPL/no verificados.
- `./kotlin test -m desktopApp` — 19/19; `./kotlin test -m sharedUI` — 414/414 JVM + 3/3 Android; `./kotlin test -m sharedLogic` — 218/218.
- El runner JNI pasó contra `app-content/libvlc` del `.app`: audio Play/Pause/Resume; vídeo 1280×720, muestras SMPTE y pausa/reanudación. No capturé la salida acústica ni ejecuté clicks en la UI de Finder.
- `tools/package-desktop-macos.sh`, `bash -n` de ambos scripts, `git diff --check` y verificación de firmas pasaron.
- La ruta de callbacks Compose evita peers internos de JBR y limita la salida a 1280×720.
- El paquete upstream de VLCKit contiene un binario Apple independiente; el proyecto iOS aún no declara dependencias multimedia externas.
- Compose muestra actualmente adjuntos como tarjetas con apertura externa; SwiftUI muestra los adjuntos como etiquetas.

## Próximo paso

RPI-004 tiene la integración y los avisos empaquetados verificados, pero queda en `Needs your decision`: falta el inventario/licenciamiento de los módulos del AAR y XCFramework y la procedencia/configuración exactas de FFmpeg. No extender el reproductor desktop a Windows/Linux ni declarar aprobada la distribución pública mientras esos puntos sigan abiertos.