# Avisos de terceros: reproducción local macOS

El runtime empaqueta LibVLC 3.0.24 de VideoLAN para macOS arm64 y estos plugins: `libfilesystem_plugin.dylib`, `libwav_plugin.dylib`, `libmp4_plugin.dylib`, `liblpcm_plugin.dylib`, `libauhal_plugin.dylib`, `libavcodec_plugin.dylib`, `libswscale_plugin.dylib`, `libaudio_format_plugin.dylib`, `libfloat_mixer_plugin.dylib` y `libvmem_plugin.dylib`.

- `COPYING.LGPL-2.1.txt` contiene el texto de la LGPL v2.1. El código de LibVLC y los plugins identificados en la allowlist se distribuyen bajo los términos que correspondan a cada componente.
- `libaudio_format_plugin.dylib` procede de `modules/audio_filter/converter/format.c`; `libfloat_mixer_plugin.dylib` procede de `modules/audio_mixer/float.c`. Ambos fuentes están bajo LGPL-2.1.
- `libvmem_plugin.dylib` procede de `modules/video_output/vmem.c`, bajo LGPL-2.1.
- `libswscale_plugin.dylib` procede de `modules/video_chroma/swscale.c`, bajo LGPL-2.1. `otool -L` no muestra una dependencia dinámica de FFmpeg; no se verificó la configuración estática exacta del binario.
- `libavcodec_plugin.dylib` proviene de VLC 3.0.24. `otool -L` no muestra una dependencia dinámica de FFmpeg y `strings` encuentra cadenas x264. Las reglas upstream de x264 solo incluyen ese paquete bajo GPL y usan `REQUIRE_GPL`; no se dispone de la configuración exacta ni del inventario de dependencias estáticas de este binario.
- El código fuente correspondiente a VLC 3.0.24 está disponible en `https://github.com/videolan/vlc/tree/3.0.24`.

Los frameworks de macOS que usa el plugin son parte del sistema y no se redistribuyen. El paquete copia este aviso y `COPYING.LGPL-2.1.txt` a `libvlc/licenses/`. Este inventario no resuelve las posibles dependencias GPL señaladas por las cadenas x264 ni las dependencias estáticas de FFmpeg. No distribuir públicamente el paquete hasta verificar la configuración y las licencias de cada binario.