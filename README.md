# LeicaDual 15T Pro (`HyperDualCam` v3.0) — Dual-Camera, RAW DNG, 8K/4K120 & Pro Cinema App

> **[English](#english) · [Español](#español)**
>
> **Native Android Camera2 Level 3 + OpenGL ES 2.0 + Multi-Stream MediaCodec/MediaMuxer (Zero AndroidX)**
>
> **Specialized & calibrated for Xiaomi Leica smartphones** (reference flagship: **Xiaomi 15T Pro** · Dimensity 9400+ / MT6991 · HyperOS 3 · Android 16), with **automatic Camera2 hardware adaptation** for other Android 10+ phones (Samsung Galaxy, Google Pixel, OnePlus, Motorola, Vivo, etc.).

---

<a name="english"></a>
## English

### What This Application Does

**LeicaDual 15T Pro** unlocks **simultaneous dual-camera video recording**, **triple-file (`3 VID`) recording**, **high-bitrate Master & WebM VP9 containers**, **true 14-bit `RAW (.dng)` photography**, **up to `8K30` & `4K120` video**, **11 live GPU filters (Leica + Normal)**, **real-time Beauty Mode**, and **Super Moon (`10x–100x`)** inside a 60 fps **Liquid Glass Cinema** interface.

### Core Capabilities (`v3.0.0`)

1. **Simultaneous Dual-Camera & Free-Floating PiP (`Camera2` + `OpenGL ES 2.0`)**
   - **Dual Rear + Front (`B+F`)**: Certified HAL concurrent streaming (`{0, 1}` on Xiaomi 15T Pro) with isolated GLSL texture units (`GL_TEXTURE0` Rear A, `GL_TEXTURE1` Front B).
   - **Dual Rear Lenses (`2×R`)**: Simultaneous dual physical rear lenses (`23mm Main + 114mm 5x Telephoto`) where exposed by the HAL.
   - **100% Free-Floating PiP**: Drag the front camera window freely to **any spot on the screen** during preview, photo, or live recording without affecting any UI controls; single-tap opens quick shape/size/swap tools.
   - **Crisp `0.6x` Ultra-Wide & `1x` PDAF Calibration**: Sub-lens-aware OIS/AF transitions (`OIS=OFF` on non-OIS `0.6x` `ID 3`, clean AF region reset + optical distortion correction & sharpness across `0.6x / 1x / 5x`).

2. **Multi-Format Video Output & Full Resolution/FPS Matrix**
   - **3 Output Formats** (all honoring the selected resolution & FPS):
     - **`MP4 Estándar`**: Universal HEVC H.265 / AVC H.264 + AAC 160 kbps.
     - **`MP4 Master Pro`**: Maximum quality HEVC Intra-rich (`I_FRAME_INTERVAL = 0`) up to **200 Mbps** + AAC **320 kbps** 48 kHz.
     - **`WebM (VP9 + Opus)`**: Native `MUXER_OUTPUT_WEBM` (`.webm`) with VP9 video + Opus 256 kbps audio.
   - **7 Resolution & FPS Presets**: **`720p30` · `1080p30` · `1080p60` · `4K30` · `4K60` · `4K120` · `8K30`** (with smart hardware negotiation & exact `1.00x` real-time A/V sync via `KEY_MAX_B_FRAMES = 0` + dedicated non-blocking drain thread).
   - **Triple-File Dual Saving (`3 VID` · `1 VID` · `2 VID`)**: Save Combined + Rear A + Front B simultaneously into `Movies/HyperDualCam`.

3. **True Hardware `RAW (.dng)` Photos, 11 Filters, Beauty Mode & Super Moon**
   - **`RAW (.dng)` Photography**: Real 12/14-bit Adobe DNG capture (`ImageFormat.RAW_SENSOR` + `DngCreator`) in `DCIM/HyperDualCam` alongside instant EXIF-framed JPEGs on `LEVEL_3` sensors.
   - **11 Live GPU Filters + Beauty Mode**:
     - **Leica Bank (5)**: `Leica Vibrant`, `Leica Authentic`, `Leica Monochrome HC`, `Leica Sepia`, `Leica Blue`.
     - **Normal / Cinema Bank (6)**: `Neutral`, `Vivid Natural`, `Warm Gold`, `Cool Nordic`, `Teal & Orange`, `Cinema Flat Log`.
     - **GPU Beauty Mode**: Edge-preserving YCbCr bilateral skin smoothing (`0–100%` slider + `Front Only` / `All Cameras` target) keeping eyes and hair crisp.
   - **Super Moon Mode (`10x · 30x · 60x · 100x`)**: Auto-selects `ID 5` ultra-zoom, Looney-11 lunar exposure (`ISO 100`, `1/250s`), optical infinity focus (`0.0D`), Pure OIS, lunar reticle, and GPU crater contrast + deep-sky denoise.

4. **Liquid Glass Cinema UI & Visual Quick Gallery**
   - Real 60 fps OpenGL ES 2.0 Liquid Glass blur/refraction on preview only (recorded media stays 100% clean).
   - Elevated Liquid Glass Settings & Gallery sheets float cleanly **above** the shutter bar and zoom dock.
   - **Visual Quick Gallery**: Real LRU-cached thumbnails with format badges (`MP4`, `MASTER`, `WEBM`, `RAW`, `JPG`) and duration, opening the exact file inside the built-in `MediaPreviewActivity`.

### Compatibility & Build

| Device Category | Dual Camera | Triple File / Formats | RAW DNG & Pro Manual | Optics & EXIF Frame |
| :--- | :---: | :---: | :---: | :--- |
| **Xiaomi Leica Flagships** (15T Pro, 15/14/13 Pro/Ultra/T) | Certified HAL `{0,1}` | MP4 / Master / WebM | Full `LEVEL_3` RAW + Manual | Calibrated Xiaomi Leica optics & `15T`/`PRO` badge |
| **Other Android 10+ Phones** (Samsung, Pixel, OnePlus, Motorola, etc.) | Auto-negotiated (`concurrentCameraIds`) | Supported (auto-fallback) | Auto-detected via Camera2 | Dynamically adapted zoom presets, real f-stop & brand EXIF frame |

- **Download APK**: [**GitHub Releases**](https://github.com/zhankyou/LeicaDual-Xiaomi15TPro/releases)
- **Build from Source** (JDK 17 + Android SDK 35):
  ```bash
  ./gradlew clean testReleaseUnitTest assembleRelease
  ```

---

<a name="español"></a>
## Español

### ¿Qué Hace Esta Aplicación?

**LeicaDual 15T Pro** es una cámara profesional nativa Android que desbloquea **grabación dual simultánea**, **guardado triple (`3 VID`)**, **formatos de alta calidad (`MP4 Master` hasta 200 Mbps y `WebM VP9 + Opus`)**, **fotos `RAW (.dng)` reales**, **video hasta `8K30` y `4K120`**, **11 filtros en tiempo real (Leica + Normales)**, **Modo Belleza en GPU** y **Súper Luna (`10x–100x`)** dentro de una interfaz **Liquid Glass Cinema** a 60 fps.

Está **especializada y calibrada para celulares Xiaomi con Leica** (referencia: **Xiaomi 15T Pro** · MT6991 · HyperOS 3 · Android 16) y **se adapta automáticamente a otros smartphones Android 10+** leyendo sus características Camera2 reales.

### Funciones Principales (`v3.0.0`)

1. **Grabación Dual Simultánea y PiP Frontal 100% Libre**
   - **Dual Trasera + Frontal (`B+F`)** sobre el par concurrente certificado del HAL (`{0, 1}` en Xiaomi 15T Pro) con texturas GLSL aisladas (`GL_TEXTURE0` / `GL_TEXTURE1`) y **Dual 2 Lentes Traseros (`2×R`)**.
   - **PiP completamente libre**: mueve la cámara frontal a **cualquier lugar de la pantalla** mientras grabas o tomas fotos sin bloquear ni afectar ningún botón de la interfaz.
   - **Enfoque nítido en `0.6x` y `1x`**: gestión inteligente del sub-lente físico activo (`OIS=OFF` en `0.6x` `ID 3`, reseteo limpio de regiones AF, corrección de distorsión óptica y convergencia PDAF automática).

2. **Formatos de Video y Resoluciones Aplicadas a Cada Formato**
   - **3 Formatos de Salida** (todos aplican la resolución y FPS elegidos):
     - **`MP4 Estándar`**: HEVC H.265 / AVC H.264 universal + AAC 160 kbps.
     - **`MP4 Master Pro`**: Máxima calidad HEVC Intra-rich (`I_FRAME_INTERVAL = 0`) hasta **200 Mbps** + audio AAC **320 kbps** 48 kHz.
     - **`WebM (VP9 + Opus)`**: Contenedor `.webm` nativo con video VP9 y audio Opus 256 kbps.
   - **7 Resoluciones / FPS**: **`720p30` · `1080p30` · `1080p60` · `4K30` · `4K60` · `4K120` · `8K30`**, siempre a velocidad exacta **`1.00x`** (`KEY_MAX_B_FRAMES = 0`, hilo dedicado de drenado y reloj A/V en base `0`).
   - **Guardado Triple (`3 VID` · `1 VID` · `2 VID`)**: guarda Combinado + Trasera A + Frontal B a la vez en `Películas/HyperDualCam`.

3. **Fotos `RAW (.dng)`, 11 Filtros, Modo Belleza y Súper Luna**
   - **Fotos `RAW (.dng)` reales** (`ImageFormat.RAW_SENSOR` + `DngCreator`) en `DCIM/HyperDualCam` junto con el JPEG con marco EXIF opcional.
   - **11 Filtros en vivo + Modo Belleza**:
     - **Banco Leica (5)**: `Leica Vibrant`, `Leica Authentic`, `Leica Monochrome HC`, `Leica Sepia`, `Leica Blue`.
     - **Banco Normal / Cine (6)**: `Neutro`, `Vívido Natural`, `Dorado Cálido`, `Frío Cristal`, `Teal & Orange`, `Cinema Flat Log`.
     - **Modo Belleza en GPU**: suavizado bilateral selectivo de piel (`0–100%`, `Solo Frontal` o `Ambas Cámaras`) preservando nitidez en ojos y cabello.
   - **Modo Súper Luna (`10x · 30x · 60x · 100x`)**: activa `ID 5` (100x), exposición lunar Looney-11 (`ISO 100`, `1/250s`), enfoque al infinito (`0.0D`), OIS puro, mira lunar y realce de cráteres con cielo negro limpio.

4. **Galería Rápida Visual y Menús Liquid Glass Elevados**
   - La galería muestra **miniaturas reales** de cada video y foto con etiqueta (`MP4`, `MASTER`, `WEBM`, `RAW`, `JPG`) y duración, y abre exactamente el archivo seleccionado en el visor nativo `MediaPreviewActivity`.
   - Los paneles de Ajustes y Galería flotan **por encima** del obturador y controles inferiores.

### Instalación y Compilación
1. Descarga el APK firmado desde [**GitHub Releases**](https://github.com/zhankyou/LeicaDual-Xiaomi15TPro/releases) (se instala directo encima de versiones anteriores sin desinstalar).
2. Concede permisos de **Cámara** y **Micrófono**.
3. Compilación local:
   ```bash
   ./gradlew clean testReleaseUnitTest assembleRelease
   ```
