# Avisos de terceros: reproducción multimedia Android

Onyx declara `org.videolan.android:libvlc-all:3.7.8` para reproducir audio y vídeo locales. El POM publicado en Maven Central identifica el artefacto y declara la GNU Lesser General Public License, versión 2.1 (LGPL-2.1). La copia del texto de licencia está en `COPYING.LGPL-2.1.txt` dentro de este directorio.

- Fuente del artefacto y metadata: <https://repo.maven.apache.org/maven2/org/videolan/android/libvlc-all/3.7.8/libvlc-all-3.7.8.pom>
- Proyecto upstream: <https://code.videolan.org/videolan/libvlcjni>
- Texto de la licencia: <https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html>
- La compilación de Onyx limita el APK a `arm64-v8a` y requiere Android API 26 o posterior.

El POM declara LGPL-2.1. El commit upstream de `libvlcjni` más cercano a la publicación de 3.7.8 usa por defecto el modo de contribs `g` (GPLv3) y habilita DVDread; el `libvlc.so` del AAR contiene funciones DVDread/DVDnav. El POM no registra el commit que produjo el AAR, por lo que VideoLAN debe aclarar esta discrepancia. Este aviso y la copia LGPL no son un inventario completo ni aprobación para distribución pública. Ver `docs/media-playback-distribution.md`.