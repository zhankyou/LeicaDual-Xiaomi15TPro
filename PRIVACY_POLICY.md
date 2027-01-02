# Política de Privacidad / Privacy Policy — DualLens Pro

**Última actualización / Last Updated:** 2027-01-02  
**Aplicación / Application:** DualLens Pro (`com.duallens.pro`)  
**Creadores / Creators:** Pecorine & [zhankyou](https://github.com/zhankyou) *(Software Libre y Gratuito / 100% Free & Open-Source)*

---

## Español

### 1. Principio Fundamental: 100% Procesamiento Local en tu Dispositivo
**DualLens Pro** está diseñada bajo un principio estricto de **privacidad por diseño**. Todo el procesamiento de video dual, vista previa OpenGL ES, filtros de color, modo belleza, aislamiento de voz por DSP y captura de fotos (`JPG` y `RAW .dng`) se realiza **exclusivamente dentro de tu dispositivo**.

* **No recopilamos** datos personales, ubicación GPS, contactos, identificadores publicitarios ni telemetría.
* **No enviamos ni subimos** fotos, videos, audio ni diagnósticos a ningún servidor externo.
* **No contiene SDKs de rastreo, analítica ni publicidad de terceros** (cero dependencias externas, ni siquiera permiso de `INTERNET` en la versión libre oficial).

### 2. Permisos Solicitados y su Uso Exclusivo
| Permiso | Propósito exclusivo | Almacenamiento / Transmisión |
| :--- | :--- | :--- |
| `android.permission.CAMERA` | Mostrar la vista previa en vivo, controlar enfoque/exposición/zoom, operar doble cámara concurrente y capturar fotos/videos. | Solo en memoria temporal de GPU/Camera2 y archivos guardados por el usuario en `DCIM/HyperDualCam` y `Movies/HyperDualCam`. |
| `android.permission.RECORD_AUDIO` | Capturar audio para grabaciones de video, operar el vúmetro opcional y aplicar reducción de ruido / aislamiento de voz local. | Se codifica localmente (AAC/Opus) dentro del archivo de video que el usuario graba. Nunca se graba en segundo plano ni se transmite. |
| `android.permission.VIBRATE` | Respuesta háptica suave al tocar el obturador, los pasos de zoom y controles Pro. | Ningún dato recopilado. |

### 3. Almacenamiento, Control y Eliminación de tus Archivos
* Todas tus fotos y videos se guardan mediante **Android Scoped Storage (`MediaStore`)** en carpetas visibles para ti (`DCIM/HyperDualCam` y `Movies/HyperDualCam`).
* Tienes control total en todo momento: puedes **previsualizar, compartir o eliminar permanentemente** cualquier foto o video directamente desde la Galería interna o el visor integrado de la aplicación (utilizando las APIs oficiales de `MediaStore`, incluyendo la confirmación de seguridad del sistema en Android 11+).
* Los archivos temporales de grabación (`cacheDir/recordings`) se borran automáticamente al finalizar cada grabación.

### 4. Privacidad de Menores
La aplicación no recopila información de ninguna persona, incluidos menores de 13 años (o edad equivalente según jurisdicción).

### 5. Cambios y Contacto
Cualquier actualización de esta política se publicará en el repositorio oficial:  
**https://github.com/zhankyou/LeicaDual-Xiaomi15TPro**

---

## English

### 1. Core Principle: 100% On-Device Local Processing
**DualLens Pro** is built with strict **privacy by design**. All dual-camera rendering, OpenGL ES shaders, filters, beauty smoothing, real-time voice isolation DSP, and still captures (`JPG` & `RAW .dng`) run **100% locally on your device**.

* **Zero personal data collection:** We do not collect personal information, GPS location, contacts, analytics, crash telemetry, or advertising IDs.
* **Zero cloud uploads:** No photos, videos, audio streams, or hardware diagnostics ever leave your phone.
* **Zero third-party tracking SDKs:** Built strictly on the native Android SDK without `INTERNET` permission in the official free edition.

### 2. Permissions & Purpose
* **`CAMERA`**: Live camera viewfinder, dual concurrent streaming, manual optics controls, and photo/video capture.
* **`RECORD_AUDIO`**: Audio track encoding for video recordings, optional live VU meter, and local external noise reduction / main voice isolation. Never records in the background.
* **`VIBRATE`**: Subtle haptic feedback for shutter, zoom detents, and Pro dials.

### 3. Media Storage & Deletion Rights
* Captured media is stored via **Android Scoped Storage (`MediaStore`)** in `DCIM/HyperDualCam` and `Movies/HyperDualCam`.
* You can **preview, share, or permanently delete** any file directly inside the app's Visual Gallery or Media Preview screen (using official `ContentResolver` / Android 11+ `MediaStore.createDeleteRequest` system confirmation).
* Temporary recording cache files are removed immediately after publishing to MediaStore.

### 4. Contact & Repository
Official source repository and issue tracker: **https://github.com/zhankyou/LeicaDual-Xiaomi15TPro**
