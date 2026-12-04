# QR Stream (`qr-video-streaming`)

Aplicación Android para transmitir vídeo en tiempo real entre dos teléfonos móviles **sin conexión de red**, utilizando únicamente la pantalla del emisor y la cámara del receptor mediante códigos QR dinámicos.

## Arquitectura

- **`MainActivity`**: selección de rol (**Emisor** o **Receptor**) y gestión del permiso de cámara (`CAMERA`).
- **`EmitterActivity`**: captura con CameraX (`RGBA_8888`), recorte cuadrado y reducción progresiva, compresión **WebP** o **JPEG** con control de caudal CBR (búsqueda binaria de calidad máxima que cabe en la versión QR configurada) y renderizado de QR con **ZXing** (corrección de errores nivel `L`).
- **`ReceiverActivity`**: captura de análisis con CameraX (`1600×1200`), detección de códigos QR con **ML Kit Barcode Scanning**, verificación de integridad y orden de tramas, decodificación de imagen y estadísticas en tiempo real (FPS suavizados, porcentaje de recepción y tramas perdidas).
- **`QrFrameCodec`**: protocolo de trama `QV1:<id>:<payload Base45>:<CRC32>` basado en el modo alfanumérico QR (**Base45**, RFC 9285) con identificador secuencial y suma de comprobación `CRC32`.

## Requisitos

- **Ejecución**: dos dispositivos **Android 7.0 (API 24)** o superior con cámara trasera.
- **Compilación**: Android SDK (`compileSdk 37`) y Gradle Wrapper incluido (`Gradle 9.6.0`).

## Instalación rápida (APK)

1. Descarga `app-debug.apk` desde la sección **Releases** del repositorio en GitHub:
   <https://github.com/jorgeeprado/qr-video-streaming/releases>
2. Copia e instala el APK en ambos dispositivos (habilitando la instalación desde orígenes desconocidos si Android lo solicita).
3. Concede el permiso de cámara al abrir el modo **Emisor** o **Receptor**.

## Compilación y pruebas

```bash
git clone https://github.com/jorgeeprado/qr-video-streaming.git
cd qr-video-streaming
./gradlew test
./gradlew assembleDebug
```

En Windows también puedes ejecutar `.\gradlew.bat test` y `.\gradlew.bat assembleDebug`.

- Las pruebas unitarias (`QrFrameCodecTest`) verifican la codificación/decodificación Base45 (vectores RFC 9285), cálculo de capacidad y validación/rechazo de tramas corruptas o inválidas.
- El APK generado se guarda en `app/build/outputs/apk/debug/app-debug.apk`.

## Trabajo teórico

La memoria, el código fuente LaTeX y la presentación del trabajo teórico sobre **H.264 / MPEG-4 AVC** (Grupo 08) se encuentran en [`trabajo-teorico/`](trabajo-teorico/).
