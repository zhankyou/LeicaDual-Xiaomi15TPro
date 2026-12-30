# LeicaDual 15T Pro v2.0.0 — Liquid Glass Cinema Edition (Xiaomi 15T Pro)

### Correcciones Críticas para Xiaomi 15T Pro (`2506BPN68G` · MediaTek MT6991 · Android 16)
- **Autoenfoque PDAF Reparado en Cámara Principal (sin borrosidad a 1x)**:
  - Configurado `TEMPLATE_PREVIEW` con `CONTROL_MODE_AUTO`, `CONTROL_SCENE_MODE_DISABLED` y `CONTROL_AF_MODE_CONTINUOUS_PICTURE` + barrido inicial de convergencia PDAF (`280 ms`) para enfocar al instante sin tener que tocar el zoom.
  - Eliminado el conflicto AOSP Camera2 entre OIS y EIS simultáneos: ahora `Óptico Puro (OIS)` es el modo por defecto (evita que el EIS luche contra el actuador VCM de enfoque), y `UltraSteady` delega la coordinación OIS+EIS limpiamente al HAL.
  - **Tap-to-Focus inteligente**: enfoca donde tocas con retícula Leica y retoma automáticamente el enfoque continuo PDAF tras 3.5 s (mantén pulsado para activar bloqueo fijo `AE/AF LOCK`).
- **Grabación Individual Reparada (`CamA` Trasera y `CamB` Frontal independientes)**:
  - Resuelto el bug de aliasing de textura `GL_TEXTURE_EXTERNAL_OES` en Android 16 / Arm Immortalis-G925 ANGLE separando dos programas GLSL y dos unidades de textura fijas (`programCamA` → `GL_TEXTURE0`, `programCamB` → `GL_TEXTURE1`) con despacho estricto por cámara (`didUpdateA` / `didUpdateB`).
  - Negociación concurrente certificada para el par HAL `{0, 1}` mediante `isConcurrentSessionConfigurationSupported` para que el flujo trasero nunca sea desalojado.
- **Nuevo Modo Triple MP4 Simultáneo (`3 MP4: Todo Junto`)**:
  - Graba **a la vez** el video compuesto (`Combinado`), la cámara trasera limpia (`TraseraA`) y la cámara frontal/secundaria limpia (`FrontalB`) en `Películas/HyperDualCam`, con audio AAC 48 kHz sincronizado y PTS estrictamente monótono.
  - Cambia con 1 toque entre **`3 MP4`** (todo junto), **`1 MP4`** (solo combinado) o **`2 MP4`** (solo individuales).
- **Soporte Multi-Lente ID 5 (`0.6x – 100.0x`) y Par Físico Trasero (`23mm + 114mm 5x`)**:
  - En modo `Pro Única: Trasera 100x` selecciona automáticamente la cámara lógica `ID 5` del Xiaomi 15T Pro para zoom continuo hasta `100x`.
  - En `Dual: 2 Lentes Traseros` prioriza los sub-lentes físicos `ID 2 (23mm)` + `ID 4 (114mm 5x)`.

### Rediseño Total de Interfaz: **Liquid Glass Cinema**
- **Visor 100% despejado por defecto**: Menos del 14% de la pantalla ocupada por controles; histograma, rejilla, horizonte y vúmetro ahora vienen desactivados por defecto (activables desde el panel de Ajustes).
- **Shader Real de Vidrio Líquido a 60 fps (`OpenGL ES 2.0`)**: Desenfoque gaussiano separable sobre el video en vivo + saturación cromática (`1.75x`), refracción óptica de bisel y borde especular blanco en los paneles flotantes — aplicado **exclusivamente a la vista previa** (los videos MP4 y fotos se graban 100% limpios).
- **Controles refinados sin emojis ni diálogos de sistema**:
  - Cápsula superior compacta de 4 botones vectoriales (`Modo`, `Layout`, `Color`, `Ajustes`).
  - Regla óptica expansible Leica (`0.6x · 1x · 2x · 5x | M`) con retén háptico al arrastrar o pellizcar.
  - Imán de 4 esquinas para arrastrar el PiP y barra contextual al tocar la miniatura (`A↔B`, forma y tamaño).
  - Hojas inferiores **Liquid Glass** deslizables para Ajustes, Perfiles Leica en vivo con control de intensidad, Galería rápida e Informe Hardware Camera2.
