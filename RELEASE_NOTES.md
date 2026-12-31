# LeicaDual 15T Pro v3.1.0 — Universal Android Compatibility, Vertical Front Lock (Horizontal Left/Right) & Native HD JPEG

> **English & Español · Free & Open-Source Software created by [zhankyou](https://github.com/zhankyou) & Pecorine**

---

### English — What's New in `v3.1.0`
- **Vertical Front Camera Lock When Phone Is Held Horizontally (Left or Right)**:
  - Holding the phone horizontally to the **left** or **right** keeps the **Front Camera PiP** visually vertical (`1:1.38` portrait) inside the live preview and Combined landscape video, while the standalone **`Frontal B` (`9:16`)** and **`Pro Única: Frontal`** videos & photos always record upright in vertical `9:16` via OpenGL ES counter-rotation (`90° CCW` / `90° CW`) with distortion-free center-crop and gravity hysteresis.
- **Universal Compatibility Upgrades for Non-Xiaomi / Non-Leica Android 10–16 Devices** (Samsung Galaxy, Google Pixel, OnePlus, Motorola, Vivo, Sony, Honor, etc.):
  1. **Fixed Silent Recordings on Non-Xiaomi HALs**: Cleanly stops and releases the VU meter `AudioRecord` before starting video capture (with automatic `CAMCORDER → MIC` fallback), preventing dual-`AudioRecord` conflicts on Samsung, Motorola, and Android 10–12 devices.
  2. **Android 10 (API 29) Zoom Support**: Added `SCALER_CROP_REGION` zoom fallback for API 29 devices where `CONTROL_ZOOM_RATIO` (API 30+) is unavailable.
  3. **True `CameraConstrainedHighSpeedCaptureSession` for `4K120` / `120fps`**: Automatically negotiates `SESSION_HIGH_SPEED` + `setRepeatingBurst` on Snapdragon, Exynos, and Tensor HALs with safe fallback to `SESSION_REGULAR`.
  4. **Clean Fallback on Non-Concurrent Devices**: Detects HAL camera eviction (`onDisconnected`) and non-concurrent chipsets, transitioning cleanly to `Pro Única` rear mode without black screens.
  5. **Hardware-Aware Pro UI & Real Secondary Zoom Bounds**: Automatically flags unsupported `RAW DNG`, `HLG 10-bit`, `ISO/Shutter` manual sensor controls, and fixed-focus lenses (`FIJO` / `N/A`), and uses real `descriptorB.minZoom..maxZoom` for Camera B.
  6. **Dynamic Multi-Lens Sub-Sensor Thresholds**: Replaces fixed `5x` thresholds with dynamic focal-ratio detection supporting `0.5x/0.6x` Ultra-Wide and `2x / 3x / 5x / 10x` telephotos across all OEMs, plus dynamic Master Lens focal ratios.
  7. **Native Sensor-Resolution HD JPEG Capture & Fixed 8K Landscape Fallback**: Uses Camera2 `ImageReader(JPEG)` (up to ~12–16 MP) in clean single-camera Neutral mode, rotates horizontal GL snapshots upright before stamping the EXIF frame, and synchronizes 90° GL buffer rotation when 8K falls back to `7680×4320`.
- **Multi-Layer Open-Source Authorship & Free-Software Provenance Seal**:
  - Embedded verifiable non-intrusive attribution to **Pecorine & [zhankyou](https://github.com/zhankyou)** (100% free & open-source / Not For Sale) across distributed bytecode shards (SHA-256 verified), `AndroidManifest`, `resources.arsc`, `META-INF`, `assets`, `BuildConfig`, and the RSA-4096 X.509 APK signing certificate.

---

### Español — Novedades en `v3.1.0`
- **Cámara Frontal Siempre Vertical en Horizontal (Izquierda o Derecha)**:
  - Al colocar el celular en horizontal hacia la **izquierda** o hacia la **derecha**, la ventana **PiP frontal** conserva formato vertical (`1:1.38`) tanto en la vista previa como en el video Combinado, y los videos **`Frontal B` (9:16)** y **`Pro Única: Frontal`** (y fotos frontales) siempre se graban en **vertical derecho (9:16)** mediante contrarrotación GPU (`90° CCW` / `90° CW`), recorte proporcional sin estiramiento e histéresis del sensor de gravedad.
- **7 Mejoras de Compatibilidad Universal para Dispositivos NO Xiaomi / NO Leica** (Samsung, Pixel, OnePlus, Motorola, Vivo, Sony, Honor, Android 10–16):
  1. **Audio confiable sin videos mudos**: Detiene y libera el `AudioRecord` del vúmetro antes de iniciar la grabación (con respaldo automático `CAMCORDER → MIC`), eliminando fallos de audio en Samsung, Motorola y Android 10–12.
  2. **Zoom real en Android 10 (API 29)**: Respaldo automático con `SCALER_CROP_REGION` para equipos sin `CONTROL_ZOOM_RATIO`.
  3. **Soporte `CameraConstrainedHighSpeedCaptureSession` (`4K120` / `120fps`)**: Negocia `SESSION_HIGH_SPEED` con `setRepeatingBurst` en equipos Snapdragon/Exynos/Tensor y degrada de forma segura si el HAL no lo admite.
  4. **Fallback limpio en celulares sin cámara dual concurrente**: Si el HAL rechaza la segunda cámara o cierra la trasera, pasa automáticamente a `Pro Única` sin pantallas negras.
  5. **UI adaptada a capacidades reales del sensor y zoom real de Cám B**: Muestra `N/A` o `FIJO` en controles no soportados (`RAW`, `HLG10`, `ISO/S`, `MF`) y usa `minZoom..maxZoom` real de la cámara secundaria.
  6. **Umbrales dinámicos de sub-lentes y Master Lens**: Detecta automáticamente telefotos `2x`, `3x`, `5x` y `10x` de cualquier marca y ajusta los presets focales según la lente principal real.
  7. **Fotos JPEG a resolución nativa del sensor y corrección de orientación 8K**: Usa `ImageReader(JPEG)` (hasta ~12–16 MP) en modo único Neutro, corrige la orientación de fotos horizontales con marco EXIF y sincroniza la rotación GL 90° en fallback 8K apaisado (`7680×4320`).
- **Sello Oculto Multicapa de Autoría Libre (Sin afectar al usuario)**:
  - Crédito verificable y no intrusivo a **Pecorine y [zhankyou](https://github.com/zhankyou)** (APK 100% libre y gratuito) integrado en fragmentos distribuidos verificados con SHA-256, `AndroidManifest`, `resources.arsc`, `META-INF`, `assets`, `BuildConfig` y el certificado X.509 RSA-4096 de firma del APK.
