# LeicaDual 15T Pro (`HyperDualCam`) — Dual-Camera & Pro Cinema App

> **[English](#english) · [Español](#español)**
>
> **Native Android Camera2 Level 3 + OpenGL ES 2.0 + Multi-Stream MediaCodec/MediaMuxer (Zero AndroidX)**
>
> **Specialized & calibrated for Xiaomi Leica smartphones** (reference device: **Xiaomi 15T Pro** · Dimensity 9400+ / MT6991 · HyperOS 3 · Android 16), with **automatic Camera2 hardware adaptation** so it also works on other Android 10+ devices (Samsung Galaxy, Google Pixel, OnePlus, Motorola, Vivo, etc.).

---

<a name="english"></a>
## English

### What This Application Does

**LeicaDual 15T Pro** unlocks **simultaneous dual-camera video recording**, **simultaneous triple-file (`3 MP4`) output**, and **professional manual camera controls** inside a real-time **Liquid Glass Cinema** interface — bringing full multi-camera cinema recording to Xiaomi Leica phones (where the stock HyperOS camera omits Dual Video on models like the Xiaomi 15T Pro) while adapting automatically to other Android 10+ Camera2 smartphones.

### Core Capabilities

1. **Simultaneous Dual-Camera Recording (`Camera2` + `EGL14` / `OpenGL ES 2.0`)**
   - **Dual Rear + Front (`B+F`)**: Streams the logical rear camera and front selfie camera simultaneously using official HAL concurrent pairs (`CameraManager.concurrentCameraIds` + `isConcurrentSessionConfigurationSupported`, e.g., `{0, 1}` on Xiaomi 15T Pro).
   - **Dual Rear Lenses (`2×R`)**: Opens two physical rear lenses simultaneously (e.g., `23mm Main + 114mm 5x Telephoto` on Xiaomi 15T Pro) when the device HAL exposes physical sub-camera streams.
   - **Single Pro Max-Zoom (`PRO`) & Front Pro (`SELF`)**: Automatically selects the highest-zoom logical multi-camera (e.g., `ID 5` `0.6x–100.0x` on Xiaomi 15T Pro) with up to `4K 60fps` and `HLG10` 10-bit HDR where supported.
   - **Live Composition Layouts**: Draggable **Magnetic 4-Corner PiP** (`Rounded`, `Circle`, `Leica Frame` + single-tap contextual toolbar), **Split 50/50 Vertical**, **Split 50/50 Horizontal**, and live `A ↔ B` camera swap without interrupting recording.

2. **Triple-MP4 Simultaneous Recording (`3 MP4` · `1 MP4` · `2 MP4`)**
   - **`3 MP4` (Default)**: Saves **three synchronized MP4 files at the same time** in `Movies/HyperDualCam` with 48 kHz AAC audio and strict 0-based `1.00x` real-time A/V timestamps (`KEY_MAX_B_FRAMES = 0` + dedicated non-blocking video drain thread):
     - `HDC_<Device>_Combinado_*.mp4` — Composed PiP / Split video
     - `HDC_<Device>_TraseraA_*.mp4` — Clean Rear Camera A feed (isolated `GL_TEXTURE0`)
     - `HDC_<Device>_FrontalB_*.mp4` — Clean Front / Secondary Camera B feed (isolated `GL_TEXTURE1`)
   - **`1 MP4`**: Combined video only, ready to share.
   - **`2 MP4`**: Individual Camera A + Camera B files only, ready for multi-cam editing in DaVinci Resolve, Premiere Pro, or CapCut.

3. **Liquid Glass Cinema UI (60 fps GPU Shader) & Built-in Media Viewer**
   - **Real-time OpenGL ES 2.0 Liquid Glass**: 3-pass separable 9-tap Gaussian blur + 1.75x chroma saturation + optical edge bevel refraction + specular white rim rendered **only on the live preview** (recorded MP4s and JPEGs stay 100% clean).
   - **Uncluttered Viewfinder**: Pro monitors (3×3 Grid, Gyro Horizon, Luma Histogram, Audio dBFS VU Meter, 95% IRE Zebras, Red Focus Peaking) are OFF by default and consolidated neatly when enabled. Elevated Liquid Glass Settings & Gallery sheets float cleanly **above** the shutter bar and zoom dock.
   - **Built-in Exact Media Previewer**: Selecting any saved video or photo in the Quick Gallery opens the exact `MediaStore` URI directly inside the app (`VideoView` + duration/resolution readout + Share + External Player), avoiding OEM gallery URI routing bugs.

4. **Xiaomi Leica Specialization + Universal Android Compatibility**
   - **Xiaomi Leica Calibration**: Tuned for **Xiaomi 15T Pro** (`2506BPN68G` / `MT6991` / HyperOS 3) with calibrated `0.6x (15mm f/2.2)`, `1x (23mm f/1.62)`, `2x (46mm)`, `5x (115mm f/3.0)` optics, **Master-Lens** focal presets (`35mm / 50mm / 90mm / 115mm`), PDAF continuous autofocus + clean OIS/EIS handling, live GLSL Leica-inspired profiles (`Leica Vibrant`, `Leica Authentic`, `Leica Monochrome HC`, `Cinema Flat Log`), and Leica-style EXIF photo frames.
   - **Automatic Adaptation for Other Android Phones (Android 10+ / API 29+)**: Automatically reads `CameraCharacteristics` (`CONTROL_ZOOM_RATIO_RANGE`, `LENS_INFO_AVAILABLE_APERTURES`, `SENSOR_INFO_PHYSICAL_SIZE`, `concurrentCameraIds`, `Build.MANUFACTURER` / `Build.MODEL`) to adapt optical zoom presets, real f-stop readouts, concurrent stream sizes, filenames, and Cinema EXIF photo frame branding to any compatible Android device.

### Device Compatibility Overview

| Device Category | Dual Camera (`B+F`) | Triple `3 MP4` | Pro Manual (`Level 3`) | Optical Presets & EXIF Frame |
| :--- | :---: | :---: | :---: | :--- |
| **Xiaomi Leica Flagships** (15T Pro, 15/14/13 Pro/Ultra/T) | Certified HAL `{0,1}` | Full (`1080p30`) | Full ISO / Shutter / MF / HLG10 | Calibrated Xiaomi Leica optics & badge |
| **Other Xiaomi / Redmi / POCO** (HyperOS / MIUI) | Auto-negotiated | Supported (auto-fallback) | Hardware-dependent | Auto-detected focal lengths & model badge |
| **Other Android 10+ Phones** (Samsung, Pixel, OnePlus, Motorola, etc.) | Auto-negotiated (`concurrentCameraIds`) | Supported (auto-fallback if encoder instances limited) | Auto-detected via Camera2 | Dynamically adapted zoom presets, real aperture & brand EXIF frame |

> **Technical Note**: Proprietary OEM-signed algorithms restricted to system camera packages (such as `com.android.camera` internal LUTs or private 8K modes) cannot be accessed by third-party apps under Android security rules. This app maximizes 100% of open **Android Camera2 Level 3**, `DynamicRangeProfiles.HLG10`, hardware `OIS`/`EIS`, and custom **OpenGL ES 2.0** color shaders.

### Installation & Build from Source

- **Download APK**: Grab the latest signed APK from [**GitHub Releases**](https://github.com/zhankyou/LeicaDual-Xiaomi15TPro/releases).
- **Permissions**: Grant **Camera** and **Microphone** permissions on launch. Videos save to `Movies/HyperDualCam` and photos to `DCIM/HyperDualCam`.
- **Build locally** (JDK 17 + Android SDK 35):
  ```bash
  ./gradlew clean testReleaseUnitTest assembleRelease
  ```

---

<a name="español"></a>
## Español

### ¿Qué Hace Esta Aplicación?

**LeicaDual 15T Pro** desbloquea la **grabación de video dual simultánea**, el **guardado triple simultáneo (`3 MP4`)** y **controles manuales de cine (`Camera2 Level 3`)** bajo una interfaz **Liquid Glass Cinema** en tiempo real. Está **especializada y calibrada para celulares Xiaomi con óptica Leica** (dispositivo de referencia: **Xiaomi 15T Pro** · Dimensity 9400+ / MT6991 · HyperOS 3 · Android 16), pero **se adapta automáticamente a otros smartphones Android 10+** (Samsung Galaxy, Google Pixel, OnePlus, Motorola, Vivo, etc.) leyendo sus sensores reales por Camera2.

### Funciones Principales

1. **Grabación Dual Simultánea (`Camera2` + `EGL14` / `OpenGL ES 2.0`)**
   - **Dual Trasera + Frontal (`B+F`)**: Abre ambas cámaras en paralelo negociando los pares concurrentes certificados del HAL (`concurrentCameraIds` + `isConcurrentSessionConfigurationSupported`, ej. `{0, 1}` en Xiaomi 15T Pro).
   - **Dual 2 Lentes Traseros (`2×R`)**: Graba con dos ópticas traseras físicas a la vez (ej. `23mm Principal + 114mm Telefoto 5x` en Xiaomi 15T Pro) cuando el HAL expone sub-lentes físicos.
   - **Pro Única Máximo Zoom (`PRO`) y Frontal Pro (`SELF`)**: Selecciona automáticamente la cámara lógica de mayor alcance (ej. `ID 5` `0.6x–100.0x` en Xiaomi 15T Pro) con hasta `4K 60fps` y `HLG10` 10-bit HDR.
   - **Diseños en Vivo**: Ventana **PiP magnética** acoplable a las 4 esquinas (`Curvo`, `Círculo`, `Marco` + barra contextual al tocarla), **Split 50/50 Vertical**, **Split 50/50 Lado a Lado** e intercambio en vivo `A ↔ B` sin cortar el video.

2. **Grabación Triple Simultánea (`3 MP4` · `1 MP4` · `2 MP4`)**
   - **`3 MP4` (Por defecto)**: Guarda **los 3 videos al mismo tiempo** en `Películas/HyperDualCam` con audio AAC 48 kHz sincronizado y velocidad real exacta **`1.00x`** (`KEY_MAX_B_FRAMES = 0`, hilo dedicado de drenado de video y reloj compartido en base `0`):
     - `HDC_<Modelo>_Combinado_*.mp4` — Video compuesto PiP / Split
     - `HDC_<Modelo>_TraseraA_*.mp4` — Cámara Trasera A limpia (aislada en `GL_TEXTURE0`)
     - `HDC_<Modelo>_FrontalB_*.mp4` — Cámara Frontal / 2ª cámara B limpia (aislada en `GL_TEXTURE1`)
   - **`1 MP4`**: Solo el video combinado, listo para compartir.
   - **`2 MP4`**: Solo los dos archivos individuales (`Trasera A` + `Frontal B`) para edición multicámara en DaVinci Resolve, Premiere o CapCut.

3. **Interfaz Liquid Glass Cinema (60 fps GPU) + Visor Interno Exacto**
   - **Shader real Liquid Glass en `OpenGL ES 2.0`**: Desenfoque gaussiano separable de 3 pasadas + saturación `1.75x` + refracción óptica de bisel y borde especular blanco aplicado **solo a la vista previa** (los MP4 y fotos se guardan 100% limpios).
   - **Visor despejado y menús elevados**: Monitores de cine (Tercios, Horizonte, Histograma, Vúmetro dBFS, Cebras 95%, Focus Peaking) desactivados por defecto; los menús deslizables de Ajustes y Galería flotan **por encima** del obturador, regla de zoom y botón `3 MP4` sin taparlos.
   - **Visor nativo integrado (`MediaPreviewActivity`)**: Al tocar cualquier video o foto en la galería rápida de la app, se abre exactamente el archivo seleccionado por su URI real (con reproductor, duración, resolución, botón Compartir y opción de Reproductor Externo), evitando el desvío de la galería de HyperOS.

4. **Especialización Xiaomi Leica + Adaptación Universal Android**
   - **Calibración Xiaomi Leica**: Optimizada para **Xiaomi 15T Pro** (`2506BPN68G` / `MT6991`) con saltos `0.6x (15mm f/2.2)`, `1x (23mm f/1.62)`, `2x (46mm)`, `5x (115mm f/3.0)`, sistema **Master-Lens** (`35/50/90/115mm`), autoenfoque PDAF reparado sin conflicto OIS/EIS, perfiles de color GLSL estilo Leica (`Leica Vibrant`, `Leica Authentic`, `Leica Monochrome HC`, `Cinema Flat Log`) y marco fotográfico EXIF.
   - **Adaptación automática en otros celulares Android 10+**: Lee automáticamente las capacidades reales (`CONTROL_ZOOM_RATIO_RANGE`, `LENS_INFO_AVAILABLE_APERTURES`, `SENSOR_INFO_PHYSICAL_SIZE`, `concurrentCameraIds`, marca y modelo) para ajustar los saltos de zoom, aperturas reales, prefijos de archivo y el marco EXIF al teléfono donde se ejecute.

### Instalación y Compilación

1. Descarga el APK firmado más reciente desde [**GitHub Releases**](https://github.com/zhankyou/LeicaDual-Xiaomi15TPro/releases).
2. Instálalo en tu celular (si ya tenías una versión anterior de esta app, puedes actualizar directamente encima sin desinstalar).
3. Concede permisos de **Cámara** y **Micrófono**. Los videos se guardan en `Películas/HyperDualCam` y las fotos en `DCIM/HyperDualCam`.
4. Para compilar desde código fuente (JDK 17 + Android SDK 35):
   ```bash
   ./gradlew clean testReleaseUnitTest assembleRelease
   ```
