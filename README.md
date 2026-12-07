# Phone MCP Bridge

Android app that runs a local MCP server (127.0.0.1:8765/mcp) and controls the phone through an AccessibilityService. Connect OpenCode (or any MCP client) from Termux.

## Build
Push this folder to a GitHub repo. Actions builds the debug APK (Actions tab > latest run > Artifacts).

## Setup on the phone
1. Install the APK.
2. Android 13+: sideloaded apps get "Restricted setting". Open Settings > Apps > Phone MCP Bridge > three-dot menu > Allow restricted settings.
3. Settings > Accessibility > Phone MCP Bridge > turn on.
4. Open the app, tap Start server.
5. Tap "Copy OpenCode config", paste it into ~/.config/opencode/opencode.json in Termux.
6. Run opencode in Termux.

## Tools exposed
get_screen_tree, screenshot, tap, long_press, swipe, type_text, click_text, press_key, open_app, list_apps, wait.

## Security
- Bound to localhost only, bearer-token protected.
- Anything holding the token can control your phone. Regenerate it if it leaks.
- Don't let the agent act unsupervised in banking or messaging apps.

## Limits
- Screenshots need Android 11+; some apps (FLAG_SECURE) block them.
- Keep the app and Termux out of battery optimization or Android may kill them.
