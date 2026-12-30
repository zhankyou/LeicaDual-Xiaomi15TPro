# LeicaDual 15T Pro (`HyperDualCam` v2.0.0) — Liquid Glass Cinema para Xiaomi 15T Pro

Aplicación nativa Android (`Camera2 API Level 3` + `OpenGL ES 2.0` + `MediaCodec`/`MediaMuxer`, cero dependencias AndroidX) diseñada y calibrada específicamente para el **Xiaomi 15T Pro** (`2506BPN68G` · MediaTek Dimensity 9400+ `MT6991` · GPU Arm Immortalis-G925 · HyperOS 3 / Android 16).

---

## Novedades Clave en v2.0.0 (Liquid Glass Cinema)

### 1. Interfaz **Liquid Glass Cinema** con Visor Despejado
- **Shader real de vidrio líquido en tiempo real (60 fps)**: Motor `OpenGL ES 2.0` de 3 pasadas (`FBO` + desenfoque gaussiano separable + refracción de bisel + saturación 1.75x + borde especular blanco) aplicado **solo a la vista previa**, manteniendo los videos MP4 y fotos 100% limpios.
- **Visor libre de ruido visual**: Todos los monitores técnicos (histograma, rejilla, horizonte, vúmetro) vienen desactivados por defecto y se consolidan en una micro-isla discreta cuando se activan.
- **Navegación moderna sin diálogos del sistema**:
  - Cápsula superior de 4 accesos vectoriales (`Modo`, `Layout`, `Color`, `Ajustes`).
  - Regla óptica Leica (`0.6x · 1x · 2x · 5x | M`) que se expande en escala logarítmica hasta `100x` al arrastrar o hacer pinch-to-zoom.
  - Ventana **PiP magnética** con acoplamiento automático a las 4 esquinas y barra contextual de 1 toque (`A ↔ B`, forma `Curvo / Círculo / Marco`, tamaño).
  - Hojas deslizables **Liquid Glass** para Ajustes, Perfiles Leica con intensidad en vivo, Galería rápida e Inspector Camera2.

### 2. Grabación Dual y **Triple MP4 Simultáneo (`3 MP4`)**
- **3 Modos de Guardado desde el dock principal**:
  - **`3 MP4` (Todo Junto — por defecto)**: Guarda simultáneamente el **video combinado** (`Combinado`), el video limpio de la **cámara trasera** (`TraseraA`) y el de la **cámara frontal/secundaria** (`FrontalB`) con audio AAC 48 kHz sincronizado.
  - **`1 MP4` (Combinado)**: Solo la composición `PiP` o `Split 50/50` (Vertical u Horizontal).
  - **`2 MP4` (Individuales)**: Solo los flujos separados `CamA` + `CamB` para montaje multicámara en DaVinci Resolve, Premiere o CapCut.
- **Aislamiento estricto de texturas OES**: Dos programas GLSL y unidades de textura dedicadas (`GL_TEXTURE0` para Cám A, `GL_TEXTURE1` para Cám B) para garantizar que cada archivo MP4 reciba exclusivamente su cámara en Android 16 / Immortalis-G925.
- **Par Concurrente Certificado `{0, 1}`**: Negociación nativa mediante `isConcurrentSessionConfigurationSupported` para máxima estabilidad sin desalojos del ISP MediaTek.

### 3. Autoenfoque PDAF Calibrado + Ópticas Xiaomi 15T Pro
- **Enfoque nítido a 1x desde el primer cuadro**: `TEMPLATE_PREVIEW` + `CONTROL_MODE_AUTO` + `CONTROL_AF_MODE_CONTINUOUS_PICTURE` + convergencia inicial PDAF y recuperación automática tras Tap-to-Focus (pulsación larga para `AE/AF LOCK`).
- **Estabilización limpia sin conflictos de VCM**: `Óptico Puro (OIS)` por defecto (sin mezclar flags incompatibles OIS+EIS que desestabilizan el enfoque) y `UltraSteady (EIS+OIS)` coordinado por HAL.
- **Ópticas Vario-Summilux + Multi-Lente `ID 5` (100x)**:
  - Saltos rápidos `0.6x (15mm f/2.2)`, `1x (23mm f/1.62)`, `2x (46mm)`, `5x (115mm f/3.0)` y **Master-Lens** (`35mm`, `50mm`, `90mm`, `115mm`).
  - Modo **`Pro Única: Trasera 100x`** conectado a la cámara lógica `ID 5` (`0.6x – 100.0x`, `4K60`, `HLG10`).
  - Modo **`Dual: 2 Lentes Traseros`** sobre los sub-lentes físicos `ID 2 (23mm)` + `ID 4 (114mm 5x)`.

### 4. Ciencia de Color Estilo Leica y Controles Pro Manuales
- Perfiles GLSL en vivo con regulador de intensidad: `Leica Vibrant`, `Leica Authentic`, `Leica Monochrome HC`, `Cinema Flat Log` y `Estándar Neutro`.
- Captura de foto instantánea limpia (con marco EXIF opcional) incluso durante la grabación.
- Panel Pro compacto con dial graduado de precisión para `EV`, `ISO (50–6400)`, `Obturación`, `WB` y `Enfoque Manual (MF)` con Focus Peaking y Cebras 95%.

---

## Compilación desde Código Fuente

```bash
./gradlew clean testReleaseUnitTest assembleRelease
```

El APK firmado se genera en `app/build/outputs/apk/release/app-release.apk`.

## Instalación en Xiaomi 15T Pro
1. Descarga `LeicaDual-Xiaomi15TPro-v2.0.0.apk` desde la sección **Releases** de GitHub.
2. Si ya tenías `v1.0.1`, puedes instalarla directamente encima (misma firma criptográfica).
3. Concede permisos de **Cámara** y **Micrófono** al abrir.
4. Los videos se guardan en `Películas/HyperDualCam` (visibles al instante en la Galería) y las fotos en `DCIM/HyperDualCam`.
