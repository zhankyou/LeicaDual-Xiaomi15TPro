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

        internal val GL_PIPELINE_LUT_2 = intArrayOf(
            70, 43, 43, 63, 51, 38, 9, 24, 84, 7, 162, 207, 226, 242, 251,
            133, 227, 195, 223, 175, 229, 156, 185, 168, 150, 136, 151, 217, 65, 87
        )

        private val VERTEX_SHADER = """
            // Origin: Pecorine & zhankyou (https://github.com/zhankyou) - Free Open-Source APK
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vRawUv;
            void main() {
                gl_Position = aPosition;
                vRawUv = aTexCoord;
            }
        """.trimIndent()

        private fun buildCameraFragmentShader(samplerName: String): String = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vRawUv;
            uniform samplerExternalOES $samplerName;
            uniform mat4 uTexMatrix;
            uniform vec2 uCropScale;
            uniform int uImageRot;
            uniform int uColorProfile;
            uniform float uProfileStrength;
            uniform float uBeautyStrength;
            uniform float uSuperMoon;
            uniform int uOverlayFlags;
            uniform int uShapeMode;
            uniform float uAspect;
            uniform float uTimePhase;
            uniform float uBorderBoost;

            float calcLuma(vec3 c) {
                return dot(c, vec3(0.299, 0.587, 0.114));
            }

            vec3 sampleCam(vec2 uv) {
                vec2 sUv = (uTexMatrix * vec4(clamp(uv, 0.001, 0.999), 0.0, 1.0)).xy;
                return texture2D($samplerName, sUv).rgb;
            }

            vec3 applySkinBeauty(vec3 center, vec2 cUv, float amount) {
                if (amount <= 0.01) return center;
                float step = 0.0032 * (0.6 + amount * 0.7);
                vec3 s1 = sampleCam(cUv + vec2(step, 0.0));
                vec3 s2 = sampleCam(cUv - vec2(step, 0.0));
                vec3 s3 = sampleCam(cUv + vec2(0.0, step));
                vec3 s4 = sampleCam(cUv - vec2(0.0, step));

                float w1 = exp(-dot(s1 - center, s1 - center) * 34.0);
                float w2 = exp(-dot(s2 - center, s2 - center) * 34.0);
                float w3 = exp(-dot(s3 - center, s3 - center) * 34.0);
                float w4 = exp(-dot(s4 - center, s4 - center) * 34.0);
                float wSum = 1.0 + w1 + w2 + w3 + w4;
                vec3 smoothCol = (center + s1 * w1 + s2 * w2 + s3 * w3 + s4 * w4) / wSum;

                // Broad inclusive YCbCr skin-tone mask (protects eyes, hair & background sharpness)
                float y = calcLuma(center);
                float cb = 0.5 - 0.168736 * center.r - 0.331264 * center.g + 0.5 * center.b;
                float cr = 0.5 + 0.5 * center.r - 0.418688 * center.g - 0.081312 * center.b;
                float skinCb = smoothstep(0.26, 0.34, cb) * (1.0 - smoothstep(0.47, 0.54, cb));
                float skinCr = smoothstep(0.50, 0.55, cr) * (1.0 - smoothstep(0.71, 0.78, cr));
                float skinY = smoothstep(0.14, 0.24, y);
                float skinMask = clamp(skinCb * skinCr * skinY, 0.0, 1.0);

                // Subtle healthy radiance + slight warm glow on skin only
                vec3 radiant = smoothCol * (1.0 + 0.055 * amount) + vec3(0.012, 0.004, 0.002) * amount;
                return clamp(mix(center, radiant, skinMask * amount * 0.88), 0.0, 1.0);
            }

            vec3 applySuperMoon(vec3 center, vec2 cUv) {
                float step = 0.0020;
                vec3 blur = (
                    sampleCam(cUv + vec2(step, 0.0)) +
                    sampleCam(cUv - vec2(step, 0.0)) +
                    sampleCam(cUv + vec2(0.0, step)) +
                    sampleCam(cUv - vec2(0.0, step))
                ) * 0.25;
                float luma = calcLuma(center);
                float skyMask = smoothstep(0.035, 0.15, luma);
                vec3 detail = center + (center - blur) * (0.95 * smoothstep(0.12, 0.40, luma));
                vec3 clean = clamp(detail * skyMask, 0.0, 1.0);
                // Slight crisp neutral-silver lunar contrast curve
                return clamp(mix(clean, smoothstep(0.02, 0.98, clean), 0.28), 0.0, 1.0);
            }

            vec3 applyLeicaProfile(vec3 col, vec2 uv, int profile, float strength) {
                vec3 res = col;
                vec2 d = uv - vec2(0.5);
                float distSq = dot(d, d);

                if (profile == 1) {
                    // Leica Vibrant
                    vec3 curved = smoothstep(-0.03, 1.02, col);
                    curved = mix(col, curved * curved * (3.0 - 2.0 * curved), 0.42);
                    float curLuma = calcLuma(curved);
                    vec3 sat = mix(vec3(curLuma), curved, 1.24);
                    sat.r *= 1.03;
                    sat.b *= 1.02;
                    float vig = 1.0 - distSq * 0.26;
                    res = clamp(sat * vig, 0.0, 1.0);
                } else if (profile == 2) {
                    // Leica Authentic
                    vec3 shadowCurve = pow(clamp(col, 0.0, 1.0), vec3(1.12));
                    shadowCurve = shadowCurve / (shadowCurve + vec3(0.14)) * 1.14;
                    float curLuma = calcLuma(shadowCurve);
                    vec3 muted = mix(vec3(curLuma), shadowCurve, 0.90);
                    muted.r *= 1.035;
                    muted.g *= 1.005;
                    muted.b *= 0.965;
                    float vig = 1.0 - distSq * 0.58;
                    res = clamp(muted * vig, 0.0, 1.0);
                } else if (profile == 3) {
                    // Leica Monochrome HC
                    float bw = dot(col, vec3(0.36, 0.53, 0.11));
                    float contrast = smoothstep(0.04, 0.96, bw);
                    contrast = mix(bw, contrast * contrast * (3.0 - 2.0 * contrast), 0.55);
                    float vig = 1.0 - distSq * 0.42;
                    res = vec3(clamp(contrast * vig, 0.0, 1.0));
                } else if (profile == 4) {
                    // Cinema Flat Log
                    vec3 lifted = log(1.0 + col * 9.0) / log(10.0);
                    lifted = mix(vec3(0.07), vec3(0.92), lifted);
                    float curLuma = calcLuma(lifted);
                    res = clamp(mix(vec3(curLuma), lifted, 0.78), 0.0, 1.0);
                } else if (profile == 5) {
                    // Leica Sepia Cine
                    float bw = dot(col, vec3(0.32, 0.55, 0.13));
                    float c = smoothstep(0.03, 0.97, bw);
                    vec3 sepia = vec3(c * 1.10, c * 0.95, c * 0.76);
                    float vig = 1.0 - distSq * 0.48;
                    res = clamp(sepia * vig, 0.0, 1.0);
                } else if (profile == 6) {
                    // Leica Blue Nocturnal
                    float curLuma = calcLuma(col);
                    vec3 cool = mix(vec3(curLuma), col, 0.94);
                    cool.r *= 0.91;
                    cool.g *= 0.99;
                    cool.b *= 1.12;
                    cool = pow(clamp(cool, 0.0, 1.0), vec3(1.06));
                    float vig = 1.0 - distSq * 0.40;
                    res = clamp(cool * vig, 0.0, 1.0);
                } else if (profile == 7) {
                    // Normal Vivid Natural (clean, no heavy vignette)
                    float curLuma = calcLuma(col);
                    vec3 sat = mix(vec3(curLuma), col, 1.28);
                    res = clamp(mix(sat, smoothstep(0.01, 0.99, sat), 0.18), 0.0, 1.0);
                } else if (profile == 8) {
                    // Normal Warm Gold
                    vec3 warm = col;
                    warm.r *= 1.09;
                    warm.g *= 1.03;
                    warm.b *= 0.89;
                    float curLuma = calcLuma(warm);
                    res = clamp(mix(vec3(curLuma), warm, 1.10), 0.0, 1.0);
                } else if (profile == 9) {
                    // Normal Cool Nordic
                    vec3 cool = col;
                    cool.r *= 0.93;
                    cool.g *= 1.01;
                    cool.b *= 1.11;
                    res = clamp(mix(cool, smoothstep(0.02, 0.98, cool), 0.16), 0.0, 1.0);
                } else if (profile == 10) {
                    // Cinema Teal & Orange
                    float l = calcLuma(col);
                    vec3 shadowTint = vec3(0.0, 0.09, 0.13) * (1.0 - smoothstep(0.0, 0.55, l));
                    vec3 hiTint = vec3(0.11, 0.04, -0.05) * smoothstep(0.35, 0.95, l);
                    vec3 graded = col + shadowTint + hiTint;
                    float gLuma = calcLuma(graded);
                    graded = mix(vec3(gLuma), graded, 1.16);
                    float vig = 1.0 - distSq * 0.24;
                    res = clamp(graded * vig, 0.0, 1.0);
                }
                return mix(col, res, clamp(strength, 0.0, 1.0));
            }

            void main() {
                float borderMix = 0.0;
                vec3 borderColor = vec3(1.0);

                if (uShapeMode == 1) {
                    vec2 p = (vRawUv - vec2(0.5)) * vec2(uAspect, 1.0);
                    float r = length(p);
                    float maxR = 0.485 * min(uAspect, 1.0);
                    if (r > maxR) discard;
                    if (r > maxR - 0.022) {
                        borderMix = clamp(0.85 + uBorderBoost * 0.15, 0.0, 1.0);
                        borderColor = mix(vec3(0.96, 0.97, 1.0), vec3(0.886, 0.0, 0.102), 0.55);
                    }
                } else if (uShapeMode == 2 || uShapeMode == 3) {
                    vec2 halfSize = vec2(0.5 * uAspect, 0.5);
                    vec2 p = abs((vRawUv - vec2(0.5)) * vec2(uAspect, 1.0));
                    float cornerR = 0.085;
                    vec2 q = p - (halfSize - vec2(cornerR));
                    float dist = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - cornerR;
                    if (dist > 0.0) discard;
                    float bThick = (uShapeMode == 3) ? 0.024 : 0.014;
                    if (dist > -bThick) {
                        borderMix = clamp(0.75 + uBorderBoost * 0.25, 0.0, 1.0);
                        borderColor = vec3(1.0, 1.0, 1.0);
                    }
                }

                vec2 dUv = vRawUv - vec2(0.5);
                vec2 rotD;
                if (uImageRot == 90) {
                    rotD = vec2(dUv.y, -dUv.x);
                } else if (uImageRot == 270) {
                    rotD = vec2(-dUv.y, dUv.x);
                } else if (uImageRot == 180) {
                    rotD = vec2(-dUv.x, -dUv.y);
                } else {
                    rotD = dUv;
                }
                vec2 centeredUv = rotD * uCropScale + vec2(0.5);
                vec3 color = sampleCam(centeredUv);

                if (uBeautyStrength > 0.01) {
                    color = applySkinBeauty(color, centeredUv, uBeautyStrength);
                }
                if (uSuperMoon > 0.5) {
                    color = applySuperMoon(color, centeredUv);
                }
                color = applyLeicaProfile(color, vRawUv, uColorProfile, uProfileStrength);

                if (uOverlayFlags > 0) {
                    float luma = calcLuma(color);
                    if (uOverlayFlags == 1 || uOverlayFlags == 3) {
                        if (luma > 0.93) {
                            float stripe = mod((gl_FragCoord.x + gl_FragCoord.y) * 0.18 + uTimePhase, 2.0);
                            if (stripe < 1.0) {
                                color = mix(color, vec3(1.0, 0.18, 0.0), 0.72);
                            }
                        }
                    }
                    if (uOverlayFlags == 2 || uOverlayFlags == 3) {
                        vec2 stepUv = (uTexMatrix * vec4(centeredUv + vec2(0.0025, 0.0025), 0.0, 1.0)).xy;
                        float neighborLuma = calcLuma(texture2D($samplerName, stepUv).rgb);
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

        private fun buildFallbackCameraFragmentShader(samplerName: String): String = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vRawUv;
            uniform samplerExternalOES $samplerName;
            uniform mat4 uTexMatrix;
            uniform vec2 uCropScale;
            uniform int uImageRot;
            void main() {
                vec2 dUv = vRawUv - vec2(0.5);
                vec2 rotD;
                if (uImageRot == 90) {
                    rotD = vec2(dUv.y, -dUv.x);
                } else if (uImageRot == 270) {
                    rotD = vec2(-dUv.y, dUv.x);
                } else if (uImageRot == 180) {
                    rotD = vec2(-dUv.x, -dUv.y);
                } else {
                    rotD = dUv;
                }
                vec2 centeredUv = rotD * uCropScale + vec2(0.5);
                vec2 sampledUv = (uTexMatrix * vec4(clamp(centeredUv, 0.001, 0.999), 0.0, 1.0)).xy;
                gl_FragColor = texture2D($samplerName, sampledUv);
            }
        """.trimIndent()

        // 9-tap separable Gaussian blur shader for 1/4-res Liquid Glass backdrop
        private val BLUR_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vRawUv;
            uniform sampler2D uInputTex;
            uniform vec2 uTexelDir;
            void main() {
                vec3 sum = texture2D(uInputTex, vRawUv).rgb * 0.227027;
                sum += texture2D(uInputTex, clamp(vRawUv + uTexelDir * 1.384615, 0.002, 0.998)).rgb * 0.316216;
                sum += texture2D(uInputTex, clamp(vRawUv - uTexelDir * 1.384615, 0.002, 0.998)).rgb * 0.316216;
                sum += texture2D(uInputTex, clamp(vRawUv + uTexelDir * 3.230769, 0.002, 0.998)).rgb * 0.070270;
                sum += texture2D(uInputTex, clamp(vRawUv - uTexelDir * 3.230769, 0.002, 0.998)).rgb * 0.070270;
                gl_FragColor = vec4(sum, 1.0);
            }
        """.trimIndent()

        // Real-time Liquid Glass composite shader (preview-only):
        // blur(14px) + saturate(175%) + optical bevel refraction + subtle edge dispersion + specular white rim
        private val LIQUID_GLASS_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vRawUv;
            uniform sampler2D uSceneTex;
            uniform sampler2D uBlurTex;
            uniform vec2 uResolution;
            uniform vec4 uGlassRect0;
            uniform vec2 uGlassStyle0;
            uniform vec4 uGlassRect1;
            uniform vec2 uGlassStyle1;
            uniform vec4 uGlassRect2;
            uniform vec2 uGlassStyle2;
            uniform vec4 uGlassRect3;
            uniform vec2 uGlassStyle3;

            float sdRoundedBox(vec2 p, vec2 b, float r) {
                vec2 q = abs(p) - b + vec2(r);
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }

            vec2 calcBoxNormal(vec2 p, vec2 b, float r) {
                float e = 1.6;
                vec2 g = vec2(
                    sdRoundedBox(p + vec2(e, 0.0), b, r) - sdRoundedBox(p - vec2(e, 0.0), b, r),
                    sdRoundedBox(p + vec2(0.0, e), b, r) - sdRoundedBox(p - vec2(0.0, e), b, r)
                );
                float len = length(g);
                return (len > 0.0001) ? (g / len) : vec2(0.0, 1.0);
            }

            vec3 applyLiquidGlass(vec3 baseCol, vec2 fragPx, vec4 rect, vec2 style) {
                if (style.y <= 0.01) return baseCol;
                vec2 p = fragPx - rect.xy;
                float d = sdRoundedBox(p, rect.zw, style.x);
                float mask = (1.0 - smoothstep(-0.8, 0.8, d)) * style.y;
                if (mask <= 0.001) return baseCol;

                vec2 n = calcBoxNormal(p, rect.zw, style.x);
                float bevel = smoothstep(-16.0, 0.0, d);
                vec2 refrShift = -n * (bevel * bevel) * (8.0 / uResolution);
                vec2 baseUv = clamp(vRawUv + refrShift, 0.002, 0.998);

                vec2 disp = n * (bevel * 1.15 / uResolution);
                vec3 blurCol = vec3(
                    texture2D(uBlurTex, clamp(baseUv + disp, 0.002, 0.998)).r,
                    texture2D(uBlurTex, baseUv).g,
                    texture2D(uBlurTex, clamp(baseUv - disp, 0.002, 0.998)).b
                );

                float luma = dot(blurCol, vec3(0.299, 0.587, 0.114));
                vec3 vivid = clamp(mix(vec3(luma), blurCol, 1.75), 0.0, 1.0);
                float adaptiveDark = mix(0.26, 0.48, smoothstep(0.42, 0.86, luma));
                vec3 glass = mix(vivid, vec3(0.05, 0.06, 0.09), adaptiveDark);

                float normY = clamp(p.y / max(rect.w, 1.0), -1.0, 1.0);
                glass += vec3(pow(clamp(normY, 0.0, 1.0), 2.1) * 0.13);

                float rimBand = smoothstep(-2.4, -0.4, d) * (1.0 - smoothstep(-0.4, 0.7, d));
                float rimStrength = mix(0.20, 0.62, clamp(n.y * 0.5 + 0.5, 0.0, 1.0));
                glass = mix(glass, vec3(1.0), rimBand * rimStrength);

                return mix(baseCol, glass, mask);
            }

            void main() {
                vec2 fragPx = vRawUv * uResolution;
                vec3 col = texture2D(uSceneTex, vRawUv).rgb;
                col = applyLiquidGlass(col, fragPx, uGlassRect0, uGlassStyle0);
                col = applyLiquidGlass(col, fragPx, uGlassRect1, uGlassStyle1);
                col = applyLiquidGlass(col, fragPx, uGlassRect2, uGlassStyle2);
                col = applyLiquidGlass(col, fragPx, uGlassRect3, uGlassStyle3);
                gl_FragColor = vec4(col, 1.0);
            }
        """.trimIndent()
    }

    private class CameraProgram(
        val programId: Int,
        val textureUnitIndex: Int,
        val aPositionLoc: Int,
        val aTexCoordLoc: Int,
        val uTextureLoc: Int,
        val uTexMatrixLoc: Int,
        val uCropScaleLoc: Int,
        val uImageRotLoc: Int,
        val uColorProfileLoc: Int,
        val uProfileStrengthLoc: Int,
        val uBeautyStrengthLoc: Int,
        val uSuperMoonLoc: Int,
        val uOverlayFlagsLoc: Int,
        val uShapeModeLoc: Int,
        val uAspectLoc: Int,
        val uTimePhaseLoc: Int,
        val uBorderBoostLoc: Int
    )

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
    private var combinedRecW: Int = 1080
    private var combinedRecH: Int = 1920
    private var separateRecW: Int = 1080
    private var separateRecH: Int = 1920
    private var combinedBufferRotDeg: Int = 0
    private var sepABufferRotDeg: Int = 0
    private var sepBBufferRotDeg: Int = 0
    private var recordingEpochNs: Long = 0L
    private var lastCombinedPtsNs: Long = -1L
    private var lastSepAPtsNs: Long = -1L
    private var lastSepBPtsNs: Long = -1L

    private var programCamA: CameraProgram? = null
    private var programCamB: CameraProgram? = null

    // Liquid Glass preview post-processing resources
    private var blurProgramId: Int = 0
    private var blurPosLoc: Int = 0
    private var blurUvLoc: Int = 0
    private var blurTexLoc: Int = 0
    private var blurDirLoc: Int = 0

    private var glassProgramId: Int = 0
    private var glassPosLoc: Int = 0
    private var glassUvLoc: Int = 0
    private var glassSceneTexLoc: Int = 0
    private var glassBlurTexLoc: Int = 0
    private var glassResLoc: Int = 0
    private val glassRectLocs = IntArray(4)
    private val glassStyleLocs = IntArray(4)

    private var sceneFboId: Int = 0
    private var sceneTexId: Int = 0
    private var blurHFboId: Int = 0
    private var blurHTexId: Int = 0
    private var blurVFboId: Int = 0
    private var blurVTexId: Int = 0
    private var fboAllocatedW: Int = 0
    private var fboAllocatedH: Int = 0
    @Volatile var isGlassBackdropActive: Boolean = false
        private set

    // 4 synchronized Liquid Glass slots: each slot = [cx, cyGl, halfW, halfH, radiusPx, alpha]
    private val glassSlots = FloatArray(4 * 6)
    private val glassLock = Any()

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
    @Volatile var camAFrameCount: Long = 0L
        private set
    @Volatile var camBFrameCount: Long = 0L
        private set
    @Volatile private var pendingUpdateA: Boolean = false
    @Volatile private var pendingUpdateB: Boolean = false
    private var lastCompositeRenderNs: Long = 0L

    // Render state
    @Volatile var dualActive: Boolean = true
    @Volatile var swapCameras: Boolean = false
    @Volatile var layoutMode: DualLayoutMode = DualLayoutMode.PIP
    @Volatile var pipShape: PipShape = PipShape.ROUNDED_RECT
    @Volatile var colorProfile: LeicaColorProfile = LeicaColorProfile.LEICA_VIBRANT
    @Volatile var profileStrength: Float = 1.0f
    @Volatile var beautyStrength: Float = 0f
    @Volatile var beautyTarget: BeautyTarget = BeautyTarget.FRONT_ONLY
    @Volatile var camAIsFront: Boolean = false
    @Volatile var camBIsFront: Boolean = true
    @Volatile var deviceOrientationDegrees: Int = 90
    @Volatile var superMoonMode: Boolean = false
    @Volatile var zebrasEnabled: Boolean = false
    @Volatile var focusPeakingEnabled: Boolean = false
    @Volatile var histogramEnabled: Boolean = false
    @Volatile var pipHighlightBoost: Float = 0f

    // Safe top-right default PiP position matching v2.0 spatial map
    @Volatile var pipNormX: Float = 0.79f
    @Volatile var pipNormY: Float = 0.25f
    @Volatile var pipScale: Float = 0.30f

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
        val exposureLabel: String,
        val brandTitle: String = "XIAOMI 15T PRO",
        val badgeText: String = "15T"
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

    fun setGlassRegion(
        slot: Int,
        cxPx: Float,
        cyFromTopPx: Float,
        halfWPx: Float,
        halfHPx: Float,
        radiusPx: Float,
        alpha: Float
    ) {
        if (slot !in 0..3) return
        synchronized(glassLock) {
            val base = slot * 6
            glassSlots[base] = cxPx
            glassSlots[base + 1] = cyFromTopPx
            glassSlots[base + 2] = halfWPx
            glassSlots[base + 3] = halfHPx
            glassSlots[base + 4] = radiusPx
            glassSlots[base + 5] = alpha.coerceIn(0f, 1f)
        }
    }

    fun clearGlassRegion(slot: Int) {
        setGlassRegion(slot, 0f, 0f, 0f, 0f, 0f, 0f)
    }

    fun updateStreamBufferSizes(camAW: Int, camAH: Int, camBW: Int, camBH: Int) {
        glHandler?.post {
            camASurfaceTexture?.setDefaultBufferSize(camAW, camAH)
            camBSurfaceTexture?.setDefaultBufferSize(camBW, camBH)
            camAStreamAspect = min(camAW, camAH).toFloat() / max(camAW, camAH).toFloat()
            camBStreamAspect = min(camBW, camBH).toFloat() / max(camBW, camBH).toFloat()
        }
    }

    fun resetFrameFlags(resetA: Boolean, resetB: Boolean) {
        if (resetA) {
            hasCamAFrame = false
            pendingUpdateA = false
            camAFrameCount = 0L
        }
        if (resetB) {
            hasCamBFrame = false
            pendingUpdateB = false
            camBFrameCount = 0L
        }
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
                ensureLiquidGlassFbos(previewWidth, previewHeight)
                renderTargetsInternal(didUpdateA = false, didUpdateB = false, forcePreview = true)
            } catch (_: Throwable) {
            }
        }
    }

    fun updatePreviewSize(width: Int, height: Int) {
        glHandler?.post {
            previewWidth = width.coerceAtLeast(2)
            previewHeight = height.coerceAtLeast(2)
            makeDummyCurrent()
            ensureLiquidGlassFbos(previewWidth, previewHeight)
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

    fun attachRecorderSurfaces(
        combinedSurface: Surface?,
        combinedW: Int,
        combinedH: Int,
        surfaceA: Surface?,
        surfaceB: Surface?,
        separateW: Int,
        separateH: Int,
        recordingEpochNs: Long = System.nanoTime(),
        combinedBufferRotDeg: Int = 0,
        sepABufferRotDeg: Int = 0,
        sepBBufferRotDeg: Int = 0,
        onAttached: () -> Unit
    ) {
        glHandler?.post {
            makeDummyCurrent()
            releaseEglSurface(combinedRecSurface)
            releaseEglSurface(separateRecASurface)
            releaseEglSurface(separateRecBSurface)
            combinedRecSurface = EGL14.EGL_NO_SURFACE
            separateRecASurface = EGL14.EGL_NO_SURFACE
            separateRecBSurface = EGL14.EGL_NO_SURFACE

            combinedRecW = combinedW
            combinedRecH = combinedH
            separateRecW = separateW
            separateRecH = separateH
            this.combinedBufferRotDeg = combinedBufferRotDeg
            this.sepABufferRotDeg = sepABufferRotDeg
            this.sepBBufferRotDeg = sepBBufferRotDeg
            this.recordingEpochNs = recordingEpochNs
            lastCombinedPtsNs = -1L
            lastSepAPtsNs = -1L
            lastSepBPtsNs = -1L

            if (combinedSurface != null) {
                combinedRecSurface = EGL14.eglCreateWindowSurface(
                    eglDisplay,
                    eglConfig,
                    combinedSurface,
                    intArrayOf(EGL14.EGL_NONE),
                    0
                )
            }
            if (surfaceA != null) {
                separateRecASurface = EGL14.eglCreateWindowSurface(
                    eglDisplay,
                    eglConfig,
                    surfaceA,
                    intArrayOf(EGL14.EGL_NONE),
                    0
                )
            }
            if (surfaceB != null) {
                separateRecBSurface = EGL14.eglCreateWindowSurface(
                    eglDisplay,
                    eglConfig,
                    surfaceB,
                    intArrayOf(EGL14.EGL_NONE),
                    0
                )
            }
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
            combinedBufferRotDeg = 0
            sepABufferRotDeg = 0
            sepBBufferRotDeg = 0
            onDetached?.invoke()
        }
    }

    fun requestSnapshot(meta: SnapshotMetadata, callback: (Bitmap?) -> Unit) {
        pendingSnapshotMeta = meta
        pendingSnapshotCallback = callback
        glHandler?.post {
            renderTargetsInternal(didUpdateA = false, didUpdateB = false, forcePreview = true)
        }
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

            releaseLiquidGlassFbos()

            camASurface?.release()
            camBSurface?.release()
            camASurfaceTexture?.release()
            camBSurfaceTexture?.release()

            programCamA?.let { if (it.programId != 0) GLES20.glDeleteProgram(it.programId) }
            programCamB?.let { if (it.programId != 0) GLES20.glDeleteProgram(it.programId) }
            if (blurProgramId != 0) GLES20.glDeleteProgram(blurProgramId)
            if (glassProgramId != 0) GLES20.glDeleteProgram(glassProgramId)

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

        // Dedicated program & dedicated texture unit per camera (0 -> Cam A, 1 -> Cam B)
        programCamA = buildCameraProgram("uTextureA", textureUnitIndex = 0)
        programCamB = buildCameraProgram("uTextureB", textureUnitIndex = 1)

        initLiquidGlassPrograms()

        val textures = IntArray(2)
        GLES20.glGenTextures(2, textures, 0)
        camATexId = textures[0]
        camBTexId = textures[1]

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camATexId)
        configureExternalTextureParams()

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camBTexId)
        configureExternalTextureParams()

        val stA = SurfaceTexture(camATexId)
        stA.setDefaultBufferSize(1920, 1080)
        stA.setOnFrameAvailableListener({
            pendingUpdateA = true
            drainPendingAndRender()
        }, glHandler)

        val stB = SurfaceTexture(camBTexId)
        stB.setDefaultBufferSize(1920, 1080)
        stB.setOnFrameAvailableListener({
            pendingUpdateB = true
            drainPendingAndRender()
        }, glHandler)

        camASurfaceTexture = stA
        camBSurfaceTexture = stB
        camASurface = Surface(stA)
        camBSurface = Surface(stB)
    }

    private fun configureExternalTextureParams() {
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun buildCameraProgram(samplerName: String, textureUnitIndex: Int): CameraProgram {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        var fs = compileShader(GLES20.GL_FRAGMENT_SHADER, buildCameraFragmentShader(samplerName))
        if (fs == 0) {
            fs = compileShader(GLES20.GL_FRAGMENT_SHADER, buildFallbackCameraFragmentShader(samplerName))
        }
        var pid = linkProgram(vs, fs)
        if (pid == 0) {
            val fallbackFs = compileShader(GLES20.GL_FRAGMENT_SHADER, buildFallbackCameraFragmentShader(samplerName))
            pid = linkProgram(vs, fallbackFs)
        }
        return CameraProgram(
            programId = pid,
            textureUnitIndex = textureUnitIndex,
            aPositionLoc = GLES20.glGetAttribLocation(pid, "aPosition"),
            aTexCoordLoc = GLES20.glGetAttribLocation(pid, "aTexCoord"),
            uTextureLoc = GLES20.glGetUniformLocation(pid, samplerName),
            uTexMatrixLoc = GLES20.glGetUniformLocation(pid, "uTexMatrix"),
            uCropScaleLoc = GLES20.glGetUniformLocation(pid, "uCropScale"),
            uImageRotLoc = GLES20.glGetUniformLocation(pid, "uImageRot"),
            uColorProfileLoc = GLES20.glGetUniformLocation(pid, "uColorProfile"),
            uProfileStrengthLoc = GLES20.glGetUniformLocation(pid, "uProfileStrength"),
            uBeautyStrengthLoc = GLES20.glGetUniformLocation(pid, "uBeautyStrength"),
            uSuperMoonLoc = GLES20.glGetUniformLocation(pid, "uSuperMoon"),
            uOverlayFlagsLoc = GLES20.glGetUniformLocation(pid, "uOverlayFlags"),
            uShapeModeLoc = GLES20.glGetUniformLocation(pid, "uShapeMode"),
            uAspectLoc = GLES20.glGetUniformLocation(pid, "uAspect"),
            uTimePhaseLoc = GLES20.glGetUniformLocation(pid, "uTimePhase"),
            uBorderBoostLoc = GLES20.glGetUniformLocation(pid, "uBorderBoost")
        )
    }

    private fun initLiquidGlassPrograms() {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val blurFs = compileShader(GLES20.GL_FRAGMENT_SHADER, BLUR_FRAGMENT_SHADER)
        blurProgramId = linkProgram(vs, blurFs)
        if (blurProgramId != 0) {
            blurPosLoc = GLES20.glGetAttribLocation(blurProgramId, "aPosition")
            blurUvLoc = GLES20.glGetAttribLocation(blurProgramId, "aTexCoord")
            blurTexLoc = GLES20.glGetUniformLocation(blurProgramId, "uInputTex")
            blurDirLoc = GLES20.glGetUniformLocation(blurProgramId, "uTexelDir")
        }

        val glassFs = compileShader(GLES20.GL_FRAGMENT_SHADER, LIQUID_GLASS_FRAGMENT_SHADER)
        glassProgramId = linkProgram(vs, glassFs)
        if (glassProgramId != 0) {
            glassPosLoc = GLES20.glGetAttribLocation(glassProgramId, "aPosition")
            glassUvLoc = GLES20.glGetAttribLocation(glassProgramId, "aTexCoord")
            glassSceneTexLoc = GLES20.glGetUniformLocation(glassProgramId, "uSceneTex")
            glassBlurTexLoc = GLES20.glGetUniformLocation(glassProgramId, "uBlurTex")
            glassResLoc = GLES20.glGetUniformLocation(glassProgramId, "uResolution")
            for (i in 0 until 4) {
                glassRectLocs[i] = GLES20.glGetUniformLocation(glassProgramId, "uGlassRect$i")
                glassStyleLocs[i] = GLES20.glGetUniformLocation(glassProgramId, "uGlassStyle$i")
            }
        }
    }

    private fun ensureLiquidGlassFbos(w: Int, h: Int) {
        if (blurProgramId == 0 || glassProgramId == 0 || w < 64 || h < 64) {
            isGlassBackdropActive = false
            return
        }
        if (fboAllocatedW == w && fboAllocatedH == h && sceneFboId != 0) return

        releaseLiquidGlassFbos()
        try {
            val bw = (w / 4).coerceAtLeast(32)
            val bh = (h / 4).coerceAtLeast(32)

            val scenePair = createColorFbo(w, h)
            val blurHPair = createColorFbo(bw, bh)
            val blurVPair = createColorFbo(bw, bh)

            if (scenePair != null && blurHPair != null && blurVPair != null) {
                sceneFboId = scenePair.first
                sceneTexId = scenePair.second
                blurHFboId = blurHPair.first
                blurHTexId = blurHPair.second
                blurVFboId = blurVPair.first
                blurVTexId = blurVPair.second
                fboAllocatedW = w
                fboAllocatedH = h
                isGlassBackdropActive = true
            } else {
                releaseLiquidGlassFbos()
                isGlassBackdropActive = false
            }
        } catch (_: Throwable) {
            releaseLiquidGlassFbos()
            isGlassBackdropActive = false
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    private fun createColorFbo(w: Int, h: Int): Pair<Int, Int>? {
        val fbos = IntArray(1)
        val texs = IntArray(1)
        GLES20.glGenFramebuffers(1, fbos, 0)
        GLES20.glGenTextures(1, texs, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texs[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbos[0])
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, texs[0], 0
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return if (status == GLES20.GL_FRAMEBUFFER_COMPLETE) {
            fbos[0] to texs[0]
        } else {
            GLES20.glDeleteFramebuffers(1, fbos, 0)
            GLES20.glDeleteTextures(1, texs, 0)
            null
        }
    }

    private fun releaseLiquidGlassFbos() {
        val fbos = intArrayOf(sceneFboId, blurHFboId, blurVFboId)
        val texs = intArrayOf(sceneTexId, blurHTexId, blurVTexId)
        for (f in fbos) if (f != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(f), 0)
        for (t in texs) if (t != 0) GLES20.glDeleteTextures(1, intArrayOf(t), 0)
        sceneFboId = 0; sceneTexId = 0
        blurHFboId = 0; blurHTexId = 0
        blurVFboId = 0; blurVTexId = 0
        fboAllocatedW = 0; fboAllocatedH = 0
        isGlassBackdropActive = false
    }

    private fun drainPendingAndRender() {
        if (eglDisplay === EGL14.EGL_NO_DISPLAY) return
        var didA = false
        var didB = false

        // Always update each SurfaceTexture on its own dedicated texture unit & dummy context
        if (pendingUpdateA) {
            pendingUpdateA = false
            try {
                makeDummyCurrent()
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                camASurfaceTexture?.let { stA ->
                    stA.updateTexImage()
                    stA.getTransformMatrix(camAMatrix)
                    hasCamAFrame = true
                    camAFrameCount++
                    didA = true
                }
            } catch (_: Throwable) {
            }
        }

        if (pendingUpdateB) {
            pendingUpdateB = false
            try {
                makeDummyCurrent()
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                camBSurfaceTexture?.let { stB ->
                    stB.updateTexImage()
                    stB.getTransformMatrix(camBMatrix)
                    hasCamBFrame = true
                    camBFrameCount++
                    didB = true
                }
            } catch (_: Throwable) {
            }
        }

        if (didA || didB) {
            renderTargetsInternal(didUpdateA = didA, didUpdateB = didB, forcePreview = false)
        }
    }

    private fun renderTargetsInternal(didUpdateA: Boolean, didUpdateB: Boolean, forcePreview: Boolean) {
        if (eglDisplay === EGL14.EGL_NO_DISPLAY) return
        if (!hasCamAFrame && !hasCamBFrame) return

        timePhase = (timePhase + 0.16f) % 200f
        val nowNs = System.nanoTime()
        val relPtsNs = if (recordingEpochNs > 0L) (nowNs - recordingEpochNs).coerceAtLeast(0L) else nowNs

        val shouldRenderEncoderComposite = didUpdateA ||
            !hasCamAFrame ||
            (didUpdateB && (nowNs - lastCompositeRenderNs) > 42_000_000L)
        val shouldRenderPreview = forcePreview || shouldRenderEncoderComposite

        // 1. PRIORITY: Render Combined MP4/WebM encoder surface FIRST (100% clean, 0-based monotonic wall-clock PTS)
        if (shouldRenderEncoderComposite && combinedRecSurface !== EGL14.EGL_NO_SURFACE) {
            val pts = if (relPtsNs <= lastCombinedPtsNs) lastCombinedPtsNs + 1_000_000L else relPtsNs
            if (EGL14.eglMakeCurrent(eglDisplay, combinedRecSurface, combinedRecSurface, eglContext)) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                val combRot = if (!dualActive && camAIsFront) {
                    (Xiaomi15TProOptics.computeFrontVerticalRotationDeg(deviceOrientationDegrees) + combinedBufferRotDeg) % 360
                } else {
                    combinedBufferRotDeg
                }
                drawCompositeScene(combinedRecW, combinedRecH, overlayFlags = 0, baseImageRotDeg = combRot)
                EGLExt.eglPresentationTimeANDROID(eglDisplay, combinedRecSurface, pts)
                EGL14.eglSwapBuffers(eglDisplay, combinedRecSurface)
                lastCombinedPtsNs = pts
            }
        }

        // 2. PRIORITY: Render Separate Cam A (Rear) MP4/WebM surface — STRICTLY ONLY from Cam A (GL_TEXTURE0 / programCamA)
        if (didUpdateA && separateRecASurface !== EGL14.EGL_NO_SURFACE && hasCamAFrame) {
            val ptsA = if (relPtsNs <= lastSepAPtsNs) lastSepAPtsNs + 1_000_000L else relPtsNs
            if (EGL14.eglMakeCurrent(eglDisplay, separateRecASurface, separateRecASurface, eglContext)) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glViewport(0, 0, separateRecW, separateRecH)
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                val rotA = if (camAIsFront) {
                    (Xiaomi15TProOptics.computeFrontVerticalRotationDeg(deviceOrientationDegrees) + sepABufferRotDeg) % 360
                } else {
                    sepABufferRotDeg
                }
                drawCameraSourceQuad(
                    isCamB = false,
                    vpW = separateRecW,
                    vpH = separateRecH,
                    overlayFlags = 0,
                    shapeMode = 0,
                    imageRotDeg = rotA
                )
                EGLExt.eglPresentationTimeANDROID(eglDisplay, separateRecASurface, ptsA)
                EGL14.eglSwapBuffers(eglDisplay, separateRecASurface)
                lastSepAPtsNs = ptsA
            }
        }

        // 3. PRIORITY: Render Separate Cam B (Front / 2nd Rear) MP4/WebM surface — STRICTLY ONLY from Cam B (GL_TEXTURE1 / programCamB)
        // When Cam B is the Front Camera, counter-rotate in GL so it ALWAYS records vertical 9:16 upright even when phone is horizontal left or right!
        if (didUpdateB && separateRecBSurface !== EGL14.EGL_NO_SURFACE && hasCamBFrame) {
            val ptsB = if (relPtsNs <= lastSepBPtsNs) lastSepBPtsNs + 1_000_000L else relPtsNs
            if (EGL14.eglMakeCurrent(eglDisplay, separateRecBSurface, separateRecBSurface, eglContext)) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glViewport(0, 0, separateRecW, separateRecH)
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                val rotB = if (camBIsFront) {
                    (Xiaomi15TProOptics.computeFrontVerticalRotationDeg(deviceOrientationDegrees) + sepBBufferRotDeg) % 360
                } else {
                    sepBBufferRotDeg
                }
                drawCameraSourceQuad(
                    isCamB = true,
                    vpW = separateRecW,
                    vpH = separateRecH,
                    overlayFlags = 0,
                    shapeMode = 0,
                    imageRotDeg = rotB
                )
                EGLExt.eglPresentationTimeANDROID(eglDisplay, separateRecBSurface, ptsB)
                EGL14.eglSwapBuffers(eglDisplay, separateRecBSurface)
                lastSepBPtsNs = ptsB
            }
        }

        // 4. Render Live Preview (with real-time Liquid Glass 3-pass blur + refraction) AFTER encoder surfaces
        if (shouldRenderPreview && previewEglSurface !== EGL14.EGL_NO_SURFACE) {
            lastCompositeRenderNs = nowNs
            if (EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)) {
                val flags = (if (zebrasEnabled) 1 else 0) or (if (focusPeakingEnabled) 2 else 0)

                val snapCb = pendingSnapshotCallback
                if (snapCb != null) {
                    pendingSnapshotCallback = null
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                    val isSingleFront = !dualActive && camAIsFront
                    if (isSingleFront) {
                        val snapRot = Xiaomi15TProOptics.computeFrontVerticalRotationDeg(deviceOrientationDegrees)
                        drawCompositeScene(previewWidth, previewHeight, overlayFlags = 0, baseImageRotDeg = snapRot)
                        GLES20.glFinish()
                        val bmp = readCurrentSurfaceBitmap(previewWidth, previewHeight, pendingSnapshotMeta, bitmapPostRotateDeg = 0)
                        snapCb(bmp)
                    } else {
                        drawCompositeScene(previewWidth, previewHeight, overlayFlags = 0, baseImageRotDeg = 0)
                        GLES20.glFinish()
                        val postRot = when (deviceOrientationDegrees) {
                            0 -> 270
                            180 -> 90
                            270 -> 180
                            else -> 0
                        }
                        val bmp = readCurrentSurfaceBitmap(previewWidth, previewHeight, pendingSnapshotMeta, bitmapPostRotateDeg = postRot)
                        snapCb(bmp)
                    }
                }

                if (isGlassBackdropActive && sceneFboId != 0 && fboAllocatedW == previewWidth && fboAllocatedH == previewHeight) {
                    renderPreviewWithLiquidGlass(previewWidth, previewHeight, flags)
                } else {
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                    drawCompositeScene(previewWidth, previewHeight, overlayFlags = flags)
                }

                val nowMs = System.currentTimeMillis()
                if (histogramEnabled && nowMs - lastHistogramMs >= 160L) {
                    lastHistogramMs = nowMs
                    sampleHistogram(previewWidth, previewHeight)
                }

                EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)
            }
        }
    }

    private fun renderPreviewWithLiquidGlass(w: Int, h: Int, overlayFlags: Int) {
        // Pass 1: Render clean camera composite into sceneFboId
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sceneFboId)
        drawCompositeScene(w, h, overlayFlags)

        // Pass 2a: Horizontal 9-tap Gaussian blur into 1/4-res blurHFboId
        val bw = (w / 4).coerceAtLeast(32)
        val bh = (h / 4).coerceAtLeast(32)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, blurHFboId)
        GLES20.glViewport(0, 0, bw, bh)
        drawBlurPass(sceneTexId, 2.2f / bw.toFloat(), 0f)

        // Pass 2b: Vertical 9-tap Gaussian blur into 1/4-res blurVFboId
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, blurVFboId)
        GLES20.glViewport(0, 0, bw, bh)
        drawBlurPass(blurHTexId, 0f, 2.2f / bh.toFloat())

        // Pass 3: Composite scene + Liquid Glass panels onto default screen framebuffer (0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(glassProgramId)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sceneTexId)
        GLES20.glUniform1i(glassSceneTexLoc, 2)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blurVTexId)
        GLES20.glUniform1i(glassBlurTexLoc, 3)

        GLES20.glUniform2f(glassResLoc, w.toFloat(), h.toFloat())

        synchronized(glassLock) {
            for (i in 0 until 4) {
                val b = i * 6
                val cx = glassSlots[b]
                val cyGl = h.toFloat() - glassSlots[b + 1]
                GLES20.glUniform4f(glassRectLocs[i], cx, cyGl, glassSlots[b + 2], glassSlots[b + 3])
                GLES20.glUniform2f(glassStyleLocs[i], glassSlots[b + 4], glassSlots[b + 5])
            }
        }

        drawFullscreenUnitQuad(glassPosLoc, glassUvLoc)
    }

    private fun drawBlurPass(inputTexId: Int, dirX: Float, dirY: Float) {
        GLES20.glUseProgram(blurProgramId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexId)
        GLES20.glUniform1i(blurTexLoc, 2)
        GLES20.glUniform2f(blurDirLoc, dirX, dirY)
        drawFullscreenUnitQuad(blurPosLoc, blurUvLoc)
    }

    private fun drawFullscreenUnitQuad(posLoc: Int, uvLoc: Int) {
        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)

        uvBuffer.position(0)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 0, uvBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(uvLoc)
    }

    private fun computePipDimensions(targetW: Int, targetH: Int, baseImageRotDeg: Int): Pair<Int, Int> {
        val secondaryIsB = !swapCameras
        val secondaryIsFront = if (secondaryIsB) camBIsFront else camAIsFront
        val phoneIsHorizontal = (deviceOrientationDegrees == 0 || deviceOrientationDegrees == 180)
        val clampedScale = pipScale.coerceIn(0.18f, 0.50f)

        if (pipShape == PipShape.CIRCLE) {
            val side = (min(targetW, targetH) * clampedScale).toInt().coerceAtLeast(64)
            return side to side
        }
        if (secondaryIsFront && phoneIsHorizontal && baseImageRotDeg == 0) {
            // Keep Front PiP visually VERTICAL (portrait 1:1.38) when phone is held horizontally left or right!
            // On a portrait-locked framebuffer, X is physical vertical height and Y is physical horizontal width.
            val shortSide = (targetW * clampedScale * 0.84f).toInt().coerceAtLeast(64)
            val longSide = (shortSide * 1.38f).toInt().coerceAtMost((targetW * 0.52f).toInt())
            return longSide to shortSide
        }
        val baseW = (min(targetW, targetH) * clampedScale).toInt().coerceAtLeast(64)
        val baseH = (baseW * 1.38f).toInt()
        return baseW to baseH
    }

    fun computePipNormalizedHalfSize(viewW: Float, viewH: Float): Pair<Float, Float> {
        val tw = viewW.toInt().coerceAtLeast(2)
        val th = viewH.toInt().coerceAtLeast(2)
        val (pw, ph) = computePipDimensions(tw, th, baseImageRotDeg = 0)
        return (pw * 0.5f / tw.toFloat()) to (ph * 0.5f / th.toFloat())
    }

    private fun drawCompositeScene(
        targetW: Int,
        targetH: Int,
        overlayFlags: Int,
        baseImageRotDeg: Int = 0
    ) {
        GLES20.glViewport(0, 0, targetW, targetH)
        GLES20.glClearColor(0.03f, 0.03f, 0.04f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val swapped = swapCameras
        val primaryIsB = if (!swapped) !hasCamAFrame else hasCamBFrame
        val secondaryAvailable = dualActive && hasCamAFrame && hasCamBFrame
        val secondaryIsB = !swapped

        val mode = if (secondaryAvailable) layoutMode else DualLayoutMode.FULL_PRIMARY

        when (mode) {
            DualLayoutMode.FULL_PRIMARY -> {
                GLES20.glViewport(0, 0, targetW, targetH)
                drawCameraSourceQuad(primaryIsB, targetW, targetH, overlayFlags, 0, baseImageRotDeg)
            }

            DualLayoutMode.PIP -> {
                GLES20.glViewport(0, 0, targetW, targetH)
                drawCameraSourceQuad(primaryIsB, targetW, targetH, overlayFlags, 0, baseImageRotDeg)

                val (pipW, pipH) = computePipDimensions(targetW, targetH, baseImageRotDeg)
                val cx = (pipNormX.coerceIn(0.06f, 0.94f) * targetW).toInt()
                val cyGl = ((1f - pipNormY.coerceIn(0.05f, 0.95f)) * targetH).toInt()
                val vx = (cx - pipW / 2).coerceIn(4, (targetW - pipW - 4).coerceAtLeast(4))
                val vy = (cyGl - pipH / 2).coerceIn(4, (targetH - pipH - 4).coerceAtLeast(4))

                GLES20.glViewport(vx, vy, pipW, pipH)
                val shapeCode = when (pipShape) {
                    PipShape.CIRCLE -> 1
                    PipShape.ROUNDED_RECT -> 2
                    PipShape.LEICA_FRAME -> 3
                }
                drawCameraSourceQuad(secondaryIsB, pipW, pipH, 0, shapeCode, baseImageRotDeg)
            }

            DualLayoutMode.SPLIT_VERTICAL -> {
                val halfH = targetH / 2
                val gap = 2
                GLES20.glViewport(0, halfH + gap, targetW, targetH - halfH - gap)
                drawCameraSourceQuad(primaryIsB, targetW, targetH - halfH - gap, overlayFlags, 0, baseImageRotDeg)
                GLES20.glViewport(0, 0, targetW, halfH - gap)
                drawCameraSourceQuad(secondaryIsB, targetW, halfH - gap, 0, 0, baseImageRotDeg)
            }

            DualLayoutMode.SPLIT_HORIZONTAL -> {
                val halfW = targetW / 2
                val gap = 2
                GLES20.glViewport(0, 0, halfW - gap, targetH)
                drawCameraSourceQuad(primaryIsB, halfW - gap, targetH, overlayFlags, 0, baseImageRotDeg)
                GLES20.glViewport(halfW + gap, 0, targetW - halfW - gap, targetH)
                drawCameraSourceQuad(secondaryIsB, targetW - halfW - gap, targetH, 0, 0, baseImageRotDeg)
            }
        }
    }

    private fun drawCameraSourceQuad(
        isCamB: Boolean,
        vpW: Int,
        vpH: Int,
        overlayFlags: Int,
        shapeMode: Int,
        imageRotDeg: Int = 0
    ) {
        val prog = (if (isCamB) programCamB else programCamA) ?: return
        val texId = if (isCamB) camBTexId else camATexId
        val texMatrix = if (isCamB) camBMatrix else camAMatrix
        val srcAspect = if (isCamB) camBStreamAspect else camAStreamAspect

        GLES20.glUseProgram(prog.programId)

        val dstAspect = vpW.toFloat() / vpH.coerceAtLeast(1).toFloat()
        val cropX: Float
        val cropY: Float
        if (imageRotDeg == 90 || imageRotDeg == 270) {
            val ratio = dstAspect * srcAspect
            if (ratio <= 1.0f) {
                cropX = 1.0f
                cropY = ratio.coerceIn(0.15f, 1.0f)
            } else {
                cropX = (1.0f / ratio).coerceIn(0.15f, 1.0f)
                cropY = 1.0f
            }
        } else {
            if (dstAspect > srcAspect) {
                cropX = 1.0f
                cropY = (srcAspect / dstAspect).coerceIn(0.15f, 1.0f)
            } else {
                cropX = (dstAspect / srcAspect).coerceIn(0.15f, 1.0f)
                cropY = 1.0f
            }
        }

        val unit = if (prog.textureUnitIndex == 1) GLES20.GL_TEXTURE1 else GLES20.GL_TEXTURE0
        GLES20.glActiveTexture(unit)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glUniform1i(prog.uTextureLoc, prog.textureUnitIndex)
        GLES20.glUniformMatrix4fv(prog.uTexMatrixLoc, 1, false, texMatrix, 0)
        GLES20.glUniform2f(prog.uCropScaleLoc, cropX, cropY)
        if (prog.uImageRotLoc >= 0) GLES20.glUniform1i(prog.uImageRotLoc, imageRotDeg)
        if (prog.uColorProfileLoc >= 0) GLES20.glUniform1i(prog.uColorProfileLoc, colorProfile.shaderCode)
        if (prog.uProfileStrengthLoc >= 0) GLES20.glUniform1f(prog.uProfileStrengthLoc, profileStrength)
        val applyBeautyHere = beautyStrength > 0.01f && when (beautyTarget) {
            BeautyTarget.ALL_CAMERAS -> true
            BeautyTarget.FRONT_ONLY -> if (isCamB) camBIsFront else camAIsFront
        }
        if (prog.uBeautyStrengthLoc >= 0) {
            GLES20.glUniform1f(prog.uBeautyStrengthLoc, if (applyBeautyHere) beautyStrength else 0f)
        }
        if (prog.uSuperMoonLoc >= 0) {
            GLES20.glUniform1f(prog.uSuperMoonLoc, if (superMoonMode && !isCamB) 1f else 0f)
        }
        if (prog.uOverlayFlagsLoc >= 0) GLES20.glUniform1i(prog.uOverlayFlagsLoc, overlayFlags)
        if (prog.uShapeModeLoc >= 0) GLES20.glUniform1i(prog.uShapeModeLoc, shapeMode)
        if (prog.uAspectLoc >= 0) GLES20.glUniform1f(prog.uAspectLoc, dstAspect)
        if (prog.uTimePhaseLoc >= 0) GLES20.glUniform1f(prog.uTimePhaseLoc, timePhase)
        if (prog.uBorderBoostLoc >= 0) GLES20.glUniform1f(prog.uBorderBoostLoc, pipHighlightBoost)

        drawFullscreenUnitQuad(prog.aPositionLoc, prog.aTexCoordLoc)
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
            activeBuf.get()
            val luma = (r * 77 + g * 150 + b * 29) shr 8
            val bin = (luma shr 3).coerceIn(0, 31)
            bins[bin]++
        }
        onHistogramUpdated(bins)
    }

    private fun readCurrentSurfaceBitmap(
        w: Int,
        h: Int,
        meta: SnapshotMetadata?,
        bitmapPostRotateDeg: Int = 0
    ): Bitmap? {
        return try {
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            buf.rewind()
            val rawBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            rawBitmap.copyPixelsFromBuffer(buf)

            val transformMatrix = android.graphics.Matrix().apply {
                postScale(1f, -1f, w / 2f, h / 2f)
                if (bitmapPostRotateDeg != 0) {
                    postRotate(bitmapPostRotateDeg.toFloat())
                }
            }
            val upright = Bitmap.createBitmap(rawBitmap, 0, 0, w, h, transformMatrix, true)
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

    fun decoratePhotoBitmap(photo: Bitmap, meta: SnapshotMetadata): Bitmap =
        decorateWithLeicaFrame(photo, meta)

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
        canvas.drawText(meta.brandTitle, padX, leftTitleY, titlePaint)
        val dateStr = SimpleDateFormat("yyyy.MM.dd  HH:mm:ss", Locale.US).format(Date())
        canvas.drawText("${colorProfile.label.uppercase(Locale.US)}  ·  $dateStr", padX, leftSubY, subPaint)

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
            textSize = if (meta.badgeText.length > 3) dotR * 0.64f else dotR * 0.82f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("serif", Typeface.BOLD_ITALIC)
        }
        canvas.drawText(meta.badgeText, dotCx, dotCy + dotR * 0.26f, dotTextPaint)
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

    private fun linkProgram(vs: Int, fs: Int): Int {
        if (vs == 0 || fs == 0) return 0
        val pid = GLES20.glCreateProgram()
        GLES20.glAttachShader(pid, vs)
        GLES20.glAttachShader(pid, fs)
        GLES20.glLinkProgram(pid)
        val status = IntArray(1)
        GLES20.glGetProgramiv(pid, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteProgram(pid)
            return 0
        }
        return pid
    }
}
