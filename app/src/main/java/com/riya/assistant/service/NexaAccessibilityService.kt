package com.riya.assistant.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

class NexaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: NexaAccessibilityService? = null
            private set

        @Volatile
        var currentForegroundPackage: String = ""
            private set

        // Apps where the whole feed is swipe-based.
        private val REELS_PACKAGES = setOf(
            "com.instagram.android",
            "com.facebook.katana",
            "com.snapchat.android"
        )
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"

        /**
         * True when a vertical swipe is the right "next/previous":
         * Instagram/Facebook/Snapchat, or YouTube *only while Shorts is on screen*.
         * Normal YouTube videos use the media session instead.
         */
        fun isReelsAppActive(): Boolean {
            val pkg = instance?.livePackage() ?: currentForegroundPackage
            if (pkg in REELS_PACKAGES) return true
            if (pkg == YOUTUBE_PACKAGE) return instance?.isShortsOnScreen() == true
            return false
        }

        fun isYoutubeForeground(): Boolean = (instance?.livePackage() ?: currentForegroundPackage) == YOUTUBE_PACKAGE

        /** Apps where a single centre tap toggles play/pause on the current reel/short. */
        fun isTapPauseAppActive(): Boolean {
            val pkg = instance?.livePackage() ?: currentForegroundPackage
            if (pkg == "com.instagram.android" || pkg == "com.facebook.katana") return true
            if (pkg == YOUTUBE_PACKAGE) return instance?.isShortsOnScreen() == true
            return false
        }

        private fun isIgnoredPackage(pkg: String): Boolean =
            pkg.contains("systemui") || pkg.contains("inputmethod") || pkg.contains("keyboard")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }


    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only a real window change counts as "the foreground app changed";
        // background content updates (notifications, keyboard, other apps) must not overwrite it.
        runCatching {
            if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
            val pkg = event.packageName?.toString().orEmpty()
            if (pkg.isNotBlank() && pkg != packageName && !isIgnoredPackage(pkg)) {
                currentForegroundPackage = pkg
            }
        }
    }

    /** Package of the app actually on screen right now (ignores Nexa, system UI and keyboards). */
    fun livePackage(): String {
        val live = rootInActiveWindow?.packageName?.toString().orEmpty()
        return if (live.isBlank() || live == packageName || isIgnoredPackage(live)) currentForegroundPackage else live
    }

    fun tapScreenCenter(): Boolean {
        val dm = resources.displayMetrics
        val path = Path().apply { moveTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.45f) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    override fun onInterrupt() {}

    fun captureScreenNow(onResult: (Boolean, String) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                takeScreenshot(
                    android.view.Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            runCatching {
                                val hwBuffer = screenshot.hardwareBuffer
                                val bitmap = android.graphics.Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                    ?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                                hwBuffer.close()
                                if (bitmap != null) {
                                    val savedPath = saveScreenshotToPictures(bitmap)
                                    bitmap.recycle()
                                    if (savedPath != null) {
                                        onResult(true, "Screenshot saved.")
                                    } else {
                                        onResult(false, "Captured screenshot, but could not save image.")
                                    }
                                } else {
                                    onResult(false, "Could not decode screenshot image.")
                                }
                            }.onFailure {
                                onResult(false, "Screenshot failed: ${it.localizedMessage ?: "error"}")
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            val ok = performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                            if (ok) onResult(true, "Taking screenshot.")
                            else onResult(false, "Screenshot failed (code $errorCode).")
                        }
                    }
                )
            }.onFailure {
                val ok = performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                onResult(ok, if (ok) "Taking screenshot." else "Enable Meghna Accessibility service to take screenshots.")
            }
        } else {
            val ok = performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            onResult(ok, if (ok) "Taking screenshot." else "Enable Meghna Accessibility service to take screenshots.")
        }
    }

    private fun saveScreenshotToPictures(bitmap: android.graphics.Bitmap): String? {
        return runCatching {
            val filename = "Meghna_Screenshot_${System.currentTimeMillis()}.png"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, filename)
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/MeghnaScreenshots")
                    put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = contentResolver
                val uri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                }
                values.clear()
                values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri.toString()
            } else {
                @Suppress("DEPRECATION")
                val dir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_PICTURES), "MeghnaScreenshots")
                if (!dir.exists()) dir.mkdirs()
                val file = java.io.File(dir, filename)
                java.io.FileOutputStream(file).use { out ->
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                }
                file.absolutePath
            }
        }.getOrNull()
    }


    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** Best-effort Shorts detection via view ids (YouTube ids contain "reel" / "shorts"). */
    fun isShortsOnScreen(): Boolean {
        val root = rootInActiveWindow ?: return false
        var visited = 0
        fun walk(node: AccessibilityNodeInfo?, depth: Int): Boolean {
            if (node == null || depth > 14 || visited++ > 600) return false
            val id = node.viewIdResourceName.orEmpty().lowercase()
            if (id.contains("reel_player") || id.contains("shorts") || id.contains("reel_watch")) return true
            for (i in 0 until node.childCount) {
                if (walk(node.getChild(i), depth + 1)) return true
            }
            return false
        }
        return walk(root, 0)
    }

    // ---- System navigation (works in ANY app) ----
    fun pressBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun pressHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    // ---- Search inside whatever app is open ----
    private fun nodeText(n: AccessibilityNodeInfo): String = buildString {
        append(n.text?.toString().orEmpty()).append(' ')
        append(n.contentDescription?.toString().orEmpty()).append(' ')
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) append(n.hintText?.toString().orEmpty()).append(' ')
        append(n.viewIdResourceName.orEmpty())
    }.lowercase()

    private inline fun bfs(root: AccessibilityNodeInfo, limit: Int = 900, visit: (AccessibilityNodeInfo) -> Boolean) {
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var seen = 0
        while (queue.isNotEmpty() && seen++ < limit) {
            val n = queue.removeFirst()
            if (visit(n)) return
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
    }

    /** An editable field that looks like a search box (hint/id/text mentions search/query). */
    private fun findSearchField(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        bfs(root) { n ->
            if (n.isEditable && n.isVisibleToUser) {
                val t = nodeText(n)
                var score = 0
                if (t.contains("search") || t.contains("query")) score += 3
                if (t.contains("url_bar") || t.contains("omnibox")) score += 3
                if (n.isFocused && score > 0) score += 1
                if (score > bestScore) { best = n; bestScore = score }
            }
            false
        }
        return best
    }

    /** A tappable search icon / bar that opens the real search field. */
    private fun findSearchOpener(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var found: AccessibilityNodeInfo? = null
        bfs(root) { n ->
            if (!n.isEditable && n.isVisibleToUser && nodeText(n).contains("search")) {
                var cur: AccessibilityNodeInfo? = n
                while (cur != null) {
                    if (cur.isClickable && cur.isEnabled) { found = cur; return@bfs true }
                    cur = cur.parent
                }
            }
            false
        }
        return found
    }

    private fun clickSearchSubmit(root: AccessibilityNodeInfo): Boolean {
        var clicked = false
        bfs(root) { n ->
            val t = nodeText(n)
            if (!n.isEditable && n.isVisibleToUser && (t.contains("search") || t.contains("go ") || t.endsWith(" go")) && !t.contains("history")) {
                var cur: AccessibilityNodeInfo? = n
                while (cur != null) {
                    if (cur.isClickable && cur.isEnabled) {
                        clicked = cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        return@bfs true
                    }
                    cur = cur.parent
                }
            }
            false
        }
        return clicked
    }

    /**
     * Types [query] into the search box of the foreground app and submits it.
     * Waits for the app to finish loading and taps a search icon first if needed.
     */
    suspend fun searchInCurrentApp(query: String): Boolean {
        for (attempt in 0 until 10) {
            val root = rootInActiveWindow
            if (root != null && root.packageName?.toString() != packageName) {
                val field = findSearchField(root)
                if (field != null) {
                    field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    delay(300)
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
                    }
                    val typed = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    if (!typed) { delay(400); continue }
                    delay(450)
                    var submitted = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        submitted = field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    }
                    if (!submitted) rootInActiveWindow?.let { submitted = clickSearchSubmit(it) }
                    return true
                }
                if (attempt < 8) findSearchOpener(root)?.let {
                    it.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    delay(800)
                    return@let
                }
            }
            delay(500)
        }
        return false
    }

    fun swipeNextReel(): Boolean = performVerticalSwipe(upward = true)

    fun swipePreviousReel(): Boolean = performVerticalSwipe(upward = false)

    private fun performVerticalSwipe(upward: Boolean): Boolean {
        val dm = resources.displayMetrics
        val centerX = dm.widthPixels * 0.5f
        val startY = if (upward) dm.heightPixels * 0.78f else dm.heightPixels * 0.30f
        val endY = if (upward) dm.heightPixels * 0.25f else dm.heightPixels * 0.75f

        val path = Path().apply {
            moveTo(centerX, startY)
            lineTo(centerX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 220L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun lockDeviceScreen(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
            false
        }
    }

    fun typeTextInActiveApp(spokenText: String, append: Boolean = true): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetInput = findFocusedOrFirstEditableNode(root) ?: return false

        if (!targetInput.isFocused) {
            targetInput.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            targetInput.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }

        val existing = targetInput.text?.toString().orEmpty()
        val hint = targetInput.hintText?.toString().orEmpty()
        val cleanExisting = if (existing == hint) "" else existing

        val finalText = if (append && cleanExisting.isNotBlank()) {
            "$cleanExisting ${spokenText.trim()}"
        } else {
            spokenText.trim()
        }

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText)
        }
        return targetInput.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Best-effort: swipe up to reveal the PIN pad, then tap each digit. Needs a numeric PIN. */
    suspend fun unlockWithPin(pin: String): Boolean {
        if (pin.isEmpty() || !pin.all { it.isDigit() }) return false
        // Reveal the bouncer (PIN pad) by swiping up from the bottom.
        val dm = resources.displayMetrics
        val path = Path().apply {
            moveTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.85f)
            lineTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.25f)
        }
        dispatchGesture(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 250L)).build(),
            null, null
        )
        delay(900)

        var keypadRoot: AccessibilityNodeInfo? = null
        repeat(6) {
            keypadRoot = findKeypadRoot()
            if (keypadRoot != null) return@repeat
            delay(400)
        }
        if (keypadRoot == null) return false

        for (digit in pin) {
            val root = findKeypadRoot() ?: return false
            if (!clickKey(root, digit.toString())) return false
            delay(180)
        }
        // Many devices auto-submit; tap Enter if it exists.
        findKeypadRoot()?.let { clickKey(it, "enter") }
        return true
    }

    private fun findKeypadRoot(): AccessibilityNodeInfo? {
        val candidates = buildList {
            rootInActiveWindow?.let { add(it) }
            windows.forEach { w -> w.root?.let { add(it) } }
        }
        return candidates.firstOrNull { hasDigitKeys(it) }
    }

    private fun hasDigitKeys(root: AccessibilityNodeInfo): Boolean {
        var found = 0
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val label = keyLabel(n)
            if (label.length == 1 && label[0].isDigit()) found++
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return found >= 9
    }

    private fun keyLabel(n: AccessibilityNodeInfo): String =
        (n.text?.toString()?.trim().takeUnless { it.isNullOrEmpty() }
            ?: n.contentDescription?.toString()?.trim().orEmpty()).lowercase()

    private fun clickKey(root: AccessibilityNodeInfo, label: String): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val l = keyLabel(n)
            val viewId = n.viewIdResourceName?.lowercase().orEmpty()
            val match = l == label || (label == "enter" && (viewId.endsWith("key_enter") || l == "confirm" || l == "ok"))
            if (match) {
                var cur: AccessibilityNodeInfo? = n
                while (cur != null) {
                    if (cur.isClickable && cur.isEnabled && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true
                    }
                    cur = cur.parent
                }
                val rect = android.graphics.Rect()
                n.getBoundsInScreen(rect)
                if (!rect.isEmpty) {
                    val tapPath = Path().apply { moveTo(rect.exactCenterX(), rect.exactCenterY()) }
                    dispatchGesture(
                        GestureDescription.Builder()
                            .addStroke(GestureDescription.StrokeDescription(tapPath, 0L, 90L)).build(),
                        null, null
                    )
                    return true
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return label == "enter" // Enter is optional
    }

    fun clearActiveInputText(): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetInput = findFocusedOrFirstEditableNode(root) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
        }
        return targetInput.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun clickSendButtonInActiveApp(): Boolean {
        val root = rootInActiveWindow ?: return false
        val sendNode = findSendButtonNode(root) ?: return false

        var current: AccessibilityNodeInfo? = sendNode
        while (current != null) {
            if (current.isClickable && current.isEnabled) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return false
    }

    private fun findFocusedOrFirstEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { focused ->
            if (focused.isEditable) return focused
        }
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isEditable && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun findSendButtonNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val sendKeywords = listOf("send", "submit", "post")
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var fallbackCandidate: AccessibilityNodeInfo? = null

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && node.isEnabled) {
                val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                val text = node.text?.toString()?.lowercase().orEmpty()
                val viewId = node.viewIdResourceName?.lowercase().orEmpty()

                val isExactSend = desc == "send" || text == "send" ||
                    viewId.endsWith(":id/send") || viewId.endsWith(":id/send_button") ||
                    viewId.contains("send_btn") || viewId.contains("button_send")

                if (isExactSend) return node

                if (fallbackCandidate == null && sendKeywords.any { kw ->
                        desc.contains(kw) || text == kw || viewId.contains(kw)
                    }
                ) {
                    fallbackCandidate = node
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return fallbackCandidate
    }
}
