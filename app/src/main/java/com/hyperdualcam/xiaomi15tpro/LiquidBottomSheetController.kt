package com.hyperdualcam.xiaomi15tpro

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

enum class ActiveOverlaySheet {
    NONE,
    MODE_POPOVER,
    LEICA_LUT_STRIP,
    SETTINGS_SHEET,
    GALLERY_SHEET
}

/**
 * Pure Android View Liquid Glass Sheet & Popover Manager (Zero AlertDialogs, Zero AndroidX).
 * Reports live screen coordinates to DualGlCompositor Slot 3 so real-time GPU backdrop blur
 * tracks every sheet and popover smoothly.
 */
class LiquidBottomSheetController(
    private val context: Context,
    private val hostRoot: FrameLayout,
    private val compositor: DualGlCompositor,
    private val onSheetVisibilityChanged: (ActiveOverlaySheet) -> Unit
) {

    var activeSheet: ActiveOverlaySheet = ActiveOverlaySheet.NONE
        private set

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).roundToInt()

    private val scrimView: FrameLayout = FrameLayout(context).apply {
        visibility = View.GONE
        setBackgroundColor(Color.TRANSPARENT)
        setOnClickListener { dismiss() }
    }

    private var activeContentCard: View? = null
    private var activeCornerRadiusPx: Float = dp(24).toFloat()

    init {
        hostRoot.addView(
            scrimView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    fun dismiss() {
        if (activeSheet == ActiveOverlaySheet.NONE) return
        val card = activeContentCard
        activeSheet = ActiveOverlaySheet.NONE
        onSheetVisibilityChanged(ActiveOverlaySheet.NONE)
        compositor.clearGlassRegion(3)

        if (card != null) {
            card.animate()
                .alpha(0f)
                .translationY(dp(24).toFloat())
                .setDuration(150L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    scrimView.removeAllViews()
                    scrimView.visibility = View.GONE
                    activeContentCard = null
                }
                .start()
        } else {
            scrimView.removeAllViews()
            scrimView.visibility = View.GONE
        }
    }

    private fun presentCard(
        sheet: ActiveOverlaySheet,
        card: View,
        layoutParams: FrameLayout.LayoutParams,
        cornerRadiusDp: Int,
        dimBackdrop: Boolean,
        slideFromBottom: Boolean
    ) {
        scrimView.removeAllViews()
        scrimView.visibility = View.VISIBLE
        scrimView.setBackgroundColor(if (dimBackdrop) 0x24000000 else Color.TRANSPARENT)

        activeSheet = sheet
        activeContentCard = card
        activeCornerRadiusPx = dp(cornerRadiusDp).toFloat()

        card.background = LiquidGlassDrawable(
            cornerRadiusPx = activeCornerRadiusPx,
            glBackdropBacked = { compositor.isGlassBackdropActive },
            isSheetSurface = sheet == ActiveOverlaySheet.SETTINGS_SHEET || sheet == ActiveOverlaySheet.GALLERY_SHEET
        )
        GlassUiHelpers.applyRoundedGlassShadow(card, activeCornerRadiusPx, dp(12).toFloat())
        card.isClickable = true
        scrimView.addView(card, layoutParams)

        card.alpha = 0f
        card.translationY = if (slideFromBottom) dp(56).toFloat() else -dp(12).toFloat()
        card.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator())
            .setUpdateListener { syncSlot3WithCard() }
            .withEndAction { syncSlot3WithCard() }
            .start()

        card.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncSlot3WithCard() }
        onSheetVisibilityChanged(sheet)
    }

    fun syncSlot3WithCard() {
        val card = activeContentCard
        if (card == null || activeSheet == ActiveOverlaySheet.NONE || card.width <= 0 || card.height <= 0) {
            compositor.clearGlassRegion(3)
            return
        }
        val cx = card.x + card.width * 0.5f
        val cy = card.y + card.height * 0.5f
        compositor.setGlassRegion(
            slot = 3,
            cxPx = cx,
            cyFromTopPx = cy,
            halfWPx = card.width * 0.5f,
            halfHPx = card.height * 0.5f,
            radiusPx = activeCornerRadiusPx,
            alpha = card.alpha
        )
    }

    // -------------------------------------------------------------------------
    // 1. Camera Mode Popover (anchored cleanly below top Liquid Glass capsule)
    // -------------------------------------------------------------------------
    fun showModePopover(
        topOffsetPx: Int,
        currentMode: CameraSessionMode,
        onSelectMode: (CameraSessionMode) -> Unit
    ) {
        if (activeSheet == ActiveOverlaySheet.MODE_POPOVER) {
            dismiss()
            return
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }

        CameraSessionMode.values().forEach { mode ->
            val selected = mode == currentMode
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(if (selected) GlassTokens.GOLD_GLASS_FILL else Color.TRANSPARENT)
                    if (selected) setStroke(dp(1), GlassTokens.GOLD_RIM_STROKE)
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    dismiss()
                    onSelectMode(mode)
                }
            }

            val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            textCol.addView(TextView(context).apply {
                text = mode.label
                textSize = 13f
                setTextColor(if (selected) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            textCol.addView(TextView(context).apply {
                text = mode.subtitle
                textSize = 10.5f
                setTextColor(GlassTokens.TEXT_SECONDARY)
            })

            row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (selected) {
                row.addView(
                    LiquidVectorIconView(context, VectorIconType.CHECK_MARK, GlassTokens.OPTICAL_GOLD),
                    LinearLayout.LayoutParams(dp(18), dp(18))
                )
            }
            col.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) })
        }

        val lp = FrameLayout.LayoutParams(dp(282), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = topOffsetPx
        }
        presentCard(ActiveOverlaySheet.MODE_POPOVER, col, lp, cornerRadiusDp = 22, dimBackdrop = false, slideFromBottom = false)
    }

    // -------------------------------------------------------------------------
    // 2. Live Leica Color Strip (translucent, NO screen dimming so user sees LUT live)
    // -------------------------------------------------------------------------
    fun showLeicaColorStrip(
        topOffsetPx: Int,
        currentProfile: LeicaColorProfile,
        currentStrength: Float,
        onProfileSelected: (LeicaColorProfile) -> Unit,
        onStrengthChanged: (Float) -> Unit
    ) {
        if (activeSheet == ActiveOverlaySheet.LEICA_LUT_STRIP) {
            dismiss()
            return
        }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val chipRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val subtitleView = TextView(context).apply {
            text = currentProfile.subtitle
            textSize = 10.5f
            setTextColor(GlassTokens.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(4))
        }

        var selectedProfile = currentProfile
        val chipViews = mutableListOf<Pair<LeicaColorProfile, TextView>>()

        fun updateChipHighlights() {
            for ((p, tv) in chipViews) {
                val sel = p == selectedProfile
                tv.setTextColor(if (sel) GlassTokens.ACTIVE_PILL_TEXT_DARK else GlassTokens.TEXT_PRIMARY)
                tv.background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    if (sel) {
                        setColor(GlassTokens.ACTIVE_PILL_LIGHT)
                    } else {
                        setColor(GlassTokens.SUBTLE_PILL_FILL)
                        setStroke(dp(1), GlassTokens.SUBTLE_PILL_STROKE)
                    }
                }
            }
            subtitleView.text = selectedProfile.subtitle
        }

        LeicaColorProfile.values().forEach { profile ->
            val tv = TextView(context).apply {
                text = profile.shortBadge
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(13), dp(7), dp(13), dp(7))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    selectedProfile = profile
                    onProfileSelected(profile)
                    updateChipHighlights()
                }
            }
            chipViews.add(profile to tv)
            chipRow.addView(tv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6) })
        }
        updateChipHighlights()
        scroll.addView(chipRow)
        box.addView(scroll)
        box.addView(subtitleView)

        val strengthRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val strLabel = TextView(context).apply {
            text = "INT ${(currentStrength * 100f).roundToInt()}%"
            textSize = 10.5f
            setTextColor(GlassTokens.OPTICAL_GOLD)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        val seek = SeekBar(context).apply {
            max = 100
            progress = (currentStrength * 100f).roundToInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    strLabel.text = "INT $p%"
                    onStrengthChanged(p / 100f)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        strengthRow.addView(strLabel, LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT))
        strengthRow.addView(seek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(strengthRow)

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ).apply {
            topMargin = topOffsetPx
            leftMargin = dp(16)
            rightMargin = dp(16)
        }
        presentCard(ActiveOverlaySheet.LEICA_LUT_STRIP, box, lp, cornerRadiusDp = 22, dimBackdrop = false, slideFromBottom = false)
    }

    // -------------------------------------------------------------------------
    // 3. Liquid Glass Settings Bottom Sheet (Drag-to-dismiss + zero clutter)
    // -------------------------------------------------------------------------
    data class SettingsCallbacks(
        val getSaveMode: () -> RecordSaveMode,
        val setSaveMode: (RecordSaveMode) -> Unit,
        val getQuality: () -> VideoQualityPreset,
        val setQuality: (VideoQualityPreset) -> Unit,
        val getCodec: () -> VideoCodecChoice,
        val setCodec: (VideoCodecChoice) -> Unit,
        val getBitrate: () -> Int,
        val setBitrate: (Int) -> Unit,
        val getStabilization: () -> StabilizationMode,
        val setStabilization: (StabilizationMode) -> Unit,
        val getManual: () -> ManualProSettings,
        val updateManual: (ManualProSettings, Boolean) -> Unit,
        val getMonitors: () -> MonitorToggleState,
        val updateMonitors: (MonitorToggleState) -> Unit,
        val getHwReport: () -> String
    )

    data class MonitorToggleState(
        val grid: Boolean,
        val horizon: Boolean,
        val histogram: Boolean,
        val audioVu: Boolean,
        val zebras: Boolean,
        val peaking: Boolean
    )

    fun showSettingsBottomSheet(topClearancePx: Int, bottomDockClearancePx: Int, cb: SettingsCallbacks) {
        if (activeSheet == ActiveOverlaySheet.SETTINGS_SHEET) {
            dismiss()
            return
        }

        val rootCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(14))
        }

        // Drag-to-dismiss grabber handle
        val handleWrap = FrameLayout(context).apply {
            setPadding(0, dp(2), 0, dp(10))
        }
        val handleBar = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2).toFloat()
                setColor(0x66FFFFFF)
            }
        }
        handleWrap.addView(handleBar, FrameLayout.LayoutParams(dp(38), dp(4), Gravity.CENTER))
        attachDragToDismiss(handleWrap, rootCard)
        rootCard.addView(handleWrap)

        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        fun sectionTitle(label: String) {
            col.addView(TextView(context).apply {
                text = label.uppercase()
                textSize = 10f
                letterSpacing = 0.08f
                setTextColor(GlassTokens.TEXT_SECONDARY)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(2), dp(10), 0, dp(6))
            })
        }

        fun <T> addSegmentedBar(
            items: List<Pair<T, String>>,
            selected: () -> T,
            onPick: (T) -> Unit,
            goldActive: Boolean = false
        ) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(3), dp(3), dp(3), dp(3))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(0x22FFFFFF)
                }
            }
            val buttons = mutableListOf<Pair<T, TextView>>()
            fun refresh() {
                val cur = selected()
                for ((item, tv) in buttons) {
                    val isSel = item == cur
                    tv.setTextColor(
                        when {
                            isSel && goldActive -> GlassTokens.OPTICAL_GOLD
                            isSel -> GlassTokens.ACTIVE_PILL_TEXT_DARK
                            else -> GlassTokens.TEXT_PRIMARY
                        }
                    )
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(11).toFloat()
                        when {
                            isSel && goldActive -> {
                                setColor(GlassTokens.GOLD_GLASS_FILL)
                                setStroke(dp(1), GlassTokens.GOLD_RIM_STROKE)
                            }
                            isSel -> setColor(GlassTokens.ACTIVE_PILL_LIGHT)
                            else -> setColor(Color.TRANSPARENT)
                        }
                    }
                }
            }
            for ((item, title) in items) {
                val tv = TextView(context).apply {
                    text = title
                    gravity = Gravity.CENTER
                    textSize = 11f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(dp(4), dp(9), dp(4), dp(9))
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onPick(item)
                        refresh()
                    }
                }
                buttons.add(item to tv)
                row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            refresh()
            col.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) })
        }

        // Section 1: Dual Save Mode (3 MP4 / 1 MP4 / 2 MP4)
        sectionTitle("Guardado de Grabación Dual")
        val saveDetail = TextView(context).apply {
            text = cb.getSaveMode().detail
            textSize = 11f
            setTextColor(GlassTokens.OPTICAL_GOLD)
            setPadding(dp(2), 0, 0, dp(4))
        }
        addSegmentedBar(
            items = listOf(
                RecordSaveMode.ALL_THREE_MP4 to "3 MP4 · Todo",
                RecordSaveMode.COMBINED_SINGLE_MP4 to "1 MP4 · Junto",
                RecordSaveMode.SEPARATE_DUAL_MP4 to "2 MP4 · A+B"
            ),
            selected = cb.getSaveMode,
            onPick = {
                cb.setSaveMode(it)
                saveDetail.text = it.detail
            },
            goldActive = true
        )
        col.addView(saveDetail)

        // Section 2: Quality & FPS
        sectionTitle("Resolución y Cuadros por Segundo")
        addSegmentedBar(
            items = VideoQualityPreset.values().map { it to it.shortBadge },
            selected = cb.getQuality,
            onPick = cb.setQuality
        )

        // Section 3: Stabilization (OIS / EIS+OIS / OFF)
        sectionTitle("Estabilización Óptica y Electrónica")
        addSegmentedBar(
            items = listOf(
                StabilizationMode.PURE_OPTICAL_OIS to "OIS Óptico",
                StabilizationMode.ULTRA_STEADY_OIS_EIS to "EIS+OIS",
                StabilizationMode.OFF to "Trípode OFF"
            ),
            selected = cb.getStabilization,
            onPick = cb.setStabilization
        )

        // Section 4: Codec & Bitrate
        sectionTitle("Códec y Bitrate")
        addSegmentedBar(
            items = listOf(
                VideoCodecChoice.HEVC_H265 to "HEVC H.265",
                VideoCodecChoice.AVC_H264 to "AVC H.264"
            ),
            selected = cb.getCodec,
            onPick = cb.setCodec
        )
        addSegmentedBar(
            items = listOf(20, 35, 50, 80, 100).map { it to "${it}M" },
            selected = cb.getBitrate,
            onPick = cb.setBitrate
        )

        // Section 5: Quick Hardware Toggles (Flash, HDR10 HLG, Leica Photo Frame)
        sectionTitle("Óptica, Luz y Marco Leica")
        val hwRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun addQuickToggle(label: String, isOn: () -> Boolean, onToggle: () -> Unit) {
            val tv = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(6), dp(10), dp(6), dp(10))
            }
            fun style() {
                val active = isOn()
                tv.setTextColor(if (active) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY)
                tv.background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(if (active) GlassTokens.GOLD_GLASS_FILL else GlassTokens.SUBTLE_PILL_FILL)
                    setStroke(dp(1), if (active) GlassTokens.GOLD_RIM_STROKE else GlassTokens.SUBTLE_PILL_STROKE)
                }
            }
            tv.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onToggle()
                style()
            }
            style()
            hwRow.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            })
        }
        addQuickToggle("Flash LED", { cb.getManual().torchEnabled }) {
            val m = cb.getManual()
            cb.updateManual(m.copy(torchEnabled = !m.torchEnabled), false)
        }
        addQuickToggle("HLG 10-bit", { cb.getManual().hdrHlg10Enabled }) {
            val m = cb.getManual()
            cb.updateManual(m.copy(hdrHlg10Enabled = !m.hdrHlg10Enabled), true)
        }
        addQuickToggle("Marco Leica", { cb.getManual().leicaWatermarkEnabled }) {
            val m = cb.getManual()
            cb.updateManual(m.copy(leicaWatermarkEnabled = !m.leicaWatermarkEnabled), false)
        }
        col.addView(hwRow)

        // Section 6: Pro Cinema Monitors (2x3 grid + Pure Viewfinder reset)
        val monHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(12), 0, dp(6))
        }
        monHeaderRow.addView(TextView(context).apply {
            text = "MONITORES DE CINE"
            textSize = 10f
            letterSpacing = 0.08f
            setTextColor(GlassTokens.TEXT_SECONDARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val monitorUpdaters = mutableListOf<() -> Unit>()
        val btnCleanAll = TextView(context).apply {
            text = "Visor Puro (OFF)"
            textSize = 10.5f
            setTextColor(GlassTokens.OPTICAL_GOLD)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                cb.updateMonitors(MonitorToggleState(false, false, false, false, false, false))
                monitorUpdaters.forEach { u -> u() }
            }
        }
        monHeaderRow.addView(btnCleanAll)
        col.addView(monHeaderRow)

        fun buildMonitorRow(items: List<Triple<String, (MonitorToggleState) -> Boolean, (MonitorToggleState) -> MonitorToggleState>>) {
            val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for ((title, getter, toggler) in items) {
                val tv = TextView(context).apply {
                    text = title
                    gravity = Gravity.CENTER
                    textSize = 11f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(dp(6), dp(9), dp(6), dp(9))
                }
                val refreshBtn = {
                    val on = getter(cb.getMonitors())
                    tv.setTextColor(if (on) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY)
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(if (on) GlassTokens.GOLD_GLASS_FILL else GlassTokens.SUBTLE_PILL_FILL)
                        setStroke(dp(1), if (on) GlassTokens.GOLD_RIM_STROKE else GlassTokens.SUBTLE_PILL_STROKE)
                    }
                }
                monitorUpdaters.add(refreshBtn)
                tv.setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    cb.updateMonitors(toggler(cb.getMonitors()))
                    refreshBtn()
                }
                refreshBtn()
                r.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(6)
                })
            }
            col.addView(r, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })
        }

        buildMonitorRow(listOf(
            Triple("Tercios 3×3", { it.grid }, { it.copy(grid = !it.grid) }),
            Triple("Horizonte", { it.horizon }, { it.copy(horizon = !it.horizon) }),
            Triple("Histograma", { it.histogram }, { it.copy(histogram = !it.histogram) })
        ))
        buildMonitorRow(listOf(
            Triple("Vúmetro", { it.audioVu }, { it.copy(audioVu = !it.audioVu) }),
            Triple("Cebras 95%", { it.zebras }, { it.copy(zebras = !it.zebras) }),
            Triple("Peaking", { it.peaking }, { it.copy(peaking = !it.peaking) })
        ))

        // Section 7: Expandable Inline Camera2 HW Diagnostic
        sectionTitle("Diagnóstico Hardware Camera2")
        val hwReportBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0x38000000)
            }
        }
        val hwReportText = TextView(context).apply {
            text = cb.getHwReport()
            textSize = 10f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        val btnCopyHw = TextView(context).apply {
            text = "Copiar Informe Técnico"
            gravity = Gravity.CENTER
            textSize = 11f
            setTextColor(GlassTokens.ACTIVE_PILL_TEXT_DARK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(GlassTokens.ACTIVE_PILL_LIGHT)
            }
            setOnClickListener {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Xiaomi15TPro_HW", cb.getHwReport()))
                Toast.makeText(context, "Informe copiado", Toast.LENGTH_SHORT).show()
            }
        }
        hwReportBox.addView(hwReportText)
        hwReportBox.addView(btnCopyHw, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        val btnExpandHw = TextView(context).apply {
            text = "Sensores, Lentes y Estado Dual  ▸"
            textSize = 12f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(GlassTokens.SUBTLE_PILL_FILL)
                setStroke(dp(1), GlassTokens.SUBTLE_PILL_STROKE)
            }
            setOnClickListener {
                val open = hwReportBox.visibility != View.VISIBLE
                hwReportText.text = cb.getHwReport()
                hwReportBox.visibility = if (open) View.VISIBLE else View.GONE
                text = if (open) "Sensores, Lentes y Estado Dual  ▾" else "Sensores, Lentes y Estado Dual  ▸"
            }
        }
        col.addView(btnExpandHw, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })
        col.addView(hwReportBox)

        scroll.addView(col)
        val screenH = context.resources.displayMetrics.heightPixels
        val availableH = (screenH - topClearancePx - bottomDockClearancePx - dp(12)).coerceAtLeast(dp(240))
        val maxSheetH = minOf(availableH, (screenH * 0.54f).toInt())
        rootCard.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            maxSheetH,
            Gravity.BOTTOM
        ).apply {
            leftMargin = dp(10)
            rightMargin = dp(10)
            bottomMargin = bottomDockClearancePx
        }
        presentCard(ActiveOverlaySheet.SETTINGS_SHEET, rootCard, lp, cornerRadiusDp = 26, dimBackdrop = true, slideFromBottom = true)
    }

    // -------------------------------------------------------------------------
    // 4. Quick Gallery Liquid Glass Sheet (Elevated above dock + Exact Built-In Viewer)
    // -------------------------------------------------------------------------
    fun showGallerySheet(
        topClearancePx: Int,
        bottomDockClearancePx: Int,
        items: List<DualVideoRecorder.SavedMediaItem>
    ) {
        if (activeSheet == ActiveOverlaySheet.GALLERY_SHEET) {
            dismiss()
            return
        }
        val rootCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(14))
        }

        val handleWrap = FrameLayout(context).apply { setPadding(0, dp(2), 0, dp(10)) }
        val handleBar = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2).toFloat()
                setColor(0x66FFFFFF)
            }
        }
        handleWrap.addView(handleBar, FrameLayout.LayoutParams(dp(38), dp(4), Gravity.CENTER))
        attachDragToDismiss(handleWrap, rootCard)
        rootCard.addView(handleWrap)

        rootCard.addView(TextView(context).apply {
            text = "CAPTURAS HYPERDUALCAM (${items.size})"
            textSize = 11f
            letterSpacing = 0.08f
            setTextColor(GlassTokens.OPTICAL_GOLD)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(2), 0, 0, dp(8))
        })

        fun openExactPreview(item: DualVideoRecorder.SavedMediaItem) {
            dismiss()
            try {
                val previewIntent = Intent(context, MediaPreviewActivity::class.java).apply {
                    putExtra(MediaPreviewActivity.EXTRA_URI, item.uri.toString())
                    putExtra(MediaPreviewActivity.EXTRA_IS_VIDEO, item.isVideo)
                    putExtra(MediaPreviewActivity.EXTRA_TITLE, item.displayName)
                    putExtra(MediaPreviewActivity.EXTRA_ROLE, item.roleLabel)
                }
                context.startActivity(previewIntent)
            } catch (_: Throwable) {
                Toast.makeText(context, "No se pudo abrir ${item.displayName}", Toast.LENGTH_SHORT).show()
            }
        }

        if (items.isEmpty()) {
            rootCard.addView(TextView(context).apply {
                text = "Aún no hay videos ni fotos guardados.\nSe guardan automáticamente en Películas/HyperDualCam y DCIM/HyperDualCam."
                textSize = 12f
                setTextColor(GlassTokens.TEXT_SECONDARY)
                setPadding(dp(4), dp(12), dp(4), dp(16))
            })
        } else {
            val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
            val listCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            items.take(18).forEach { item ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(14).toFloat()
                        setColor(GlassTokens.SUBTLE_PILL_FILL)
                        setStroke(dp(1), GlassTokens.SUBTLE_PILL_STROKE)
                    }
                    setOnClickListener { openExactPreview(item) }
                }
                val infoCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                infoCol.addView(TextView(context).apply {
                    text = if (item.roleLabel.isNotEmpty()) "${item.roleLabel} · ${item.displayName}" else item.displayName
                    textSize = 11.5f
                    maxLines = 1
                    setTextColor(GlassTokens.TEXT_PRIMARY)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                })
                infoCol.addView(TextView(context).apply {
                    text = if (item.isVideo) "Video MP4 · Toca para reproducir" else "Foto JPEG · Toca para ver"
                    textSize = 10f
                    setTextColor(GlassTokens.TEXT_SECONDARY)
                })
                row.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                val mime = if (item.isVideo) "video/mp4" else "image/jpeg"
                val btnOpen = TextView(context).apply {
                    text = "Ver"
                    textSize = 11f
                    setTextColor(GlassTokens.ACTIVE_PILL_TEXT_DARK)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(GlassTokens.ACTIVE_PILL_LIGHT)
                    }
                    setOnClickListener { openExactPreview(item) }
                }
                val btnShare = TextView(context).apply {
                    text = "Enviar"
                    textSize = 11f
                    setTextColor(GlassTokens.TEXT_PRIMARY)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(0x28FFFFFF)
                    }
                    setOnClickListener {
                        try {
                            val i = Intent(Intent.ACTION_SEND).apply {
                                type = mime
                                putExtra(Intent.EXTRA_STREAM, item.uri)
                                clipData = ClipData.newRawUri(item.displayName, item.uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(i, "Compartir ${item.displayName}"))
                        } catch (_: Throwable) {
                        }
                    }
                }
                row.addView(btnOpen, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6) })
                row.addView(btnShare, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6) })

                listCol.addView(row, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) })
            }
            scroll.addView(listCol)
            rootCard.addView(scroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        val screenH = context.resources.displayMetrics.heightPixels
        val availableH = (screenH - topClearancePx - bottomDockClearancePx - dp(12)).coerceAtLeast(dp(220))
        val maxH = minOf(availableH, (screenH * 0.48f).toInt())
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            if (items.size > 3) maxH else ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply {
            leftMargin = dp(10)
            rightMargin = dp(10)
            bottomMargin = bottomDockClearancePx
        }
        presentCard(ActiveOverlaySheet.GALLERY_SHEET, rootCard, lp, cornerRadiusDp = 26, dimBackdrop = true, slideFromBottom = true)
    }

    private fun attachDragToDismiss(handle: View, card: View) {
        var startRawY = 0f
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - startRawY).coerceAtLeast(0f)
                    card.translationY = dy
                    syncSlot3WithCard()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (card.translationY > card.height * 0.24f) {
                        dismiss()
                    } else {
                        card.animate().translationY(0f).setDuration(180L)
                            .setInterpolator(DecelerateInterpolator())
                            .setUpdateListener { syncSlot3WithCard() }
                            .start()
                    }
                    true
                }
                else -> false
            }
        }
    }
}
