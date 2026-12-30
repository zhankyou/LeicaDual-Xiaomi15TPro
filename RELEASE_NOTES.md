# LeicaDual 15T Pro v3.0.0 — Pro Cinema Formats, RAW DNG, 8K/4K120, Beauty, Super Moon & 0.6x Fix

> **English & Español**

---

### English — What's New in `v3.0.0`
- **Fixed Blurry `0.6x` Ultra-Wide Focus on Main Rear Camera**:
  - Detected physical sub-lens transitions (`< 0.95x` Ultra-Wide `ID 3`, `1x` Main `ID 2`, `>= 4.6x` Telephoto `ID 4`), disabled incompatible `LENS_OIS=ON` on non-OIS ultra-wide `ID 3`, cleared stale `1x` AF/AE metering regions & manual diopters on lens switch, enabled optical `DISTORTION_CORRECTION_MODE` + `EDGE_MODE` sharpness, and added a 240 ms focus convergence verification check.
- **Additional Video Output Formats & Studio Master Quality (All Resolutions Applied to Every Format)**:
  - **`MP4 Estándar`**: Universal HEVC H.265 / AVC H.264 + AAC 160 kbps.
  - **`MP4 Master Pro`**: Maximum quality — HEVC 10-bit / Intra-rich short-GOP (`I_FRAME_INTERVAL = 0`) up to **200 Mbps** + AAC **320 kbps** 48 kHz.
  - **`WebM (VP9 + Opus)`**: Native `MUXER_OUTPUT_WEBM` container (`.webm`) with VP9 video + Opus 256 kbps audio and full resolution/FPS ladder matching MP4.
- **Full Resolution & Frame Rate Matrix (`720p30` · `1080p30` · `1080p60` · `4K30` · `4K60` · `4K120` · `8K30`)**:
  - Applied directly to whichever video output format (`MP4`, `MP4 Master`, `WebM`) is selected, with automatic landscape-8K (`7680×4320`) / hardware fallback negotiation so recording never crashes.
- **True Hardware `RAW (.dng)` Photo Capture**:
  - Uses `ImageFormat.RAW_SENSOR` + native `DngCreator` on `LEVEL_3` sensors to save genuine 12/14-bit **`.dng`** files (`DCIM/HyperDualCam`) alongside instant Leica-framed JPEGs.
- **Visual Thumbnail Previews in Quick Gallery**:
  - Every saved `MP4`, `MASTER`, `WEBM`, `JPG`, and `RAW DNG` capture displays a real cached visual thumbnail, format badge, and video duration before opening in the built-in `MediaPreviewActivity`.
- **100% Free-Floating Front Camera PiP**:
  - Drag the front PiP smoothly anywhere on screen (no forced corner snap-back) during preview, photo, or live video recording while all UI buttons stay completely clear and responsive above the preview layer.
- **11 Live GLSL Filters (5 Leica + 6 Normal/Cinema) + Real-Time GPU Beauty Mode**:
  - Upgraded 3-tab translucent strip: **Filtros Leica** (`VIV · AUT · B&W · SEP · BLU`), **Filtros Normales** (`STD · NAT+ · GOLD · COOL · T&O · LOG`), and **Modo Belleza** (edge-preserving YCbCr bilateral skin smoothing with `0–100%` slider and `Solo Frontal` / `Ambas Cámaras` target).
- **Dedicated `Súper Luna` Mode (`10x · 30x · 60x · 100x`)**:
  - Automatically configures `ID 5` ultra-zoom, Looney-11 lunar exposure (`ISO 100`, `1/250s`), optical infinity manual focus (`0.0D`), Pure OIS, lunar targeting sight, and GPU crater micro-contrast + deep-sky black-level denoise.

---

### Español — Novedades en `v3.0.0`
- **Corregida la borrosidad en `0.6x` (Ultra Gran Angular) de la cámara principal**:
  - Al cruzar el umbral físico `< 0.95x` hacia el sub-lente ultra gran angular **`ID 3 (15mm)`** (que no tiene OIS), ahora desactiva `LENS_OIS=ON` específicamente en `0.6x`, limpia regiones AF/AE y dioptrías heredadas de `1x`, activa `DISTORTION_CORRECTION_MODE` + nitidez de bordes (`EDGE_MODE`) y verifica convergencia de enfoque a los 240 ms.
- **Nuevos formatos de salida de video y calidad Master (con todas las resoluciones aplicadas a cada formato)**:
  - **`MP4 Estándar`**: H.265 / H.264 universal + AAC 160 kbps.
  - **`MP4 Master Pro`**: Máxima calidad real — HEVC Intra-rich (`I_FRAME_INTERVAL = 0`) hasta **200 Mbps** + audio AAC **320 kbps** 48 kHz.
  - **`WebM (VP9 + Opus)`**: Contenedor nativo `.webm` (`MUXER_OUTPUT_WEBM`) con video VP9 + audio Opus 256 kbps respetando las mismas resoluciones y FPS elegidos.
- **Matriz completa de Resoluciones y FPS (`720p30` · `1080p30` · `1080p60` · `4K30` · `4K60` · `4K120` · `8K30`)**:
  - Aplicada al formato de salida activo (`MP4`, `MP4 Master` o `WebM`), con negociación inteligente de buffer 8K (`7680×4320`) y degradación segura si el hardware limita una instancia.
- **Captura real de fotos `RAW (.dng)`**:
  - Usa `ImageFormat.RAW_SENSOR` + `DngCreator` en tus sensores `LEVEL_3` para guardar archivos **`.dng`** de 12/14 bits en `DCIM/HyperDualCam` junto con el JPEG instantáneo.
- **Galería Rápida con Previsualización Visual (Miniaturas Reales)**:
  - Muestra miniaturas reales con caché LRU, etiqueta de formato (`MP4` / `MASTER` / `WEBM` / `RAW` / `JPG`) y duración antes de abrir el archivo exacto en `MediaPreviewActivity`.
- **Cámara frontal PiP 100% libre en toda la pantalla**:
  - Mueve el PiP libremente a cualquier posición de la pantalla al grabar o tomar fotos (sin rebote forzado a esquinas) sin interferir con ningún botón de la interfaz.
- **11 Filtros en GPU (5 Leica + 6 Normales/Cine) + Modo Belleza en Tiempo Real**:
  - Barra translúcida de 3 pestañas: **Filtros Leica** (`VIV · AUT · B&W · SEP · BLU`), **Filtros Normales** (`STD · NAT+ · GOLD · COOL · T&O · LOG`) y **Modo Belleza** (suavizado bilateral selectivo de piel que mantiene ojos y cabello nítidos, con deslizador `0–100%` y selector `Solo Frontal` / `Ambas`).
- **Modo `Súper Luna` (`10x · 30x · 60x · 100x`)**:
  - Configura automáticamente la óptica `ID 5` (100x), exposición lunar Looney-11 (`ISO 100`, `1/250s`), enfoque al infinito (`0.0D`), OIS puro, mira lunar y shader de microcontraste de cráteres + cielo negro limpio.
