package dev.phonebridge.mcp

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var configView: TextView
    private lateinit var toggle: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        col.addView(TextView(this).apply {
            text = "Phone MCP Bridge"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
        })
        status = TextView(this).apply { setPadding(0, pad / 2, 0, pad / 2) }
        col.addView(status)

        toggle = Button(this).apply {
            setOnClickListener {
                if (McpService.running) {
                    startService(Intent(this@MainActivity, McpService::class.java).setAction(McpService.ACTION_STOP))
                } else {
                    startForegroundService(Intent(this@MainActivity, McpService::class.java))
                }
                postDelayed({ refresh() }, 600)
            }
        }
        col.addView(toggle)

        col.addView(Button(this).apply {
            text = "Open accessibility settings"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        col.addView(Button(this).apply {
            text = "Copy OpenCode config"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("opencode", opencodeConfig()))
                Toast.makeText(this@MainActivity, "Copied", Toast.LENGTH_SHORT).show()
            }
        })
        col.addView(Button(this).apply {
            text = "Regenerate token"
            setOnClickListener {
                Config.regenerateToken(this@MainActivity)
                Toast.makeText(this@MainActivity, "New token. Restart the server and update OpenCode.", Toast.LENGTH_LONG).show()
                refresh()
            }
        })
        configView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(0, pad, 0, 0)
        }
        col.addView(configView)

        setContentView(ScrollView(this).apply { addView(col) })

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun opencodeConfig(): String = """
{
  "${'$'}schema": "https://opencode.ai/config.json",
  "mcp": {
    "phone": {
      "type": "remote",
      "url": "http://127.0.0.1:${Config.port(this)}/mcp",
      "headers": { "Authorization": "Bearer ${Config.token(this)}" },
      "enabled": true
    }
  }
}
""".trimIndent()

    private fun refresh() {
        val a11y = BridgeAccessibilityService.instance != null
        status.text = "Server: " + (if (McpService.running) "RUNNING" else "stopped") +
            "\nAccessibility: " + (if (a11y) "enabled" else "NOT enabled") +
            "\nEndpoint: http://127.0.0.1:${Config.port(this)}/mcp"
        toggle.text = if (McpService.running) "Stop server" else "Start server"
        configView.text = "~/.config/opencode/opencode.json\n\n" + opencodeConfig()
    }
}
