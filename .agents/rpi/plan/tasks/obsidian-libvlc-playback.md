# Tareas: reproducción integrada con LibVLC

**Ruta:** Direct inline
**Estado:** Ready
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
- [x] `RPI-002` — Desktop macOS arm64: puente JNI a LibVLC; vídeo por `libvlc_video_set_callbacks` hacia Compose, salida RV32 hasta 1280×720 y software decode. El `.app` incluye el runtime LGPL auditado.
  - `./kotlin test -m desktopApp` — 19/19; `./kotlin test -m sharedUI` — 414/414 JVM + 3/3 Android; `./kotlin test -m sharedLogic` — 218/218.
  - Smoke runner JNI temporal contra `Contents/app-content/libvlc`: audio Play/Pause/Resume; SMPTE video 1280×720 con siete colores correctos y pausa/reanudación.
  - `bash tools/package-desktop-macos.sh`, `git diff --check` y `bash -n` de ambos scripts pasaron. No capturé la salida acústica.
- [ ] `RPI-003` — iOS: integrar `MobileVLCKit`/`VLCKit` con SwiftUI y resolver la distribución del framework compatible; verificar reproducción y cierre en simulador y dispositivo cuando esté disponible.
- [ ] `RPI-004` — Integración: revisar reproducción en los tres hosts, empaquetado, ABI/plataformas, avisos legales y documentación; actualizar el plan padre.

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

RPI-002 queda listo para revisión. Detenerse aquí y solicitar aprobación antes de iniciar RPI-003 (iOS) o extender RPI-002 a Windows/Linux.