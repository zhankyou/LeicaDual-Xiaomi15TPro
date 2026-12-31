package com.hyperdualcam.xiaomi15tpro

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.system.exitProcess

class HyperDualApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val fullTrace = buildString {
                    appendLine("LeicaDual 15T Pro v3.1.0 — Diagnóstico de Error")
                    appendLine(OriginProvenanceSeal.diagnosticTag())
                    appendLine("Dispositivo: ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})")
                    appendLine("Hilo: ${thread.name}")
                    appendLine("----------------------------------------")
                    append(sw.toString())
                }
                val intent = Intent(applicationContext, CrashReportActivity::class.java).apply {
                    putExtra(CrashReportActivity.EXTRA_TRACE, fullTrace)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                applicationContext.startActivity(intent)
                Process.killProcess(Process.myPid())
                exitProcess(10)
            } catch (_: Throwable) {
                previousHandler?.uncaughtException(thread, throwable)
            }
        }
    }
}

class CrashReportActivity : Activity() {
    companion object {
        const val EXTRA_TRACE = "extra_trace"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val trace = intent?.getStringExtra(EXTRA_TRACE) ?: "Sin detalles adicionales."
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D0F14"))
            setPadding(dp(18), dp(48), dp(18), dp(24))
        }

        root.addView(TextView(this).apply {
            text = "Diagnóstico LeicaDual 15T Pro"
            setTextColor(Color.parseColor("#E2001A"))
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
        })

        root.addView(TextView(this).apply {
            text = "Se detectó una excepción inesperada. Copia este registro para solucionarlo al instante o toca Reintentar:"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            setPadding(0, dp(6), 0, dp(12))
        })

        val scroll = ScrollView(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#161922"))
                setStroke(dp(1), Color.parseColor("#2D3342"))
            }
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        scroll.addView(TextView(this).apply {
            text = trace
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        })
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
        }

        val btnCopy = TextView(this).apply {
            text = "Copiar Error"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#E2001A"))
            }
            setOnClickListener {
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("CrashLog", trace))
                Toast.makeText(this@CrashReportActivity, "Registro copiado al portapapeles", Toast.LENGTH_SHORT).show()
            }
        }

        val btnRestart = TextView(this).apply {
            text = "Reintentar Abrir"
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#F5C451"))
            }
            setOnClickListener {
                val restartIntent = Intent(this@CrashReportActivity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                startActivity(restartIntent)
                finish()
            }
        }

        btnRow.addView(btnCopy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        btnRow.addView(btnRestart, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(btnRow)

        setContentView(root)
    }
}
