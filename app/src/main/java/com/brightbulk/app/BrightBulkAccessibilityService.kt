package com.brightbulk.app

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * Optional navigation helper for users who rely on accessibility services.
 *
 * It intentionally does NOT read message content, does NOT click send
 * buttons, and does NOT automate WhatsApp or any other messaging app.
 * Automated sending in Bright Bulk happens only through official APIs.
 */
class BrightBulkAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        Log.i(TAG, "Accessibility helper connected (navigation only)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No-op by design: no content reading, no automated clicks.
    }

    override fun onInterrupt() {
        Log.i(TAG, "Accessibility helper interrupted")
    }

    private companion object { const val TAG = "BrightBulkA11y" }
}
