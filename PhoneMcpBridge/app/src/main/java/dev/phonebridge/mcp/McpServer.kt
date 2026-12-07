package dev.phonebridge.mcp

import android.content.Intent
import android.content.pm.PackageManager
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoHTTPD.Response.Status
import org.json.JSONArray
import org.json.JSONObject

/**
 * Minimal MCP server (Streamable HTTP, JSON responses only) bound to localhost.
 * POST /mcp with "Authorization: Bearer <token>".
 */
class McpServer(port: Int, private val token: String) : NanoHTTPD("127.0.0.1", port) {

    override fun serve(session: IHTTPSession): Response {
        if (session.uri.trimEnd('/') != "/mcp") return plain(Status.NOT_FOUND, "not found")
        if (session.headers["authorization"] != "Bearer $token") {
            return plain(Status.UNAUTHORIZED, "unauthorized")
        }
        return when (session.method) {
            Method.DELETE -> plain(Status.OK, "")
            Method.POST -> handlePost(session)
            else -> plain(Status.METHOD_NOT_ALLOWED, "use POST")
        }
    }

    private fun handlePost(session: IHTTPSession): Response {
        val files = HashMap<String, String>()
        val body = try {
            session.parseBody(files)
            files["postData"]
        } catch (e: Exception) {
            null
        } ?: return plain(Status.BAD_REQUEST, "empty body")

        return try {
            val trimmed = body.trim()
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                val out = JSONArray()
                for (i in 0 until arr.length()) handle(arr.getJSONObject(i))?.let { out.put(it) }
                if (out.length() == 0) plain(Status.ACCEPTED, "")
                else json(out.toString())
            } else {
                val res = handle(JSONObject(trimmed))
                if (res == null) plain(Status.ACCEPTED, "") else json(res.toString())
            }
        } catch (e: Exception) {
            json(rpcError(null, -32700, "Parse error: ${e.message}").toString())
        }
    }

    private fun handle(req: JSONObject): JSONObject? {
        val id = req.opt("id")
        if (id == null || id == JSONObject.NULL) return null // notification
        val method = req.optString("method")
        val params = req.optJSONObject("params") ?: JSONObject()
        return try {
            val result: JSONObject = when (method) {
                "initialize" -> JSONObject()
                    .put("protocolVersion", params.optString("protocolVersion", "2025-03-26"))
                    .put("capabilities", JSONObject().put("tools", JSONObject()))
                    .put("serverInfo", JSONObject().put("name", "phone-mcp-bridge").put("version", "1.0"))
                "ping" -> JSONObject()
                "tools/list" -> JSONObject().put("tools", toolList())
                "tools/call" -> callTool(
                    params.getString("name"),
                    params.optJSONObject("arguments") ?: JSONObject()
                )
                else -> return rpcError(id, -32601, "Method not found: $method")
            }
            JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)
        } catch (e: Exception) {
            rpcError(id, -32603, e.message ?: "internal error")
        }
    }

    // ---------- Tools ----------

    private fun prop(type: String, desc: String) =
        JSONObject().put("type", type).put("description", desc)

    private fun tool(
        name: String,
        desc: String,
        props: JSONObject = JSONObject(),
        required: List<String> = emptyList()
    ) = JSONObject()
        .put("name", name)
        .put("description", desc)
        .put(
            "inputSchema", JSONObject()
                .put("type", "object")
                .put("properties", props)
                .put("required", JSONArray(required))
        )

    private fun toolList(): JSONArray {
        val xy = JSONObject()
            .put("x", prop("number", "X in screen pixels"))
            .put("y", prop("number", "Y in screen pixels"))
        return JSONArray()
            .put(tool("get_screen_tree", "Text dump of visible UI elements with center coordinates and flags. Prefer this over screenshots."))
            .put(tool("screenshot", "Take a screenshot (JPEG, downscaled). Tap coordinates always use real screen pixels."))
            .put(tool("tap", "Tap at coordinates.", xy, listOf("x", "y")))
            .put(
                tool(
                    "long_press", "Long press at coordinates.",
                    JSONObject().put("x", prop("number", "X")).put("y", prop("number", "Y"))
                        .put("duration_ms", prop("number", "Default 800")),
                    listOf("x", "y")
                )
            )
            .put(
                tool(
                    "swipe", "Swipe between two points (use for scrolling).",
                    JSONObject().put("x1", prop("number", "Start X")).put("y1", prop("number", "Start Y"))
                        .put("x2", prop("number", "End X")).put("y2", prop("number", "End Y"))
                        .put("duration_ms", prop("number", "Default 300")),
                    listOf("x1", "y1", "x2", "y2")
                )
            )
            .put(
                tool(
                    "type_text", "Type into the focused (or first visible) text field.",
                    JSONObject().put("text", prop("string", "Text to enter"))
                        .put("append", prop("boolean", "Append instead of replace. Default false")),
                    listOf("text")
                )
            )
            .put(
                tool(
                    "click_text", "Click the first element whose text/description contains the string.",
                    JSONObject().put("text", prop("string", "Text to find")), listOf("text")
                )
            )
            .put(
                tool(
                    "press_key", "Global action: back, home, recents, notifications, quick_settings, power_dialog, lock_screen.",
                    JSONObject().put("key", prop("string", "Key name")), listOf("key")
                )
            )
            .put(
                tool(
                    "open_app", "Launch an app by package name (see list_apps).",
                    JSONObject().put("package", prop("string", "Package name, e.g. com.android.chrome")),
                    listOf("package")
                )
            )
            .put(
                tool(
                    "list_apps", "List launchable apps (label and package).",
                    JSONObject().put("query", prop("string", "Optional filter on label or package"))
                )
            )
            .put(
                tool(
                    "wait", "Wait before the next action (max 10000 ms).",
                    JSONObject().put("ms", prop("number", "Milliseconds")), listOf("ms")
                )
            )
    }

    private fun textResult(s: String, isError: Boolean = false) = JSONObject()
        .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", s)))
        .put("isError", isError)

    private fun callTool(name: String, args: JSONObject): JSONObject {
        val svc = BridgeAccessibilityService.instance
            ?: return textResult(
                "Accessibility service is not enabled. On the phone: Settings > Accessibility > Phone MCP Bridge > turn on.",
                true
            )
        return try {
            when (name) {
                "get_screen_tree" -> textResult(svc.screenTree())
                "screenshot" -> {
                    val (b64, w, h) = svc.screenshotJpegBase64()
                    val (sw, sh) = svc.screenSize()
                    JSONObject().put(
                        "content", JSONArray()
                            .put(
                                JSONObject().put("type", "text").put(
                                    "text",
                                    "Real screen ${sw}x${sh}px; image scaled to ${w}x${h}. Use real-screen pixels for taps."
                                )
                            )
                            .put(JSONObject().put("type", "image").put("data", b64).put("mimeType", "image/jpeg"))
                    ).put("isError", false)
                }
                "tap" -> textResult(
                    if (svc.tap(args.getDouble("x").toFloat(), args.getDouble("y").toFloat())) "Tapped" else "Tap failed",
                )
                "long_press" -> textResult(
                    if (svc.longPress(
                            args.getDouble("x").toFloat(), args.getDouble("y").toFloat(),
                            args.optLong("duration_ms", 800)
                        )
                    ) "Long pressed" else "Long press failed"
                )
                "swipe" -> textResult(
                    if (svc.swipe(
                            args.getDouble("x1").toFloat(), args.getDouble("y1").toFloat(),
                            args.getDouble("x2").toFloat(), args.getDouble("y2").toFloat(),
                            args.optLong("duration_ms", 300)
                        )
                    ) "Swiped" else "Swipe failed"
                )
                "type_text" -> textResult(
                    if (svc.typeText(args.getString("text"), args.optBoolean("append", false)))
                        "Typed" else "No editable field found or set-text failed"
                )
                "click_text" -> textResult(svc.clickText(args.getString("text")))
                "press_key" -> textResult(
                    if (svc.pressKey(args.getString("key"))) "Done" else "Unknown key or action failed"
                )
                "open_app" -> {
                    val pkg = args.getString("package")
                    val intent = svc.packageManager.getLaunchIntentForPackage(pkg)
                        ?: return textResult("No launchable app: $pkg", true)
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    svc.startActivity(intent)
                    textResult("Launched $pkg")
                }
                "list_apps" -> {
                    val q = args.optString("query", "").lowercase()
                    val pm = svc.packageManager
                    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    val lines = pm.queryIntentActivities(launcher, PackageManager.MATCH_ALL)
                        .map { "${it.loadLabel(pm)} | ${it.activityInfo.packageName}" }
                        .filter { q.isEmpty() || it.lowercase().contains(q) }
                        .sorted()
                    textResult(if (lines.isEmpty()) "No matches" else lines.joinToString("\n"))
                }
                "wait" -> {
                    Thread.sleep(args.optLong("ms", 500).coerceIn(0, 10000))
                    textResult("Waited")
                }
                else -> textResult("Unknown tool: $name", true)
            }
        } catch (e: Exception) {
            textResult("Error: ${e.message}", true)
        }
    }

    // ---------- HTTP helpers ----------

    private fun json(s: String): Response =
        NanoHTTPD.newFixedLengthResponse(Status.OK, "application/json", s)

    private fun plain(status: Status, msg: String): Response =
        NanoHTTPD.newFixedLengthResponse(status, "text/plain", msg)

    private fun rpcError(id: Any?, code: Int, msg: String) = JSONObject()
        .put("jsonrpc", "2.0")
        .put("id", id ?: JSONObject.NULL)
        .put("error", JSONObject().put("code", code).put("message", msg))
}
