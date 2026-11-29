package dev.kidguard

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Calendar

/**
 * An app we suspended (DevicePolicyManager.setPackagesSuspended) opened from outside our launcher shows Android's stock
 * "App paused / blocked by your admin" dialog, which a DPC cannot give a text or a time (SuspendDialogInfo is
 * PackageManager API behind SUSPEND_APPS, system only). So: [update] keeps the reasons Guard just enforced, [onEvent]
 * (from Acc.onAccessibilityEvent) spots that dialog and shows our own line: app, reason, when it opens again.
 */
object SuspendHint {
    @Volatile private var reasons: Map<String, String> = emptyMap()
    private var lastShown = 0L

    /** Guard tick: [want] = package -> reason code for the apps suspended now. */
    fun update(want: Map<String, String>) { reasons = want }

    fun onEvent(svc: AccessibilityService, e: AccessibilityEvent) {
        // Silent: no popup or toast when a suspended app is opened.
    }
}
