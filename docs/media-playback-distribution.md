# Integración y distribución de reproducción multimedia

Este documento registra las versiones, plataformas, arquitecturas y avisos que usa la reproducción integrada de audio y vídeo. Es un inventario técnico, no una opinión legal ni una aprobación para distribuir los paquetes.

## Matriz de plataformas

| Host | Dependencia multimedia | Plataforma y arquitectura de Onyx | Evidencia y aviso empaquetado |
|---|---|---|---|
| Android | `org.videolan.android:libvlc-all:3.7.8` | `minSdk 26`; solo `arm64-v8a` (`androidApp/module.yaml`) | El POM declara LGPL-2.1, pero el `libvlc.so` del AAR exporta funciones DVDread/DVDnav. El commit upstream contemporáneo al artefacto usa `g` (GPLv3) y habilita DVDread; Maven no registra el commit de build. AAR SHA-1 `fc6f64f07720ed2fe3d69e955ad20afe81c85e0b`; no contiene archivos de licencia/aviso en el ZIP. No distribuir hasta aclarar la discrepancia. |
| Desktop | LibVLC 3.0.24 desde VLC.app, con los diez plugins enumerados en `desktopApp/native/macos/licenses/THIRD_PARTY_NOTICES.md` | macOS arm64 solamente; `tools/build-desktop-macos-media.sh` rechaza otros hosts o arquitecturas. Windows y Linux no tienen este runtime. | `tools/package-desktop-macos.sh` incluye el runtime y copia aviso y licencia LGPL en `libvlc/licenses/`. `otool -L` no identifica FFmpeg dinámico; `strings` encuentra cadenas x264 en `libavcodec_plugin.dylib`. La configuración estática exacta no está disponible. |
| iOS | VLCKit SPM `4.0.0-a27`; revisión `b6c74182c7b73b497b0072ac6730a290508881ec`; checksum del XCFramework `0b64fb3008c1a4d8d8733d96e3ac726522fc814a4f026a0b1ac94bbd7bb4533d` | Onyx requiere iOS 18. El paquete upstream declara mínimo iOS 15; ofrece dispositivo arm64 y simulador arm64/x86_64. El proyecto excluye x86_64 para simulador. | La documentación upstream indica LGPL-2.1 o posterior. El script construye bibliotecas VLC estáticas, clona `master` y toma `TESTEDHASH` del entorno; no se encontró ese valor en la configuración versionada. El binario tiene símbolos locales de opciones x264, pero no un inventario de componentes. |

## Estado de la revisión de dependencias

- Android: el commit upstream de `libvlcjni` `0c32e70aff29b01a67f5c734f9f7fd72070bbe7b` (contemporáneo al artefacto 3.7.8) fija VLC `84177b2273abc5c4300234e6e18b55a4d2dd5a03`. Su `compile-libvlc.sh` usa `AVLC_CONTRIB_LICENSE=g` por defecto; esa rama añade `--enable-dvdread`. La regla VLC fijada exige GPL para libdvdread y `dvdread.c` declara que el módulo normalmente queda bajo GPL por esa dependencia. El AAR verificado no contiene avisos/licencias y su `libvlc.so` exporta funciones DVDread/DVDnav. El POM no registra el commit exacto del artefacto y declara LGPL-2.1; la relación binario-fuente requiere confirmación escrita de VideoLAN y revisión legal, no una conclusión legal de esta auditoría.
- iOS: el pin de Swift Package Manager identifica el XCFramework `VLCKit-4.0-20261203-1741.zip` por checksum, no la revisión VLC que produjo sus bibliotecas estáticas. `compileAndBuildVLCKit.sh` clona VLC `master` y usa `TESTEDHASH` del entorno; no se encontró un valor versionado en ese script ni en la CI del tag. `llvm-nm` encuentra símbolos locales `GetVencX264Option` y `video_x264_preset_*`; esto indica código relacionado con las opciones del encoder x264, pero no demuestra que la biblioteca x264 esté enlazada. No hay un inventario oficial ni una relación reproducible fuente-binario.
- macOS: `otool -L` de los plugins `libavcodec_plugin.dylib` y `libswscale_plugin.dylib` no muestra bibliotecas FFmpeg dinámicas. `strings` encuentra cadenas x264 en el plugin avcodec; las reglas upstream de VLC 3.0.24 solo construyen x264 bajo GPL y marcan el paquete con `REQUIRE_GPL`. No se obtuvo la configuración ni el inventario de dependencias estáticas de los binarios exactos de VLC.app.
- FFmpeg indica que se debe distribuir la fuente exacta y explicar cómo se compiló, además de revisar las bibliotecas externas: <https://ffmpeg.org/legal.html>. No se verificaron la configuración, los parches ni la procedencia exactos de FFmpeg dentro de los binarios desktop y móviles.
- No se declara que los paquetes cumplan todas las obligaciones de redistribución. Mantener bloqueada la distribución pública hasta resolver la discrepancia Android y obtener inventarios/configuraciones verificables para los tres hosts. La aprobación legal queda fuera de esta revisión técnica.

