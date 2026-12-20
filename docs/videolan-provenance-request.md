# Consulta de procedencia para VideoLAN

**Estado:** consultas técnicas enviadas a las listas de Android e iOS el 2026-12-16; pendientes de respuesta. El borrador combinado de abajo no se envió.

Esta consulta pide datos técnicos de construcción y contenido binario. No pide una opinión legal.

## Canal oficial

La página de desarrolladores dirige las consultas técnicas a la esquina de desarrolladores y a las listas de correo. Las listas son solo en inglés y los mensajes de personas no suscritas pasan por moderación: <https://www.videolan.org/developers/> · <https://www.videolan.org/developers/lists.html>.

La página oficial de contacto dice que los asuntos legales deben enviarse por correo postal; VideoLAN no acepta esos asuntos por email o fax. No usé el email general, que la página marca explícitamente como no apto para solicitudes de soporte: <https://www.videolan.org/contact.html>.

## Evidencia técnica adjunta

- Android: `org.videolan.android:libvlc-all:3.7.8`; SHA-1 del AAR `fc6f64f07720ed2fe3d69e955ad20afe81c85e0b`. El POM declara LGPL-2.1; el AAR no incluye archivos de licencia/aviso y su `libvlc.so` arm64 exporta funciones DVDread/DVDnav. El commit upstream contemporáneo `libvlcjni@0c32e70aff29b01a67f5c734f9f7fd72070bbe7b` fija VLC `84177b2273abc5c4300234e6e18b55a4d2dd5a03`; el script usa por defecto `AVLC_CONTRIB_LICENSE=g` y habilita DVDread en ese modo. El POM no identifica el commit que produjo el AAR, así que esta fuente no se presenta como procedencia demostrada del binario.
- iOS: VLCKit `4.0.0-a27`, revisión SPM `b6c74182c7b73b497b0072ac6730a290508881ec`, checksum XCFramework `0b64fb3008c1a4d8d8733d96e3ac726522fc814a4f026a0b1ac94bbd7bb4533d`. El script upstream clona VLC `master` y lee `TESTEDHASH` del entorno; no se encontró un valor versionado en el script ni en CI. El binario contiene símbolos locales de opciones x264, que no demuestran que la biblioteca x264 esté enlazada.
- macOS: VLC 3.0.24, runtime arm64 y allowlist descrita en `desktopApp/native/macos/licenses/THIRD_PARTY_NOTICES.md`. `otool -L` no muestra FFmpeg dinámico; `strings` encuentra cadenas x264 en `libavcodec_plugin.dylib`. No se obtuvo la configuración ni el inventario de dependencias estáticas del runtime.

## Borrador combinado no enviado

```text
Subject: Build provenance and module manifest for LibVLC 3.7.8 Android and VLCKit 4.0.0-a27

Hello VideoLAN developers,

We are integrating VideoLAN media components in a cross-platform application and need technical build-provenance information before we can evaluate redistribution. We are not asking for legal advice.

For the Android artifact org.videolan.android:libvlc-all:3.7.8 (AAR SHA-1 fc6f64f07720ed2fe3d69e955ad20afe81c85e0b):

1. Which exact VLC/libvlcjni commits, patches, configure options, and contrib license mode produced this published AAR?
2. Which modules and static dependencies are included, and where is the corresponding source archive or source-offer information?
3. The Maven POM declares LGPL-2.1, while the contemporaneous libvlcjni source defaults AVLC_CONTRIB_LICENSE to g and enables DVDread in that mode. The AAR's arm64 libvlc.so exports DVDread/DVDnav functions. Can you identify the exact build provenance and explain which source/build record applies to this artifact?

For VLCKit 4.0.0-a27 (SPM revision b6c74182c7b73b497b0072ac6730a290508881ec; XCFramework checksum 0b64fb3008c1a4d8d8733d96e3ac726522fc814a4f026a0b1ac94bbd7bb4533d):

4. Which exact VLC commit, patches, configure flags, and static dependencies produced this XCFramework? The published build script clones VLC master and reads TESTEDHASH from the environment, but the resolved value is not present in the tagged source or CI configuration we reviewed.
5. Is x264 actually linked into the XCFramework, or do the x264-related local symbols only represent encoder-option handling? Is there a module/dependency manifest and corresponding source archive for this binary?

For the macOS VLC 3.0.24 arm64 runtime/plugins, is there a reproducible build record and dependency/license manifest for the distributed binaries, including FFmpeg and x264?

We have paused public distribution while we verify the exact binaries, source revisions, and applicable component notices. Any pointers to authoritative build manifests, source archives, or release records would help us complete that review.

Thank you.
```

Las consultas separadas se enviaron el 2026-12-16 a `android@videolan.org` y `ios@videolan.org`, con los asuntos `Build provenance and component manifest for libvlc-all:3.7.8` y `Build provenance and static dependency manifest for VLCKit 4.0.0-a27`, respectivamente. Ambas aparecen en la carpeta de enviados; se omiten los datos de cuenta y los identificadores de mensaje de esta copia pública. Las listas pueden moderar mensajes de personas no suscritas; esperar respuesta o rebote y, si no llega nada en unos días, comprobar la moderación y los requisitos de suscripción antes de reenviar. La respuesta del proveedor y una revisión legal siguen siendo necesarias antes de cambiar el estado de distribución.