# Avisos de terceros: reproducción multimedia iOS

Onyx integra el paquete oficial de VideoLAN VLCKit `4.0.0-a27`, fijado a la revisión `b6c74182c7b73b497b0072ac6730a290508881ec`. El README upstream indica que VLCKit usa la licencia GNU Lesser General Public License, versión 2.1 o posterior (LGPL-2.1-or-later). El bundle de esta app incluye el texto de licencia en `COPYING.LGPL-2.1.txt`.

- Fuente y release upstream: <https://code.videolan.org/videolan/VLCKit/-/tree/4.0.0-a27>
- Checksum del paquete binario: `0b64fb3008c1a4d8d8733d96e3ac726522fc814a4f026a0b1ac94bbd7bb4533d`
- El paquete upstream admite iOS 15 o posterior; Onyx requiere iOS 18.

El script upstream compila LibVLC de forma estática, clona VLC `master` y recibe `TESTEDHASH` del entorno; no se encontró ese valor en los archivos versionados. El XCFramework contiene símbolos locales de opciones del encoder x264, pero eso no demuestra que la biblioteca x264 esté enlazada. Este aviso refleja la licencia indicada en la documentación upstream, no es un inventario completo ni aprobación para distribuir. Ver `docs/media-playback-distribution.md`.