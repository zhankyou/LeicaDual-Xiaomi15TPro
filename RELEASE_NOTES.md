# LeicaDual 15T Pro v2.1.0 — Xiaomi Leica & Universal Android Dual-Camera

> **English & Español**

---

### English — What's New in `v2.1.0`
- **Fixed `1.5x–2x` Fast-Forward Playback Bug on Rear Camera MP4s**:
  - Disabled hardware B-frame timestamp reordering (`MediaFormat.KEY_MAX_B_FRAMES = 0`) on MediaTek `c2.mtk.hevc.encoder` and AVC encoders.
  - Decoupled video buffer draining onto a dedicated non-blocking thread (independent of `AudioRecord.read()` blocking intervals), anchored both video EGL presentation timestamps and sample-accurate 48 kHz AAC audio to a shared 0-based epoch, and prioritized encoder surfaces ahead of the Liquid Glass preview blur pass so Rear A, Front B, and Combined MP4s play back at rock-solid **`1.00x` real-time speed**.
- **Fixed Quick Gallery Opening the Wrong File (`MediaPreviewActivity`)**:
  - Added a built-in pure-SDK Liquid Glass viewer (`MediaPreviewActivity`) that opens the **exact** selected video or photo URI directly (with native video controls, resolution/duration readout, Share, and External Player option), bypassing HyperOS Gallery `ACTION_VIEW` routing quirks.
  - Hydrates recent recordings and photos directly from `MediaStore` (`Movies/HyperDualCam` & `DCIM/HyperDualCam`) even after reopening the app, and populates full `DATE_ADDED`/`DATE_TAKEN`/`SIZE` metadata on save.
- **Elevated Liquid Glass Menus Above Shutter & Zoom Dock**:
  - Settings and Quick Gallery Liquid Glass sheets now float cleanly **above** the bottom dock (`3 MP4` pill, Leica zoom ruler, and shutter bar) with dynamic clearance so no camera controls are ever overlapped.
- **Universal Android Adaptation (Specialized for Xiaomi Leica)**:
  - Retains full **Xiaomi 15T Pro / Xiaomi Leica** calibration (`ID 0/1/2/3/4/5`, `0.6x–100x`, Master-Lens, Leica profiles, `15T` EXIF badge) while automatically adapting zoom presets, real lens apertures (`LENS_INFO_AVAILABLE_APERTURES`), filenames, and EXIF photo frame branding to any other Android 10+ Camera2 smartphone.

---

### Español — Novedades en `v2.1.0`
- **Corregida la reproducción acelerada (`1.5x–2x`) en videos de la cámara principal**:
  - Desactivado el reordenamiento de B-frames (`MediaFormat.KEY_MAX_B_FRAMES = 0`) en el codificador HEVC/AVC de MediaTek (`MT6991`).
  - Separado el drenado de video en un hilo dedicado sin bloqueos (desacoplado de las lecturas de `AudioRecord`), sincronización A/V en base `0` compartida entre video EGL y audio AAC 48 kHz, y prioridad de renderizado para las superficies de grabación antes del blur Liquid Glass de vista previa: ahora **Trasera A**, **Frontal B** y **Combinado** se reproducen siempre a velocidad real exacta **`1.00x`**.
- **Corregida la apertura exacta de videos y fotos (`MediaPreviewActivity`)**:
  - Nuevo visor nativo integrado que abre **exactamente** el video o foto que seleccionas (con reproductor, duración, resolución, Compartir y Reproductor Externo), evitando que la galería de HyperOS abra la pantalla anterior por error.
  - Consulta automáticamente tus grabaciones guardadas en `Películas/HyperDualCam` y `DCIM/HyperDualCam` mediante `MediaStore` incluso al reiniciar la app.
- **Menús Liquid Glass elevados por encima del obturador**:
  - Tanto el panel de **Ajustes** como la **Galería Rápida** ahora flotan **más arriba**, dejando completamente despejados el obturador, la regla de zoom y el selector `3 MP4`.
- **Adaptación Universal Android (Especializada en Xiaomi Leica)**:
  - Mantiene toda la calibración dedicada a **Xiaomi 15T Pro / Xiaomi Leica** mientras adapta automáticamente saltos de zoom, aperturas reales del sensor, nombres de archivo y marca del marco EXIF cuando se usa en otros celulares Android 10+.
