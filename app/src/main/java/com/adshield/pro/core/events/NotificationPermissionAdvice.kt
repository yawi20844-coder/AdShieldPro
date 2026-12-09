package com.adshield.pro.core.events

/**
 * Explains a missing notification permission instead of failing silently (R9-10, Round 9).
 *
 * On Android 13+ the maintenance notification is simply dropped when POST_NOTIFICATIONS is denied,
 * and the worker returned as if it had reported something. A silent success that never told the
 * user anything is worse than an explained skip.
 */
object NotificationPermissionAdvice {

    const val ANDROID_13_API = 33

    data class Advice(
        val permissionRequired: Boolean,
        val shouldPost: Boolean,
        val note: String,
    )

    fun advice(sdkInt: Int, permissionGranted: Boolean): Advice {
        val required = sdkInt >= ANDROID_13_API
        if (!required) return Advice(false, true, "")
        return if (permissionGranted) {
            Advice(true, true, "")
        } else {
            Advice(
                permissionRequired = true,
                shouldPost = false,
                note = "Notifications are off for AdShield Pro, so this report was recorded but not shown. Enable them in Settings › Apps › AdShield Pro › Notifications.",
            )
        }
    }
}
