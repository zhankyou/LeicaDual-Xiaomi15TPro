package com.hyperdualcam.xiaomi15tpro

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread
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
 * - Reports live screen coordinates to DualGlCompositor Slot 3 for real-time GPU backdrop blur.
 * - Elevated cleanly ABOVE the bottom dock so the shutter bar and zoom ruler are never overlapped.
 * - Includes visual thumbnail previews with LRU cache for Quick Gallery and 3-tab Leica/Normal/Beauty strip.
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
    private val mainHandler = Handler(Looper.getMainLooper())

    // Fast in-memory LRU cache for Quick Gallery visual thumbnails
    private val thumbCache = object : LruCache<String, Bitmap>(28) {}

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
    // 1. Camera Mode Popover (includes Dual B+F, Dual 2xR, Pro, Front, Super Moon)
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
                setPadding(dp(12), dp(9), dp(12), dp(9))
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
                textSize = 12.5f
                setTextColor(if (selected) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            textCol.addView(TextView(context).apply {
                text = mode.subtitle
                textSize = 10f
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

        val lp = FrameLayout.LayoutParams(dp(296), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = topOffsetPx
        }
        presentCard(ActiveOverlaySheet.MODE_POPOVER, col, lp, cornerRadiusDp = 22, dimBackdrop = false, slideFromBottom = false)
    }

    // -------------------------------------------------------------------------
    // 2. Live Translucent 3-Tab Filter & Beauty Strip (LEICA · NORMAL · BELLEZA)
    // -------------------------------------------------------------------------
    fun showFilterAndBeautyStrip(
        topOffsetPx: Int,
        currentProfile: LeicaColorProfile,
        currentStrength: Float,
        currentBeautyStrength: Float,
        currentBeautyTarget: BeautyTarget,
        onProfileSelected: (LeicaColorProfile) -> Unit,
        onStrengthChanged: (Float) -> Unit,
        onBeautyChanged: (Float, BeautyTarget) -> Unit
    ) {
        if (activeSheet == ActiveOverlaySheet.LEICA_LUT_STRIP) {
            dismiss()
            return
        }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        // 0 = Leica Bank, 1 = Normal/Cinema Bank, 2 = Beauty Mode
        var activeTab = if (currentProfile.isLeicaBank) 0 else 1
        var selProfile = currentProfile
        var curStr = currentStrength
        var curBeauty = currentBeautyStrength
        var curTarget = currentBeautyTarget

        // Top 3-tab selector bar
        val tabBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(0x22FFFFFF)
            }
        }
        val tabLabels = listOf("Filtros Leica", "Filtros Normales", "Modo Belleza")
        val tabButtons = mutableListOf<TextView>()

        val contentArea = FrameLayout(context)

        fun renderTabContent() {
            contentArea.removeAllViews()
            tabButtons.forEachIndexed { idx, tv ->
                val isSel = idx == activeTab
                tv.setTextColor(if (isSel) GlassTokens.ACTIVE_PILL_TEXT_DARK else GlassTokens.TEXT_PRIMARY)
                tv.background = GradientDrawable().apply {
                    cornerRadius = dp(11).toFloat()
                    setColor(if (isSel) GlassTokens.ACTIVE_PILL_LIGHT else Color.TRANSPARENT)
                }
            }

            if (activeTab == 2) {
                // Beauty Mode Panel
                val beautyCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(8), 0, 0)
                }

                val presetRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val presets = listOf(0f to "OFF", 0.35f to "Suave", 0.65f to "Natural", 0.90f to "Studio")
                val presetViews = mutableListOf<Pair<Float, TextView>>()
                val sliderLabel = TextView(context).apply {
                    text = "PIEL ${(curBeauty * 100f).roundToInt()}%"
                    textSize = 10.5f
                    setTextColor(GlassTokens.OPTICAL_GOLD)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                }
                val beautySeek = SeekBar(context).apply {
                    max = 100
                    progress = (curBeauty * 100f).roundToInt().coerceIn(0, 100)
                }

                fun refreshBeautyPills() {
                    for ((v, tv) in presetViews) {
                        val match = kotlin.math.abs(curBeauty - v) < 0.08f
                        tv.setTextColor(if (match) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY)
                        tv.background = GradientDrawable().apply {
                            cornerRadius = dp(12).toFloat()
                            setColor(if (match) GlassTokens.GOLD_GLASS_FILL else GlassTokens.SUBTLE_PILL_FILL)
                            setStroke(dp(1), if (match) GlassTokens.GOLD_RIM_STROKE else GlassTokens.SUBTLE_PILL_STROKE)
                        }
                    }
                    sliderLabel.text = "PIEL ${(curBeauty * 100f).roundToInt()}%"
                }

                presets.forEach { (valF, name) ->
                    val tv = TextView(context).apply {
                        text = name
                        gravity = Gravity.CENTER
                        textSize = 11f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setPadding(dp(8), dp(7), dp(8), dp(7))
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            curBeauty = valF
                            beautySeek.progress = (valF * 100f).roundToInt()
                            onBeautyChanged(curBeauty, curTarget)
                            refreshBeautyPills()
                        }
                    }
                    presetViews.add(valF to tv)
                    presetRow.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
                }
                refreshBeautyPills()
                beautyCol.addView(presetRow)

                beautySeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        curBeauty = p / 100f
                        onBeautyChanged(curBeauty, curTarget)
                        refreshBeautyPills()
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })

                val seekRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(8), 0, dp(6))
                }
                seekRow.addView(sliderLabel, LinearLayout.LayoutParams(dp(68), ViewGroup.LayoutParams.WRAP_CONTENT))
                seekRow.addView(beautySeek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                beautyCol.addView(seekRow)

                // Target selector: Front Only vs All Cameras
                val targetRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val targetBtns = mutableListOf<Pair<BeautyTarget, TextView>>()
                fun refreshTargets() {
                    for ((t, tv) in targetBtns) {
                        val sel = t == curTarget
                        tv.setTextColor(if (sel) GlassTokens.ACTIVE_PILL_TEXT_DARK else GlassTokens.TEXT_PRIMARY)
                        tv.background = GradientDrawable().apply {
                            cornerRadius = dp(10).toFloat()
                            setColor(if (sel) GlassTokens.ACTIVE_PILL_LIGHT else GlassTokens.SUBTLE_PILL_FILL)
                        }
                    }
                }
                BeautyTarget.values().forEach { tgt ->
                    val tv = TextView(context).apply {
                        text = tgt.label
                        gravity = Gravity.CENTER
                        textSize = 10.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setPadding(dp(10), dp(6), dp(10), dp(6))
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            curTarget = tgt
                            onBeautyChanged(curBeauty, curTarget)
                            refreshTargets()
                        }
                    }
                    targetBtns.add(tgt to tv)
                    targetRow.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
                }
                refreshTargets()
                beautyCol.addView(targetRow)

                contentArea.addView(beautyCol)
            } else {
                // Leica (0) or Normal/Cinema (1) Filter Bank
                val filterCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(8), 0, 0)
                }
                val bankList = LeicaColorProfile.values().filter { it.isLeicaBank == (activeTab == 0) }
                val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
                val chipRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val subtitleView = TextView(context).apply {
                    text = selProfile.subtitle
                    textSize = 10.5f
                    setTextColor(GlassTokens.TEXT_SECONDARY)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(6), 0, dp(4))
                }
                val chipViews = mutableListOf<Pair<LeicaColorProfile, TextView>>()
                fun refreshChips() {
                    for ((p, tv) in chipViews) {
                        val sel = p == selProfile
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
                    subtitleView.text = "${selProfile.label} · ${selProfile.subtitle}"
                }

                bankList.forEach { profile ->
                    val tv = TextView(context).apply {
                        text = profile.shortBadge
                        textSize = 11.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setPadding(dp(13), dp(7), dp(13), dp(7))
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            selProfile = profile
                            onProfileSelected(profile)
                            refreshChips()
                        }
                    }
                    chipViews.add(profile to tv)
                    chipRow.addView(tv, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(6) })
                }
                refreshChips()
                scroll.addView(chipRow)
                filterCol.addView(scroll)
                filterCol.addView(subtitleView)

                val strengthRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val strLabel = TextView(context).apply {
                    text = "INT ${(curStr * 100f).roundToInt()}%"
                    textSize = 10.5f
                    setTextColor(GlassTokens.OPTICAL_GOLD)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                }
                val seek = SeekBar(context).apply {
                    max = 100
                    progress = (curStr * 100f).roundToInt().coerceIn(0, 100)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                            if (!fromUser) return
                            curStr = p / 100f
                            strLabel.text = "INT $p%"
                            onStrengthChanged(curStr)
                        }
                        override fun onStartTrackingTouch(sb: SeekBar?) {}
                        override fun onStopTrackingTouch(sb: SeekBar?) {}
                    })
                }
                strengthRow.addView(strLabel, LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT))
                strengthRow.addView(seek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                filterCol.addView(strengthRow)

                contentArea.addView(filterCol)
            }
            box.post { syncSlot3WithCard() }
        }

        tabLabels.forEachIndexed { idx, title ->
            val tv = TextView(context).apply {
                text = title
                gravity = Gravity.CENTER
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(4), dp(7), dp(4), dp(7))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    activeTab = idx
                    renderTabContent()
                }
            }
            tabButtons.add(tv)
            tabBar.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        box.addView(tabBar)
        box.addView(contentArea)
        renderTabContent()

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ).apply {
            topMargin = topOffsetPx
            leftMargin = dp(14)
            rightMargin = dp(14)
        }
        presentCard(ActiveOverlaySheet.LEICA_LUT_STRIP, box, lp, cornerRadiusDp = 22, dimBackdrop = false, slideFromBottom = false)
    }

    // -------------------------------------------------------------------------
    // 3. Elevated Liquid Glass Settings Sheet (Strictly ABOVE bottom dock!)
    // -------------------------------------------------------------------------
    data class SettingsCallbacks(
        val getSaveMode: () -> RecordSaveMode,
        val setSaveMode: (RecordSaveMode) -> Unit,
        val getOutputFormat: () -> VideoOutputFormat,
        val setOutputFormat: (VideoOutputFormat) -> Unit,
        val getQuality: () -> VideoQualityPreset,
        val setQuality: (VideoQualityPreset) -> Unit,
        val getCodec: () -> VideoCodecChoice,
        val setCodec: (VideoCodecChoice) -> Unit,
        val getBitrate: () -> Int,
        val setBitrate: (Int) -> Unit,
        val getStabilization: () -> StabilizationMode,
        val setStabilization: (StabilizationMode) -> Unit,
        val getAudioNoiseMode: () -> AudioNoiseReductionMode,
        val setAudioNoiseMode: (AudioNoiseReductionMode) -> Unit,
        val getManual: () -> ManualProSettings,
        val updateManual: (ManualProSettings, Boolean) -> Unit,
        val getMonitors: () -> MonitorToggleState,
        val updateMonitors: (MonitorToggleState) -> Unit,
        val getCapabilities: () -> HardwareCapabilities,
        val getHwReport: () -> String
    )

    data class HardwareCapabilities(
        val supportsRaw: Boolean = true,
        val supportsHlg10: Boolean = true,
        val supports8k: Boolean = true,
        val supports4k120: Boolean = true,
        val supportsHighSpeed120: Boolean = false,
        val supportsTorch: Boolean = true,
        val supportsNativeNoiseSuppressor: Boolean = false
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
            goldActive: Boolean = false,
            externalRefreshers: MutableList<() -> Unit>? = null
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
            val refresh = {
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
            externalRefreshers?.add(refresh)
            for ((item, title) in items) {
                val tv = TextView(context).apply {
                    text = title
                    gravity = Gravity.CENTER
                    textSize = 10.8f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onPick(item)
                        if (externalRefreshers != null) {
                            externalRefreshers.forEach { r -> r() }
                        } else {
                            refresh()
                        }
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

        // Section 1: Video Output Container & Quality Tier (MP4 / MP4 Master Pro / WebM VP9)
        sectionTitle("Formato de Archivo de Video")
        val formatDetail = TextView(context).apply {
            text = "${cb.getOutputFormat().detail} · aplica resolución elegida"
            textSize = 10.5f
            setTextColor(GlassTokens.OPTICAL_GOLD)
            setPadding(dp(2), 0, 0, dp(4))
        }
        addSegmentedBar(
            items = listOf(
                VideoOutputFormat.MP4_STANDARD to "MP4 Estándar",
                VideoOutputFormat.MP4_CINEMA_MASTER to "MP4 Master",
                VideoOutputFormat.WEBM_VP9_OPUS to "WebM VP9"
            ),
            selected = cb.getOutputFormat,
            onPick = {
                cb.setOutputFormat(it)
                formatDetail.text = "${it.detail} · aplica resolución elegida"
            },
            goldActive = true
        )
        col.addView(formatDetail)

        val caps = cb.getCapabilities()

        // Section 2: Full Resolution & FPS Matrix (720p30, 1080p30/60, 4K30/60/120, 8K30)
        sectionTitle("Resolución y FPS (Aplicada al Formato)")
        val qualityRefreshers = mutableListOf<() -> Unit>()
        addSegmentedBar(
            items = listOf(
                VideoQualityPreset.HD_720P_30 to "720p30",
                VideoQualityPreset.FHD_1080P_30 to "1080p30",
                VideoQualityPreset.FHD_1080P_60 to "1080p60",
                VideoQualityPreset.UHD_4K_30 to "4K30"
            ),
            selected = cb.getQuality,
            onPick = cb.setQuality,
            externalRefreshers = qualityRefreshers
        )
        val label4k120 = when {
            caps.supports4k120 -> "4K120 Pro"
            caps.supportsHighSpeed120 -> "120fps HS"
            else -> "4K120 (Auto)"
        }
        val label8k = if (caps.supports8k) "8K30 Pro" else "8K (Auto)"
        addSegmentedBar(
            items = listOf(
                VideoQualityPreset.UHD_4K_60 to "4K60 Pro",
                VideoQualityPreset.UHD_4K_120 to label4k120,
                VideoQualityPreset.UHD_8K_30 to label8k
            ),
            selected = cb.getQuality,
            onPick = cb.setQuality,
            goldActive = true,
            externalRefreshers = qualityRefreshers
        )

        // Section 3: Dual Recording Output Mode (3 / 1 / 2 files)
        sectionTitle("Archivos de Grabación Dual")
        val saveDetail = TextView(context).apply {
            text = cb.getSaveMode().detail
            textSize = 10.5f
            setTextColor(GlassTokens.TEXT_SECONDARY)
            setPadding(dp(2), 0, 0, dp(4))
        }
        addSegmentedBar(
            items = listOf(
                RecordSaveMode.ALL_THREE_MP4 to "3 · Todo",
                RecordSaveMode.COMBINED_SINGLE_MP4 to "1 · Junto",
                RecordSaveMode.SEPARATE_DUAL_MP4 to "2 · A+B"
            ),
            selected = cb.getSaveMode,
            onPick = {
                cb.setSaveMode(it)
                saveDetail.text = it.detail
            }
        )
        col.addView(saveDetail)

        // Section 4: Stabilization (OIS / EIS+OIS / OFF)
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

        // Section 4b: Audio External Noise Reduction & Main Voice Isolation (Native HW DSP + On-Device STFT)
        sectionTitle("Audio: Reducción de Ruido y Voz Principal")
        val hwAudioTag = if (caps.supportsNativeNoiseSuppressor) "DSP Nativo + STFT" else "Procesador STFT en equipo"
        val audioDetail = TextView(context).apply {
            text = "${cb.getAudioNoiseMode().detail} ($hwAudioTag)"
            textSize = 10.2f
            setTextColor(GlassTokens.OPTICAL_GOLD)
            setPadding(dp(2), 0, 0, dp(4))
        }
        addSegmentedBar(
            items = listOf(
                AudioNoiseReductionMode.OFF to "Natural OFF",
                AudioNoiseReductionMode.HYBRID_VOICE to "Ruido Híbrido",
                AudioNoiseReductionMode.MAX_VOICE_ISOLATION to "Aislar Voz"
            ),
            selected = cb.getAudioNoiseMode,
            onPick = {
                cb.setAudioNoiseMode(it)
                audioDetail.text = "${it.detail} ($hwAudioTag)"
            },
            goldActive = true
        )
        col.addView(audioDetail)

        // Section 5: Codec & Bitrate (up to 200 Mbps Master!)
        sectionTitle("Códec MP4 y Bitrate")
        addSegmentedBar(
            items = listOf(
                VideoCodecChoice.HEVC_H265 to "HEVC H.265",
                VideoCodecChoice.AVC_H264 to "AVC H.264"
            ),
            selected = cb.getCodec,
            onPick = cb.setCodec
        )
        addSegmentedBar(
            items = listOf(20, 50, 80, 120, 160, 200).map { it to "${it}M" },
            selected = cb.getBitrate,
            onPick = cb.setBitrate
        )

        // Section 6: RAW DNG, Flash, HDR HLG10 & EXIF Frame
        sectionTitle("Foto RAW, Luz y Marco Óptico")
        val hwRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun addQuickToggle(
            label: String,
            supported: Boolean = true,
            unsupportedReason: String = "",
            isOn: () -> Boolean,
            onToggle: () -> Unit
        ) {
            val tv = TextView(context).apply {
                text = if (supported) label else "$label (N/A)"
                gravity = Gravity.CENTER
                textSize = 10.2f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(4), dp(9), dp(4), dp(9))
                alpha = if (supported) 1f else 0.45f
            }
            fun style() {
                val active = supported && isOn()
                tv.setTextColor(if (active) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY)
                tv.background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(if (active) GlassTokens.GOLD_GLASS_FILL else GlassTokens.SUBTLE_PILL_FILL)
                    setStroke(dp(1), if (active) GlassTokens.GOLD_RIM_STROKE else GlassTokens.SUBTLE_PILL_STROKE)
                }
            }
            tv.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                if (!supported) {
                    Toast.makeText(context, unsupportedReason.ifEmpty { "$label no soportado por este sensor" }, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                onToggle()
                style()
            }
            style()
            hwRow.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(5)
            })
        }
        addQuickToggle(
            label = "RAW DNG",
            supported = caps.supportsRaw,
            unsupportedReason = "Este sensor no expone captura RAW_SENSOR (.dng)",
            isOn = { cb.getManual().rawDngEnabled }
        ) {
            val m = cb.getManual()
            cb.updateManual(m.copy(rawDngEnabled = !m.rawDngEnabled), true)
        }
        addQuickToggle(
            label = "Flash LED",
            supported = caps.supportsTorch,
            unsupportedReason = "Flash LED disponible en cámara trasera",
            isOn = { cb.getManual().torchEnabled }
        ) {
            val m = cb.getManual()
            cb.updateManual(m.copy(torchEnabled = !m.torchEnabled), false)
        }
        addQuickToggle(
            label = "HLG 10-bit",
            supported = caps.supportsHlg10,
            unsupportedReason = "Este sensor no soporta perfil HDR HLG 10-bit",
            isOn = { cb.getManual().hdrHlg10Enabled }
        ) {
            val m = cb.getManual()
            cb.updateManual(m.copy(hdrHlg10Enabled = !m.hdrHlg10Enabled), true)
        }
        addQuickToggle(
            label = "Marco",
            supported = true,
            isOn = { cb.getManual().leicaWatermarkEnabled }
        ) {
            val m = cb.getManual()
            cb.updateManual(m.copy(leicaWatermarkEnabled = !m.leicaWatermarkEnabled), false)
        }
        col.addView(hwRow)

        // Section 7: Pro Cinema Monitors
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
        monHeaderRow.addView(TextView(context).apply {
            text = "Visor Puro (OFF)"
            textSize = 10.5f
            setTextColor(GlassTokens.OPTICAL_GOLD)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                cb.updateMonitors(MonitorToggleState(false, false, false, false, false, false))
                monitorUpdaters.forEach { u -> u() }
            }
        })
        col.addView(monHeaderRow)

        fun buildMonitorRow(items: List<Triple<String, (MonitorToggleState) -> Boolean, (MonitorToggleState) -> MonitorToggleState>>) {
            val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for ((title, getter, toggler) in items) {
                val tv = TextView(context).apply {
                    text = title
                    gravity = Gravity.CENTER
                    textSize = 10.8f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(dp(6), dp(8), dp(6), dp(8))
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

        // Section 8: Expandable Inline Camera2 HW Diagnostic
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
                cm.setPrimaryClip(ClipData.newPlainText("HyperDualCam_HW", cb.getHwReport()))
                Toast.makeText(context, "Informe copiado", Toast.LENGTH_SHORT).show()
            }
        }
        hwReportBox.addView(hwReportText)
        hwReportBox.addView(btnCopyHw, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        val btnExpandHw = TextView(context).apply {
            text = "Sensores, RAW, 8K/120fps y Estado Dual  ▸"
            textSize = 11.5f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(GlassTokens.SUBTLE_PILL_FILL)
                setStroke(dp(1), GlassTokens.SUBTLE_PILL_STROKE)
            }
            setOnClickListener {
                val open = hwReportBox.visibility != View.VISIBLE
                hwReportText.text = cb.getHwReport()
                hwReportBox.visibility = if (open) View.VISIBLE else View.GONE
                text = if (open) "Sensores, RAW, 8K/120fps y Estado Dual  ▾" else "Sensores, RAW, 8K/120fps y Estado Dual  ▸"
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
    // 4. Visual Quick Gallery Liquid Glass Sheet (Real Thumbnails + Format/Duration Badges)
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
            setPadding(dp(14), dp(10), dp(14), dp(14))
        }

        val handleWrap = FrameLayout(context).apply { setPadding(0, dp(2), 0, dp(8)) }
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
            text = "GALERÍA VISUAL HYPERDUALCAM (${items.size})"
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

            items.take(20).forEach { item ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(8), dp(10), dp(8))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(16).toFloat()
                        setColor(GlassTokens.SUBTLE_PILL_FILL)
                        setStroke(dp(1), GlassTokens.SUBTLE_PILL_STROKE)
                    }
                    setOnClickListener { openExactPreview(item) }
                }

                // 58dp x 58dp Visual Preview Thumbnail with Format Pill Overlay
                val thumbFrame = FrameLayout(context).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(0xFF141824.toInt())
                    }
                    clipToOutline = true
                }
                GlassUiHelpers.applyRoundedGlassShadow(thumbFrame, dp(12).toFloat(), 0f)

                val thumbImg = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                val badgePill = TextView(context).apply {
                    text = item.formatBadge
                    textSize = 8.5f
                    setTextColor(Color.WHITE)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(dp(5), dp(1), dp(5), dp(1))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(6).toFloat()
                        setColor(
                            when (item.formatBadge) {
                                "RAW" -> 0xDDF5C451.toInt()
                                "WEBM" -> 0xDD10B981.toInt()
                                "MASTER" -> 0xDDE2001A.toInt()
                                else -> 0xCC0D1018.toInt()
                            }
                        )
                    }
                    if (item.formatBadge == "RAW") setTextColor(Color.BLACK)
                }
                thumbFrame.addView(thumbImg, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                thumbFrame.addView(badgePill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                    rightMargin = dp(3)
                    bottomMargin = dp(3)
                })

                // Load cached or async visual thumbnail
                loadThumbnailInto(item.uri, item.isVideo, thumbImg)

                row.addView(thumbFrame, LinearLayout.LayoutParams(dp(58), dp(58)).apply { rightMargin = dp(10) })

                val infoCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                val durStr = if (item.isVideo && item.durationMs > 0L) {
                    val s = item.durationMs / 1000L
                    " · %02d:%02d".format(s / 60, s % 60)
                } else {
                    ""
                }
                infoCol.addView(TextView(context).apply {
                    text = if (item.roleLabel.isNotEmpty()) "${item.roleLabel}$durStr" else item.formatBadge
                    textSize = 12f
                    maxLines = 1
                    setTextColor(GlassTokens.TEXT_PRIMARY)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                })
                infoCol.addView(TextView(context).apply {
                    text = item.displayName
                    textSize = 10f
                    maxLines = 1
                    setTextColor(GlassTokens.TEXT_SECONDARY)
                })
                row.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                val mime = when {
                    item.isVideo && item.displayName.endsWith(".webm", ignoreCase = true) -> "video/webm"
                    item.isVideo -> "video/mp4"
                    item.displayName.endsWith(".dng", ignoreCase = true) -> "image/x-adobe-dng"
                    else -> "image/jpeg"
                }
                val btnShare = TextView(context).apply {
                    text = "Enviar"
                    textSize = 10.5f
                    setTextColor(GlassTokens.TEXT_PRIMARY)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(dp(10), dp(7), dp(10), dp(7))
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
                row.addView(btnShare, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6) })

                listCol.addView(row, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(7) })
            }
            scroll.addView(listCol)
            rootCard.addView(scroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        val screenH = context.resources.displayMetrics.heightPixels
        val availableH = (screenH - topClearancePx - bottomDockClearancePx - dp(12)).coerceAtLeast(dp(230))
        val maxH = minOf(availableH, (screenH * 0.52f).toInt())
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

    private fun loadThumbnailInto(uri: Uri, isVideo: Boolean, target: ImageView) {
        val key = uri.toString()
        val cached = thumbCache.get(key)
        if (cached != null && !cached.isRecycled) {
            target.setImageBitmap(cached)
            return
        }
        target.tag = key
        thread(isDaemon = true) {
            val bmp = decodeMediaThumbnail(uri, isVideo)
            if (bmp != null) {
                thumbCache.put(key, bmp)
                mainHandler.post {
                    if (target.tag == key) {
                        target.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private fun decodeMediaThumbnail(uri: Uri, isVideo: Boolean): Bitmap? {
        return try {
            if (isVideo) {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(context, uri)
                    val frame = mmr.getFrameAtTime(250_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: mmr.getFrameAtTime(0L)
                    frame?.let {
                        val scaled = Bitmap.createScaledBitmap(it, 160, 160, true)
                        if (scaled !== it) it.recycle()
                        scaled
                    }
                } finally {
                    try { mmr.release() } catch (_: Throwable) {}
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                val minSide = minOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                var sample = 1
                while (minSide / sample > 240) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            }
        } catch (_: Throwable) {
            null
        }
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
