package dev.phonebridge.mcp

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.GestureResultCallback
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class BridgeAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: BridgeAccessibilityService? = null
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    // ---------- Screen reading ----------

    fun screenSize(): Pair<Int, Int> {
        val m = resources.displayMetrics
        return Pair(m.widthPixels, m.heightPixels)
    }

    fun screenTree(): String {
        val root = rootInActiveWindow
            ?: return "No active window (screen off, or the app blocks accessibility)."
        val (w, h) = screenSize()
        val sb = StringBuilder()
        sb.append("screen=${w}x${h} package=${root.packageName}\n")
        var count = 0

        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (count > 400 || depth > 40) return
            val text = n.text?.toString()?.take(120)
            val desc = n.contentDescription?.toString()?.take(120)
            val interesting = !text.isNullOrBlank() || !desc.isNullOrBlank() ||
                n.isClickable || n.isEditable || n.isScrollable || n.isCheckable
            if (interesting && n.isVisibleToUser) {
                val r = Rect()
                n.getBoundsInScreen(r)
                val flags = buildList {
                    if (n.isClickable) add("click")
                    if (n.isEditable) add("edit")
                    if (n.isScrollable) add("scroll")
                    if (n.isCheckable) add(if (n.isChecked) "checked" else "unchecked")
                    if (n.isFocused) add("focused")
                }.joinToString(",")
                sb.append("  ".repeat(minOf(depth, 6)))
                sb.append(n.className?.toString()?.substringAfterLast('.') ?: "View")
                if (!text.isNullOrBlank()) sb.append(" \"").append(text).append("\"")
                if (!desc.isNullOrBlank()) sb.append(" desc=\"").append(desc).append("\"")
                n.viewIdResourceName?.let { sb.append(" id=").append(it) }
                sb.append(" @(${r.centerX()},${r.centerY()})")
                if (flags.isNotEmpty()) sb.append(" [").append(flags).append("]")
                sb.append("\n")
                count++
            }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                walk(c, depth + 1)
            }
        }
        walk(root, 0)
        if (count > 400) sb.append("... truncated at 400 nodes\n")
        return sb.toString()
    }

    fun screenshotJpegBase64(maxWidth: Int = 720): Triple<String, Int, Int> {
        if (Build.VERSION.SDK_INT < 30) {
            throw IllegalStateException("Screenshots need Android 11 or newer")
        }
        val latch = CountDownLatch(1)
        var bitmap: Bitmap? = null
        var failure: String? = null
        val executor = Executors.newSingleThreadExecutor()
        takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                try {
                    val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                    bitmap = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    hw?.recycle()
                } catch (e: Exception) {
                    failure = e.message
                } finally {
                    result.hardwareBuffer.close()
                    latch.countDown()
                }
            }

            override fun onFailure(errorCode: Int) {
                failure = "takeScreenshot failed, code $errorCode (app may block screenshots, or calls are too frequent)"
                latch.countDown()
            }
        })
        if (!latch.await(5, TimeUnit.SECONDS)) failure = "Screenshot timed out"
        executor.shutdown()
        val bmp = bitmap ?: throw IllegalStateException(failure ?: "Screenshot failed")
        val ratio = if (bmp.width > maxWidth) maxWidth.toFloat() / bmp.width else 1f
        val scaled = if (ratio < 1f) {
            Bitmap.createScaledBitmap(bmp, (bmp.width * ratio).toInt(), (bmp.height * ratio).toInt(), true)
        } else bmp
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 60, out)
        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        val result = Triple(b64, scaled.width, scaled.height)
        if (scaled !== bmp) scaled.recycle()
        bmp.recycle()
        return result
    }

    // ---------- Gestures ----------

    private fun dispatch(path: Path, durationMs: Long): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(1)))
            .build()
        val started = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                ok = true
                latch.countDown()
            }

            override fun onCancelled(g: GestureDescription?) {
                latch.countDown()
            }
        }, null)
        if (!started) return false
        latch.await(durationMs + 3000, TimeUnit.MILLISECONDS)
        return ok
    }

    fun tap(x: Float, y: Float): Boolean =
        dispatch(Path().apply { moveTo(x, y) }, 50)

    fun longPress(x: Float, y: Float, durationMs: Long): Boolean =
        dispatch(Path().apply { moveTo(x, y) }, durationMs)

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean =
        dispatch(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, durationMs)

    // ---------- Text / nodes ----------

    private fun findEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            findEditable(node.getChild(i))?.let { return it }
        }
        return null
    }

    fun typeText(text: String, append: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findEditable(root)
            ?: return false
        val current = if (append) (node.text?.toString() ?: "") else ""
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, current + text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun clickText(text: String): String {
        val root = rootInActiveWindow ?: return "No active window"
        val matches = root.findAccessibilityNodeInfosByText(text)
        if (matches.isNullOrEmpty()) return "No node matching \"$text\""
        val target = matches.first()
        var n: AccessibilityNodeInfo? = target
        while (n != null) {
            if (n.isClickable) {
                return if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) "Clicked \"$text\"" else "Click action failed"
            }
            n = n.parent
        }
        val r = Rect()
        target.getBoundsInScreen(r)
        return if (tap(r.centerX().toFloat(), r.centerY().toFloat())) {
            "Tapped center of \"$text\" at (${r.centerX()},${r.centerY()})"
        } else "Tap failed"
    }

    fun pressKey(key: String): Boolean {
        val action = when (key.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog" -> GLOBAL_ACTION_POWER_DIALOG
            "lock_screen" -> GLOBAL_ACTION_LOCK_SCREEN
            else -> return false
        }
        return performGlobalAction(action)
    }
}
