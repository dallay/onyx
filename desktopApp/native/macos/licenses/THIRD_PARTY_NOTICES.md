# Avisos de terceros: reproducción local macOS

El runtime macOS empaqueta LibVLC 3.0.24 y los plugins allowlisted para acceso local, WAV/MP4, LPCM, conversión PCM, mixer float, AUHAL, decodificación avcodec por software, conversión de vídeo `libswscale_plugin.dylib` y salida de vídeo a memoria (`libvmem_plugin.dylib`).

- `COPYING.LGPL-2.1.txt` contiene la licencia LGPL v2.1 aplicable a LibVLC y a los plugins VLC verificados en la allowlist del runtime.
- `libaudio_format_plugin.dylib` procede de `modules/audio_filter/converter/format.c`; `libfloat_mixer_plugin.dylib` procede de `modules/audio_mixer/float.c`. Ambos fuentes están bajo LGPL-2.1.
- `libvmem_plugin.dylib` procede de `modules/video_output/vmem.c`, bajo LGPL-2.1.
- `libswscale_plugin.dylib` procede de `modules/video_chroma/swscale.c`, bajo LGPL-2.1; utiliza FFmpeg 8.1.2 con `--enable-gpl` desactivado.
- `libavcodec_plugin.dylib` proviene de VLC 3.0.24, con FFmpeg 8.1.2. Las reglas upstream de VLC no habilitan `--enable-gpl`; este módulo queda sujeto a validar dependencias del artefacto binario antes de distribuirlo.
- El código fuente correspondiente a VLC 3.0.24 está disponible en `https://github.com/videolan/vlc/tree/3.0.24`.

Los frameworks de macOS que usa el plugin son parte del sistema y no se redistribuyen. El paquete debe copiar este aviso y `COPYING.LGPL-2.1.txt` a `libvlc/licenses/`. Si cambia la versión, la allowlist o una dependencia dinámica, se debe revisar y actualizar este inventario antes de generar un paquete distribuible.