## Fuentes

- Android POM: <https://repo.maven.apache.org/maven2/org/videolan/android/libvlc-all/3.7.8/libvlc-all-3.7.8.pom>
- Android source repository: <https://code.videolan.org/videolan/libvlcjni>
- Android LibVLC build and VLC source pin: <https://code.videolan.org/videolan/libvlcjni/-/blob/0c32e70aff29b01a67f5c734f9f7fd72070bbe7b/buildsystem/compile-libvlc.sh> · <https://code.videolan.org/videolan/libvlcjni/-/blob/0c32e70aff29b01a67f5c734f9f7fd72070bbe7b/buildsystem/get-vlc.sh>
- VLC DVDread source and GPL rule: <https://code.videolan.org/videolan/vlc/-/blob/84177b2273abc5c4300234e6e18b55a4d2dd5a03/modules/access/dvdread.c> · <https://code.videolan.org/videolan/vlc/-/blob/84177b2273abc5c4300234e6e18b55a4d2dd5a03/contrib/src/dvdread/rules.mak>
- VLCKit tag: <https://code.videolan.org/videolan/VLCKit/-/tree/4.0.0-a27>
- VLCKit build script: <https://code.videolan.org/videolan/VLCKit/-/blob/4.0.0-a27/compileAndBuildVLCKit.sh>
- VLC 3.0.24 source: <https://github.com/videolan/vlc/tree/3.0.24>
- FFmpeg legal and build checklist: <https://ffmpeg.org/legal.html>
- VideoLAN contact rules: <https://www.videolan.org/contact.html>
- VideoLAN developer mailing lists: <https://www.videolan.org/developers/lists.html>
- El borrador combinado de `docs/videolan-provenance-request.md` no se envió; las consultas técnicas separadas para Android e iOS se enviaron el 2026-12-16 y aparecen en la carpeta de enviados. Se omiten los datos de cuenta y los identificadores de mensaje de esta copia pública. Esperar respuesta o rebote y comprobar moderación/suscripción antes de reenviar.

## Evidencia funcional registrada

- Android: RPI-001 validó reproducción de WAV y frames MP4 en emulador; `libvlc-all` está limitado a `arm64-v8a` por la configuración del módulo.
- Desktop macOS: RPI-002 validó audio y frames SMPTE 1280×720 mediante el bridge JNI y los callbacks de vídeo; el smoke no demuestra conformidad de licencias.
- iOS: RPI-003 validó audio WAV, vídeo H.264 y liberación del reproductor en simulador; las pruebas XCTest pasaron. No hubo validación en dispositivo físico.

## Verificación de empaquetado (2026-12-15)

- Android: `./kotlin build -m androidApp` pasó y `./kotlin run -m androidApp -d emulator-5554` inició la app. El APK debug extraído del emulador (83.089.208 bytes, SHA-256 `e43a922638511a2a953fbed082745b29adf885830687446b2d11be3a1fae10f7`) contiene el aviso y el texto LGPL byte por byte iguales a `androidApp/assets/licenses/`. No se construyó ni validó un AAB release.
- iOS: `xcodebuild test -project iosApp/module.xcodeproj -scheme app -destination 'platform=iOS Simulator,id=09F35392-4BF2-4166-8564-BCF0A5FD8E69' CODE_SIGNING_ALLOWED=NO` pasó 50/50 XCTest. `ThirdPartyNotices.md` y `COPYING.LGPL-2.1.txt` del bundle `onyx.app` coinciden byte por byte con `iosApp/src/`.
- Desktop macOS: `./kotlin test -m desktopApp` pasó 19/19. `bash tools/package-desktop-macos.sh` generó `build/desktop-macos/package/Onyx.app`; el aviso y la LGPL del runtime coinciden byte por byte con `desktopApp/native/macos/licenses/`.