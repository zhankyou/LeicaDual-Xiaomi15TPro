package com.hyperdualcam.xiaomi15tpro

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class DualGlCompositor(
    private val onHistogramUpdated: (IntArray) -> Unit
) {

    companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vRawUv;
            void main() {
                gl_Position = aPosition;
                vRawUv = aTexCoord;
            }
        """.trimIndent()

        private val FALLBACK_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vRawUv;
            uniform samplerExternalOES uTexture;
            uniform mat4 uTexMatrix;
            uniform vec2 uCropScale;
            void main() {
                vec2 centeredUv = (vRawUv - vec2(0.5)) * uCropScale + vec2(0.5);
                vec2 sampledUv = (uTexMatrix * vec4(centeredUv, 0.0, 1.0)).xy;
                gl_FragColor = texture2D(uTexture, sampledUv);
            }
        """.trimIndent()

        // Compatible with Arm Immortalis-G925 / Mali and Adreno GPUs
        private val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vRawUv;
            uniform samplerExternalOES uTexture;
            uniform mat4 uTexMatrix;
            uniform vec2 uCropScale;
            uniform int uColorProfile;
            uniform float uProfileStrength;
            uniform int uOverlayFlags;
            uniform int uShapeMode;
            uniform float uAspect;
            uniform float uTimePhase;

            float calcLuma(vec3 c) {
                return dot(c, vec3(0.299, 0.587, 0.114));
            }

            vec3 applyLeicaProfile(vec3 col, vec2 uv, int profile, float strength) {
                vec3 res = col;
                float luma = calcLuma(col);
                vec2 d = uv - vec2(0.5);
                float distSq = dot(d, d);

                if (profile == 1) {
                    // Leica Vibrant: crisp S-curve + rich color separation
                    vec3 curved = smoothstep(-0.03, 1.02, col);
                    curved = mix(col, curved * curved * (3.0 - 2.0 * curved), 0.42);
                    float curLuma = calcLuma(curved);
                    vec3 sat = mix(vec3(curLuma), curved, 1.24);
                    sat.r *= 1.03;
                    sat.b *= 1.02;
                    float vig = 1.0 - distSq * 0.28;
                    res = clamp(sat * vig, 0.0, 1.0);
                } else if (profile == 2) {
                    // Leica Authentic: organic highlight roll-off, deep shadows, classic optical vignette
                    vec3 shadowCurve = pow(clamp(col, 0.0, 1.0), vec3(1.12));
                    shadowCurve = shadowCurve / (shadowCurve + vec3(0.14)) * 1.14;
                    float curLuma = calcLuma(shadowCurve);
                    vec3 muted = mix(vec3(curLuma), shadowCurve, 0.90);
                    muted.r *= 1.035;
                    muted.g *= 1.005;
                    muted.b *= 0.965;
                    float vig = 1.0 - distSq * 0.62;
                    res = clamp(muted * vig, 0.0, 1.0);
                } else if (profile == 3) {
                    // Leica Monochrome HC: silver-halide high-contrast B&W with red/yellow filter weight
                    float bw = dot(col, vec3(0.36, 0.53, 0.11));
                    float contrast = smoothstep(0.04, 0.96, bw);
                    contrast = mix(bw, contrast * contrast * (3.0 - 2.0 * contrast), 0.55);
                    float vig = 1.0 - distSq * 0.45;
                    res = vec3(clamp(contrast * vig, 0.0, 1.0));
                } else if (profile == 4) {
                    // Cinema Flat M-Log: lifted blacks, compressed highlights for post grading
                    vec3 lifted = log(1.0 + col * 9.0) / log(10.0);
                    lifted = mix(vec3(0.07), vec3(0.92), lifted);
                    float curLuma = calcLuma(lifted);
                    res = clamp(mix(vec3(curLuma), lifted, 0.78), 0.0, 1.0);
                }
                return mix(col, res, clamp(strength, 0.0, 1.0));
            }

            void main() {
                // Rounded rect / Circle PiP mask + border
                float borderMix = 0.0;
                vec3 borderColor = vec3(1.0);

                if (uShapeMode == 1) {
                    // Circle Vlog PiP
                    vec2 p = (vRawUv - vec2(0.5)) * vec2(uAspect, 1.0);
                    float r = length(p);
                    float maxR = 0.485 * min(uAspect, 1.0);
                    if (r > maxR) discard;
                    if (r > maxR - 0.022) {
                        borderMix = 0.92;
                        borderColor = vec3(0.886, 0.0, 0.102); // Leica Red ring
                    }
                } else if (uShapeMode == 2 || uShapeMode == 3) {
                    // Rounded rect PiP (2 = white subtle border, 3 = Leica white+red frame)
                    vec2 halfSize = vec2(0.5 * uAspect, 0.5);
                    vec2 p = abs((vRawUv - vec2(0.5)) * vec2(uAspect, 1.0));
                    float cornerR = 0.065;
                    vec2 q = p - (halfSize - vec2(cornerR));
                    float dist = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - cornerR;
                    if (dist > 0.0) discard;
                    float bThick = (uShapeMode == 3) ? 0.022 : 0.013;
                    if (dist > -bThick) {
                        borderMix = 0.95;
                        borderColor = (uShapeMode == 3) ? vec3(0.96, 0.96, 0.96) : vec3(1.0, 1.0, 1.0);
                    }
                }

                vec2 centeredUv = (vRawUv - vec2(0.5)) * uCropScale + vec2(0.5);
                vec2 sampledUv = (uTexMatrix * vec4(centeredUv, 0.0, 1.0)).xy;
                vec3 color = texture2D(uTexture, sampledUv).rgb;
                color = applyLeicaProfile(color, vRawUv, uColorProfile, uProfileStrength);

                // Preview-only diagnostic overlays: bit 1 = Zebras, bit 2 = Focus Peaking
                if (uOverlayFlags > 0) {
                    float luma = calcLuma(color);
                    if (uOverlayFlags == 1 || uOverlayFlags == 3) {
                        if (luma > 0.93) {
                            float stripe = mod((gl_FragCoord.x + gl_FragCoord.y) * 0.18 + uTimePhase, 2.0);
                            if (stripe < 1.0) {
                                color = mix(color, vec3(1.0, 0.15, 0.0), 0.75);
                            }
                        }
                    }
                    if (uOverlayFlags == 2 || uOverlayFlags == 3) {
                        vec2 stepUv = (uTexMatrix * vec4(centeredUv + vec2(0.0025, 0.0025), 0.0, 1.0)).xy;
                        float neighborLuma = calcLuma(texture2D(uTexture, stepUv).rgb);
                        float edge = abs(luma - neighborLuma);
                        if (edge > 0.085) {
                            color = mix(color, vec3(0.89, 0.0, 0.10), 0.85);
                        }
                    }
                }

                color = mix(color, borderColor, borderMix);
                gl_FragColor = vec4(color, 1.0);
            }
        """.trimIndent()
    }

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var dummyPbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var previewEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewWindowSurface: Surface? = null
    private var previewWidth: Int = 1080
    private var previewHeight: Int = 1920

    private var combinedRecSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var separateRecASurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var separateRecBSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var recWidth: Int = 1080
    private var recHeight: Int = 1920

    private var programId: Int = 0
    private var aPositionLoc: Int = 0
    private var aTexCoordLoc: Int = 0
    private var uTextureLoc: Int = 0
    private var uTexMatrixLoc: Int = 0
    private var uCropScaleLoc: Int = 0
    private var uColorProfileLoc: Int = 0
    private var uProfileStrengthLoc: Int = 0
    private var uOverlayFlagsLoc: Int = 0
    private var uShapeModeLoc: Int = 0
    private var uAspectLoc: Int = 0
    private var uTimePhaseLoc: Int = 0

    private var camATexId: Int = 0
    private var camBTexId: Int = 0
    var camASurfaceTexture: SurfaceTexture? = null
        private set
    var camBSurfaceTexture: SurfaceTexture? = null
        private set
    var camASurface: Surface? = null
        private set
    var camBSurface: Surface? = null
        private set

    private val camAMatrix = FloatArray(16)
    private val camBMatrix = FloatArray(16)
    @Volatile var hasCamAFrame: Boolean = false
        private set
    @Volatile var hasCamBFrame: Boolean = false
        private set

    // Render state
    @Volatile var dualActive: Boolean = true
    @Volatile var swapCameras: Boolean = false
    @Volatile var layoutMode: DualLayoutMode = DualLayoutMode.PIP
    @Volatile var pipShape: PipShape = PipShape.ROUNDED_RECT
    @Volatile var colorProfile: LeicaColorProfile = LeicaColorProfile.LEICA_VIBRANT
    @Volatile var profileStrength: Float = 1.0f
    @Volatile var zebrasEnabled: Boolean = false
    @Volatile var focusPeakingEnabled: Boolean = false
    @Volatile var histogramEnabled: Boolean = true

    // Normalized PiP center & scale in [0..1] display space (0,0 = bottom-left in GL, converted from UI)
    @Volatile var pipNormX: Float = 0.72f
    @Volatile var pipNormY: Float = 0.74f
    @Volatile var pipScale: Float = 0.31f

    private var camAStreamAspect: Float = 9f / 16f
    private var camBStreamAspect: Float = 9f / 16f

    private lateinit var vertexBuffer: FloatBuffer
    private lateinit var uvBuffer: FloatBuffer

    private var lastHistogramMs: Long = 0L
    private var histPixelBuf: ByteBuffer? = null
    private var timePhase: Float = 0f

    @Volatile private var pendingSnapshotCallback: ((Bitmap?) -> Unit)? = null
    @Volatile private var pendingSnapshotMeta: SnapshotMetadata? = null

    data class SnapshotMetadata(
        val applyLeicaFrame: Boolean,
        val lensLabel: String,
        val exposureLabel: String
    )

    fun start(onReady: () -> Unit) {
        val thread = HandlerThread("HyperDualGlThread")
        thread.start()
        val handler = Handler(thread.looper)
        glThread = thread
        glHandler = handler

        Matrix.setIdentityM(camAMatrix, 0)
        Matrix.setIdentityM(camBMatrix, 0)

        handler.post {
            initEgl()
            initGlResources()
            onReady()
        }
    }

    fun updateStreamBufferSizes(camAW: Int, camAH: Int, camBW: Int, camBH: Int) {
        glHandler?.post {
            camASurfaceTexture?.setDefaultBufferSize(camAW, camAH)
            camBSurfaceTexture?.setDefaultBufferSize(camBW, camBH)
            // Stream dimensions are landscape sensor sizes rotated to portrait
            camAStreamAspect = min(camAW, camAH).toFloat() / max(camAW, camAH).toFloat()
            camBStreamAspect = min(camBW, camBH).toFloat() / max(camBW, camBH).toFloat()
        }
    }

    fun resetFrameFlags(resetA: Boolean, resetB: Boolean) {
        if (resetA) hasCamAFrame = false
        if (resetB) hasCamBFrame = false
    }

    fun attachPreviewSurface(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        glHandler?.post {
            makeDummyCurrent()
            releaseEglSurface(previewEglSurface)
            previewEglSurface = EGL14.EGL_NO_SURFACE
            previewWindowSurface?.release()
            previewWindowSurface = null

            previewWidth = width.coerceAtLeast(2)
            previewHeight = height.coerceAtLeast(2)
            try {
                val surface = Surface(surfaceTexture)
                previewWindowSurface = surface
                previewEglSurface = EGL14.eglCreateWindowSurface(
                    eglDisplay,
                    eglConfig,
                    surface,
                    intArrayOf(EGL14.EGL_NONE),
                    0
                )
                renderAllTargets()
            } catch (_: Throwable) {
            }
        }
    }

    fun updatePreviewSize(width: Int, height: Int) {
        glHandler?.post {
            previewWidth = width.coerceAtLeast(2)
            previewHeight = height.coerceAtLeast(2)
        }
    }

    fun detachPreviewSurface() {
        glHandler?.post {
            makeDummyCurrent()
            releaseEglSurface(previewEglSurface)
            previewEglSurface = EGL14.EGL_NO_SURFACE
            previewWindowSurface?.release()
            previewWindowSurface = null
        }
    }

    fun attachCombinedRecorderSurface(inputSurface: Surface, width: Int, height: Int, onAttached: () -> Unit) {
        glHandler?.post {
            makeDummyCurrent()
            releaseEglSurface(combinedRecSurface)
            recWidth = width
            recHeight = height
            combinedRecSurface = EGL14.eglCreateWindowSurface(
                eglDisplay,
                eglConfig,
                inputSurface,
                intArrayOf(EGL14.EGL_NONE),
                0
            )
            onAttached()
        }
    }

    fun attachSeparateRecorderSurfaces(
        surfaceA: Surface,
        surfaceB: Surface,
        width: Int,
        height: Int,
        onAttached: () -> Unit
    ) {
        glHandler?.post {
            makeDummyCurrent()
            releaseEglSurface(separateRecASurface)
            releaseEglSurface(separateRecBSurface)
            recWidth = width
            recHeight = height
            separateRecASurface = EGL14.eglCreateWindowSurface(
                eglDisplay,
                eglConfig,
                surfaceA,
                intArrayOf(EGL14.EGL_NONE),
                0
            )
            separateRecBSurface = EGL14.eglCreateWindowSurface(
                eglDisplay,
                eglConfig,
                surfaceB,
                intArrayOf(EGL14.EGL_NONE),
                0
            )
            onAttached()
        }
    }

    fun detachRecorderSurfaces(onDetached: (() -> Unit)? = null) {
        glHandler?.post {
            makeDummyCurrent()
            releaseEglSurface(combinedRecSurface)
            releaseEglSurface(separateRecASurface)
            releaseEglSurface(separateRecBSurface)
            combinedRecSurface = EGL14.EGL_NO_SURFACE
            separateRecASurface = EGL14.EGL_NO_SURFACE
            separateRecBSurface = EGL14.EGL_NO_SURFACE
            onDetached?.invoke()
        }
    }

    fun requestSnapshot(meta: SnapshotMetadata, callback: (Bitmap?) -> Unit) {
        pendingSnapshotMeta = meta
        pendingSnapshotCallback = callback
        glHandler?.post { renderAllTargets() }
    }

    fun release() {
        val handler = glHandler ?: return
        handler.post {
            makeDummyCurrent()
            releaseEglSurface(combinedRecSurface)
            releaseEglSurface(separateRecASurface)
            releaseEglSurface(separateRecBSurface)
            combinedRecSurface = EGL14.EGL_NO_SURFACE
            separateRecASurface = EGL14.EGL_NO_SURFACE
            separateRecBSurface = EGL14.EGL_NO_SURFACE

            releaseEglSurface(previewEglSurface)
            previewEglSurface = EGL14.EGL_NO_SURFACE
            previewWindowSurface?.release()
            previewWindowSurface = null

            camASurface?.release()
            camBSurface?.release()
            camASurfaceTexture?.release()
            camBSurfaceTexture?.release()
            if (programId != 0) GLES20.glDeleteProgram(programId)
            val texArr = intArrayOf(camATexId, camBTexId)
            GLES20.glDeleteTextures(2, texArr, 0)
            if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                releaseEglSurface(dummyPbufferSurface)
                dummyPbufferSurface = EGL14.EGL_NO_SURFACE
                if (eglContext !== EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                }
                EGL14.eglTerminate(eglDisplay)
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            glThread?.quitSafely()
        }
        glHandler = null
    }

    private fun makeDummyCurrent() {
        if (eglDisplay !== EGL14.EGL_NO_DISPLAY &&
            eglContext !== EGL14.EGL_NO_CONTEXT &&
            dummyPbufferSurface !== EGL14.EGL_NO_SURFACE
        ) {
            EGL14.eglMakeCurrent(eglDisplay, dummyPbufferSurface, dummyPbufferSurface, eglContext)
        }
    }

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val recordableAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, recordableAttribs, 0, configs, 0, 1, numConfigs, 0)
        if (numConfigs[0] <= 0 || configs[0] == null) {
            val fallbackAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE
            )
            EGL14.eglChooseConfig(eglDisplay, fallbackAttribs, 0, configs, 0, 1, numConfigs, 0)
        }
        eglConfig = configs[0]

        val ctxAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
            EGL14.EGL_NONE
        )
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)

        val pbufferAttribs = intArrayOf(EGL14.EGL_WIDTH, 4, EGL14.EGL_HEIGHT, 4, EGL14.EGL_NONE)
        dummyPbufferSurface = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbufferAttribs, 0)
        EGL14.eglMakeCurrent(eglDisplay, dummyPbufferSurface, dummyPbufferSurface, eglContext)
    }

    private fun initGlResources() {
        val quadCoords = floatArrayOf(
            -1f, -1f,
             1f, -1f,
            -1f,  1f,
             1f,  1f
        )
        val texCoords = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )
        vertexBuffer = ByteBuffer.allocateDirect(quadCoords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(quadCoords); position(0) }

        uvBuffer = ByteBuffer.allocateDirect(texCoords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(texCoords); position(0) }

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        var fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        if (fs == 0) {
            fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FALLBACK_FRAGMENT_SHADER)
        }
        programId = GLES20.glCreateProgram()
        GLES20.glAttachShader(programId, vs)
        GLES20.glAttachShader(programId, fs)
        GLES20.glLinkProgram(programId)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(programId, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            GLES20.glDeleteProgram(programId)
            val fallbackFs = compileShader(GLES20.GL_FRAGMENT_SHADER, FALLBACK_FRAGMENT_SHADER)
            programId = GLES20.glCreateProgram()
            GLES20.glAttachShader(programId, vs)
            GLES20.glAttachShader(programId, fallbackFs)
            GLES20.glLinkProgram(programId)
        }

        aPositionLoc = GLES20.glGetAttribLocation(programId, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")
        uTextureLoc = GLES20.glGetUniformLocation(programId, "uTexture")
        uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        uCropScaleLoc = GLES20.glGetUniformLocation(programId, "uCropScale")
        uColorProfileLoc = GLES20.glGetUniformLocation(programId, "uColorProfile")
        uProfileStrengthLoc = GLES20.glGetUniformLocation(programId, "uProfileStrength")
        uOverlayFlagsLoc = GLES20.glGetUniformLocation(programId, "uOverlayFlags")
        uShapeModeLoc = GLES20.glGetUniformLocation(programId, "uShapeMode")
        uAspectLoc = GLES20.glGetUniformLocation(programId, "uAspect")
        uTimePhaseLoc = GLES20.glGetUniformLocation(programId, "uTimePhase")

        val textures = IntArray(2)
        GLES20.glGenTextures(2, textures, 0)
        camATexId = textures[0]
        camBTexId = textures[1]

        for (tex in textures) {
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }

        val stA = SurfaceTexture(camATexId)
        stA.setDefaultBufferSize(1920, 1080)
        stA.setOnFrameAvailableListener({
            try {
                stA.updateTexImage()
                stA.getTransformMatrix(camAMatrix)
                hasCamAFrame = true
                renderAllTargets()
            } catch (_: Throwable) {
            }
        }, glHandler)

        val stB = SurfaceTexture(camBTexId)
        stB.setDefaultBufferSize(1920, 1080)
        stB.setOnFrameAvailableListener({
            try {
                stB.updateTexImage()
                stB.getTransformMatrix(camBMatrix)
                hasCamBFrame = true
                if (!hasCamAFrame) {
                    renderAllTargets()
                }
            } catch (_: Throwable) {
            }
        }, glHandler)

        camASurfaceTexture = stA
        camBSurfaceTexture = stB
        camASurface = Surface(stA)
        camBSurface = Surface(stB)
    }

    private fun renderAllTargets() {
        if (eglDisplay === EGL14.EGL_NO_DISPLAY) return
        if (!hasCamAFrame && !hasCamBFrame) return

        timePhase = (timePhase + 0.16f) % 200f
        val nowPtsNs = System.nanoTime()

        // 1. Render on-screen preview (with optional zebras & focus peaking)
        if (previewEglSurface !== EGL14.EGL_NO_SURFACE) {
            if (EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)) {
                val flags = (if (zebrasEnabled) 1 else 0) or (if (focusPeakingEnabled) 2 else 0)
                drawCompositeScene(previewWidth, previewHeight, overlayFlags = flags)

                // Sample live histogram every ~140ms without stalling FPS
                val nowMs = System.currentTimeMillis()
                if (histogramEnabled && nowMs - lastHistogramMs >= 140L) {
                    lastHistogramMs = nowMs
                    sampleHistogram(previewWidth, previewHeight)
                }

                // Capture clean still snapshot if requested
                val snapCb = pendingSnapshotCallback
                if (snapCb != null) {
                    pendingSnapshotCallback = null
                    // Re-render clean frame without zebras/peaking before reading pixels
                    if (flags != 0) {
                        drawCompositeScene(previewWidth, previewHeight, overlayFlags = 0)
                    }
                    val bmp = readCurrentSurfaceBitmap(previewWidth, previewHeight, pendingSnapshotMeta)
                    snapCb(bmp)
                }

                EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)
            }
        }

        // 2. Render combined single-MP4 encoder surface (clean, no diagnostic overlays)
        if (combinedRecSurface !== EGL14.EGL_NO_SURFACE) {
            if (EGL14.eglMakeCurrent(eglDisplay, combinedRecSurface, combinedRecSurface, eglContext)) {
                drawCompositeScene(recWidth, recHeight, overlayFlags = 0)
                EGLExt.eglPresentationTimeANDROID(eglDisplay, combinedRecSurface, nowPtsNs)
                EGL14.eglSwapBuffers(eglDisplay, combinedRecSurface)
            }
        }

        // 3. Render separate dual-MP4 encoder surfaces (A and B full-frame independently)
        if (separateRecASurface !== EGL14.EGL_NO_SURFACE && hasCamAFrame) {
            if (EGL14.eglMakeCurrent(eglDisplay, separateRecASurface, separateRecASurface, eglContext)) {
                GLES20.glViewport(0, 0, recWidth, recHeight)
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                drawSingleTextureQuad(
                    texId = camATexId,
                    texMatrix = camAMatrix,
                    srcAspect = camAStreamAspect,
                    vpW = recWidth,
                    vpH = recHeight,
                    overlayFlags = 0,
                    shapeMode = 0
                )
                EGLExt.eglPresentationTimeANDROID(eglDisplay, separateRecASurface, nowPtsNs)
                EGL14.eglSwapBuffers(eglDisplay, separateRecASurface)
            }
        }

        if (separateRecBSurface !== EGL14.EGL_NO_SURFACE && (hasCamBFrame || hasCamAFrame)) {
            if (EGL14.eglMakeCurrent(eglDisplay, separateRecBSurface, separateRecBSurface, eglContext)) {
                GLES20.glViewport(0, 0, recWidth, recHeight)
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                val useB = hasCamBFrame
                drawSingleTextureQuad(
                    texId = if (useB) camBTexId else camATexId,
                    texMatrix = if (useB) camBMatrix else camAMatrix,
                    srcAspect = if (useB) camBStreamAspect else camAStreamAspect,
                    vpW = recWidth,
                    vpH = recHeight,
                    overlayFlags = 0,
                    shapeMode = 0
                )
                EGLExt.eglPresentationTimeANDROID(eglDisplay, separateRecBSurface, nowPtsNs)
                EGL14.eglSwapBuffers(eglDisplay, separateRecBSurface)
            }
        }
    }

    private fun drawCompositeScene(targetW: Int, targetH: Int, overlayFlags: Int) {
        GLES20.glViewport(0, 0, targetW, targetH)
        GLES20.glClearColor(0.03f, 0.03f, 0.04f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val swapped = swapCameras
        val primaryTex = if (!swapped) {
            if (hasCamAFrame) camATexId else camBTexId
        } else {
            if (hasCamBFrame) camBTexId else camATexId
        }
        val primaryMtx = if (primaryTex == camATexId) camAMatrix else camBMatrix
        val primaryAspect = if (primaryTex == camATexId) camAStreamAspect else camBStreamAspect

        val secondaryAvailable = dualActive && hasCamAFrame && hasCamBFrame
        val secondaryTex = if (!swapped) camBTexId else camATexId
        val secondaryMtx = if (secondaryTex == camATexId) camAMatrix else camBMatrix
        val secondaryAspect = if (secondaryTex == camATexId) camAStreamAspect else camBStreamAspect

        val mode = if (secondaryAvailable) layoutMode else DualLayoutMode.FULL_PRIMARY

        when (mode) {
            DualLayoutMode.FULL_PRIMARY -> {
                GLES20.glViewport(0, 0, targetW, targetH)
                drawSingleTextureQuad(primaryTex, primaryMtx, primaryAspect, targetW, targetH, overlayFlags, 0)
            }

            DualLayoutMode.PIP -> {
                GLES20.glViewport(0, 0, targetW, targetH)
                drawSingleTextureQuad(primaryTex, primaryMtx, primaryAspect, targetW, targetH, overlayFlags, 0)

                val pipW = (targetW * pipScale.coerceIn(0.20f, 0.50f)).toInt().coerceAtLeast(64)
                val pipH = if (pipShape == PipShape.CIRCLE) {
                    pipW
                } else {
                    (pipW * 1.38f).toInt()
                }
                val cx = (pipNormX.coerceIn(0.12f, 0.88f) * targetW).toInt()
                // UI Y is top-down [0..1]; GL viewport Y is bottom-up
                val cyGl = ((1f - pipNormY.coerceIn(0.12f, 0.88f)) * targetH).toInt()
                val vx = (cx - pipW / 2).coerceIn(12, (targetW - pipW - 12).coerceAtLeast(12))
                val vy = (cyGl - pipH / 2).coerceIn(12, (targetH - pipH - 12).coerceAtLeast(12))

                GLES20.glViewport(vx, vy, pipW, pipH)
                val shapeCode = when (pipShape) {
                    PipShape.CIRCLE -> 1
                    PipShape.ROUNDED_RECT -> 2
                    PipShape.LEICA_FRAME -> 3
                }
                drawSingleTextureQuad(secondaryTex, secondaryMtx, secondaryAspect, pipW, pipH, 0, shapeCode)
            }

            DualLayoutMode.SPLIT_VERTICAL -> {
                val halfH = targetH / 2
                val gap = 3
                // Top half: Primary
                GLES20.glViewport(0, halfH + gap, targetW, targetH - halfH - gap)
                drawSingleTextureQuad(primaryTex, primaryMtx, primaryAspect, targetW, targetH - halfH - gap, overlayFlags, 0)
                // Bottom half: Secondary
                GLES20.glViewport(0, 0, targetW, halfH - gap)
                drawSingleTextureQuad(secondaryTex, secondaryMtx, secondaryAspect, targetW, halfH - gap, 0, 0)
            }

            DualLayoutMode.SPLIT_HORIZONTAL -> {
                val halfW = targetW / 2
                val gap = 3
                // Left half: Primary
                GLES20.glViewport(0, 0, halfW - gap, targetH)
                drawSingleTextureQuad(primaryTex, primaryMtx, primaryAspect, halfW - gap, targetH, overlayFlags, 0)
                // Right half: Secondary
                GLES20.glViewport(halfW + gap, 0, targetW - halfW - gap, targetH)
                drawSingleTextureQuad(secondaryTex, secondaryMtx, secondaryAspect, targetW - halfW - gap, targetH, 0, 0)
            }
        }
    }

    private fun drawSingleTextureQuad(
        texId: Int,
        texMatrix: FloatArray,
        srcAspect: Float,
        vpW: Int,
        vpH: Int,
        overlayFlags: Int,
        shapeMode: Int
    ) {
        GLES20.glUseProgram(programId)

        val dstAspect = vpW.toFloat() / vpH.coerceAtLeast(1).toFloat()
        val cropX: Float
        val cropY: Float
        if (dstAspect > srcAspect) {
            cropX = 1.0f
            cropY = (srcAspect / dstAspect).coerceIn(0.15f, 1.0f)
        } else {
            cropX = (dstAspect / srcAspect).coerceIn(0.15f, 1.0f)
            cropY = 1.0f
        }

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glUniform1i(uTextureLoc, 0)
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)
        GLES20.glUniform2f(uCropScaleLoc, cropX, cropY)
        GLES20.glUniform1i(uColorProfileLoc, colorProfile.shaderCode)
        GLES20.glUniform1f(uProfileStrengthLoc, profileStrength)
        GLES20.glUniform1i(uOverlayFlagsLoc, overlayFlags)
        GLES20.glUniform1i(uShapeModeLoc, shapeMode)
        GLES20.glUniform1f(uAspectLoc, dstAspect)
        GLES20.glUniform1f(uTimePhaseLoc, timePhase)

        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(aPositionLoc)
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)

        uvBuffer.position(0)
        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, uvBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)
    }

    private fun sampleHistogram(w: Int, h: Int) {
        val sampleW = 48
        val sampleH = 48
        val sx = ((w - sampleW) / 2).coerceAtLeast(0)
        val sy = ((h - sampleH) / 2).coerceAtLeast(0)
        val neededBytes = sampleW * sampleH * 4
        val activeBuf: ByteBuffer = histPixelBuf?.takeIf { it.capacity() >= neededBytes }
            ?: ByteBuffer.allocateDirect(neededBytes).order(ByteOrder.nativeOrder()).also {
                histPixelBuf = it
            }
        activeBuf.clear()
        GLES20.glReadPixels(sx, sy, sampleW, sampleH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, activeBuf)
        val bins = IntArray(32)
        activeBuf.rewind()
        val total = sampleW * sampleH
        for (i in 0 until total) {
            val r = activeBuf.get().toInt() and 0xFF
            val g = activeBuf.get().toInt() and 0xFF
            val b = activeBuf.get().toInt() and 0xFF
            activeBuf.get() // alpha
            val luma = (r * 77 + g * 150 + b * 29) shr 8
            val bin = (luma shr 3).coerceIn(0, 31)
            bins[bin]++
        }
        onHistogramUpdated(bins)
    }

    private fun readCurrentSurfaceBitmap(w: Int, h: Int, meta: SnapshotMetadata?): Bitmap? {
        return try {
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            buf.rewind()
            val rawBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            rawBitmap.copyPixelsFromBuffer(buf)

            // Flip vertically because glReadPixels starts at bottom-left
            val flipMatrix = android.graphics.Matrix().apply { postScale(1f, -1f, w / 2f, h / 2f) }
            val upright = Bitmap.createBitmap(rawBitmap, 0, 0, w, h, flipMatrix, true)
            rawBitmap.recycle()

            if (meta != null && meta.applyLeicaFrame) {
                decorateWithLeicaFrame(upright, meta)
            } else {
                upright
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun decorateWithLeicaFrame(photo: Bitmap, meta: SnapshotMetadata): Bitmap {
        val barH = (photo.height * 0.088f).toInt().coerceAtLeast(92)
        val out = Bitmap.createBitmap(photo.width, photo.height + barH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(photo, 0f, 0f, null)
        photo.recycle()

        val barTop = (out.height - barH).toFloat()
        val padX = out.width * 0.048f

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#141416")
            textSize = barH * 0.27f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#5A5D64")
            textSize = barH * 0.20f
            typeface = Typeface.create("monospace", Typeface.NORMAL)
        }

        val leftTitleY = barTop + barH * 0.44f
        val leftSubY = barTop + barH * 0.76f
        canvas.drawText("XIAOMI 15T PRO", padX, leftTitleY, titlePaint)
        val dateStr = SimpleDateFormat("yyyy.MM.dd  HH:mm:ss", Locale.US).format(Date())
        canvas.drawText("${colorProfile.label.uppercase(Locale.US)}  ·  $dateStr", padX, leftSubY, subPaint)

        // Classic red optical badge + vertical divider + focal/EXIF on the right
        val rightExif = meta.lensLabel
        val rightSub = meta.exposureLabel
        val rightExifW = titlePaint.measureText(rightExif)
        val rightSubW = subPaint.measureText(rightSub)
        val blockW = max(rightExifW, rightSubW)
        val rightEdge = out.width - padX

        canvas.drawText(rightExif, rightEdge - rightExifW, leftTitleY, titlePaint)
        canvas.drawText(rightSub, rightEdge - rightSubW, leftSubY, subPaint)

        val dividerX = rightEdge - blockW - barH * 0.34f
        val divPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D4D7DD")
            strokeWidth = max(2f, barH * 0.025f)
        }
        canvas.drawLine(dividerX, barTop + barH * 0.22f, dividerX, barTop + barH * 0.80f, divPaint)

        val dotR = barH * 0.19f
        val dotCx = dividerX - barH * 0.38f
        val dotCy = barTop + barH * 0.50f
        val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E2001A")
            style = Paint.Style.FILL
        }
        canvas.drawOval(RectF(dotCx - dotR, dotCy - dotR, dotCx + dotR, dotCy + dotR), redPaint)

        val dotTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dotR * 0.82f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("serif", Typeface.BOLD_ITALIC)
        }
        canvas.drawText("15T", dotCx, dotCy + dotR * 0.28f, dotTextPaint)
        return out
    }

    private fun releaseEglSurface(surface: EGLSurface) {
        if (surface !== EGL14.EGL_NO_SURFACE && eglDisplay !== EGL14.EGL_NO_DISPLAY) {
            EGL14.eglDestroySurface(eglDisplay, surface)
        }
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        if (shader == 0) return 0
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }
}
