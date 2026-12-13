# Tareas: reproducción integrada con LibVLC

**Ruta:** Direct inline
**Estado:** Working
**Plan padre:** `.agents/rpi/plan/tasks/obsidian-parity-completion.md`
**Decisión aprobada:** LibVLC empaquetado; reproducción local de audio y vídeo.

## Objetivo

Reproducir adjuntos locales de audio y vídeo dentro de Onyx, con controles y ciclo de vida por host. Mantener el fallback para archivos que no sean medios y no iniciar una reproducción hasta una acción explícita de la persona usuaria.

## Criterios de aceptación

- Audio y vídeo locales se reproducen dentro de la nota en Android, desktop e iOS.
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
- [ ] `RPI-002` — Desktop: integrar `vlcj` y resolver cómo se distribuye LibVLC nativo por sistema operativo; verificar audio/vídeo y cierre del reproductor.
- [ ] `RPI-003` — iOS: integrar `MobileVLCKit`/`VLCKit` con SwiftUI y resolver la distribución del framework compatible; verificar reproducción y cierre en simulador y dispositivo cuando esté disponible.
- [ ] `RPI-004` — Integración: revisar reproducción en los tres hosts, empaquetado, ABI/plataformas, avisos legales y documentación; actualizar el plan padre.

## Evidencia inicial

- Android oficial publica `org.videolan.android:libvlc-all:3.7.8` como AAR bajo LGPL-2.1; el proyecto limita el APK a `arm64-v8a` y `minSdk 26`.
- `vlcj` es el binding Java, no incluye las bibliotecas nativas de LibVLC; el empaquetado desktop sigue por resolver.
- El paquete upstream de VLCKit contiene un binario Apple independiente; el proyecto iOS aún no declara dependencias multimedia externas.
- Compose muestra actualmente adjuntos como tarjetas con apertura externa; SwiftUI muestra los adjuntos como etiquetas.

## Próximo paso

Implementar y validar solamente `RPI-001`; detenerse para revisión antes de empezar los cortes desktop e iOS.