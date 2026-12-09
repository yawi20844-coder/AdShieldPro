package com.adshield.pro.core.setup

/**
 * Models first-run readiness as a plan with real gates (R17-F01).
 *
 * The app has no first-run flow at all: VPN consent is requested when the user happens to tap start,
 * `POST_NOTIFICATIONS` is never requested, battery-optimisation exemption belongs to no screen, and
 * nothing states whether protection can actually run. "Ready" is therefore an assumption rather than
 * an observation — and this program does not ship assumptions presented as state.
 *
 * Three rules shape the plan:
 *
 *  - **Required is small and real.** VPN consent, starting protection and verifying resolution. Every
 *    other step is optional and can never block readiness.
 *  - **Blocked means blocked.** A step whose prerequisite is missing is reported as `BLOCKED` with the
 *    prerequisite named, not as "pending", because the difference is what the user must do.
 *  - **Completion is derived, never stored.** There is no "onboarding done" flag: revoking consent
 *    makes the app incomplete again, which is the truth.
 *
 * Pure and deterministic; platform state arrives as booleans and an SDK level, so every branch is
 * testable on the JVM.
 */
object SetupPlan {

    /** `Build.VERSION_CODES.TIRAMISU`; `POST_NOTIFICATIONS` does not exist below it. */
    const val SDK_TIRAMISU = 33

    enum class Step(val required: Boolean, val order: Int) {
        VPN_CONSENT(true, 0),
        START_PROTECTION(true, 1),
        NOTIFICATIONS(false, 2),
        BATTERY_EXEMPTION(false, 3),
        ALWAYS_ON(false, 4),
        VERIFY_RESOLUTION(true, 5)
    }

    enum class Status { DONE, PENDING, BLOCKED, NOT_APPLICABLE }

    data class Device(
        val sdkInt: Int = SDK_TIRAMISU,
        val vpnConsentGranted: Boolean = false,
        val notificationsGranted: Boolean = false,
        val batteryOptimizationIgnored: Boolean = false,
        val alwaysOnSupported: Boolean = false,
        val alwaysOnEnabled: Boolean = false,
        val networkAvailable: Boolean = true,
        val protectionRunning: Boolean = false,
        val resolutionVerified: Boolean = false,
        /** False when the platform will not allow this app's tunnel at all. */
        val vpnCapable: Boolean = true
    )

    data class StepState(val step: Step, val status: Status, val reason: String)

    data class Plan(
        val steps: List<StepState>,
        /** True when the tunnel may be started right now. */
        val readyToProtect: Boolean,
        /** True when every required step is done. */
        val setupComplete: Boolean,
        val notes: List<String>
    ) {
        fun statusOf(step: Step): Status = steps.first { it.step == step }.status

        fun pendingRequired(): List<Step> =
            steps.filter { it.step.required && it.status != Status.DONE }.map { it.step }

        /** Done over required, measured rather than animated. */
        fun requiredProgress(): Int = steps.count { it.step.required && it.status == Status.DONE }

        fun requiredTotal(): Int = steps.count { it.step.required }

        fun describeForUser(): String = when {
            setupComplete -> "Setup is complete: protection can run."
            statusOf(Step.VPN_CONSENT) != Status.DONE ->
                "Protection cannot start yet: Android has not been given permission for this app's VPN."
            else -> "Setup is not complete: ${pendingRequired().size} required step(s) remain."
        }
    }

    fun plan(device: Device): Plan {
        val steps = ArrayList<StepState>()
        val notes = ArrayList<String>()

        // 1. VPN consent.
        steps.add(
            when {
                !device.vpnCapable -> StepState(
                    Step.VPN_CONSENT,
                    Status.BLOCKED,
                    "this device or profile does not allow another VPN to be established"
                )
                device.vpnConsentGranted -> StepState(Step.VPN_CONSENT, Status.DONE, "Android has been given permission for this VPN")
                else -> StepState(
                    Step.VPN_CONSENT,
                    Status.PENDING,
                    "Android will show its own VPN consent dialog; without it the tunnel cannot start"
                )
            }
        )

        // 2. Starting protection.
        steps.add(
            when {
                !device.vpnCapable -> StepState(Step.START_PROTECTION, Status.BLOCKED, "the VPN step is blocked on this device")
                !device.vpnConsentGranted -> StepState(
                    Step.START_PROTECTION,
                    Status.BLOCKED,
                    "blocked by VPN consent: grant it first"
                )
                device.protectionRunning -> StepState(Step.START_PROTECTION, Status.DONE, "protection is running")
                else -> StepState(Step.START_PROTECTION, Status.PENDING, "tap start to begin filtering")
            }
        )

        // 3. Notifications: exists only from API 33, and never blocks readiness.
        steps.add(
            when {
                device.sdkInt < SDK_TIRAMISU -> StepState(
                    Step.NOTIFICATIONS,
                    Status.NOT_APPLICABLE,
                    "this Android version does not require a notification permission"
                )
                device.notificationsGranted -> StepState(Step.NOTIFICATIONS, Status.DONE, "notifications are allowed")
                else -> StepState(
                    Step.NOTIFICATIONS,
                    Status.PENDING,
                    "optional: without it the app cannot show its status or warn you when protection stops"
                )
            }
        )

        // 4. Battery exemption: optional, explained, never automatic.
        steps.add(
            if (device.batteryOptimizationIgnored) {
                StepState(Step.BATTERY_EXEMPTION, Status.DONE, "this app is exempt from battery optimisation")
            } else {
                StepState(
                    Step.BATTERY_EXEMPTION,
                    Status.PENDING,
                    "optional: without it the system may defer background refreshes on a low battery"
                )
            }
        )

        // 5. Always-on: only offered where the platform supports it.
        steps.add(
            when {
                !device.alwaysOnSupported -> StepState(
                    Step.ALWAYS_ON,
                    Status.NOT_APPLICABLE,
                    "this device or profile does not support always-on VPN"
                )
                device.alwaysOnEnabled -> StepState(Step.ALWAYS_ON, Status.DONE, "always-on VPN is enabled")
                else -> StepState(Step.ALWAYS_ON, Status.PENDING, "optional: enable always-on VPN in system settings to reconnect automatically")
            }
        )

        // 6. Verification: needs a network, and never claims success without one.
        steps.add(
            when {
                !device.networkAvailable -> StepState(
                    Step.VERIFY_RESOLUTION,
                    Status.BLOCKED,
                    "there is no network right now, so a test lookup cannot succeed"
                )
                device.resolutionVerified -> StepState(Step.VERIFY_RESOLUTION, Status.DONE, "a test lookup succeeded")
                else -> StepState(Step.VERIFY_RESOLUTION, Status.PENDING, "run the test lookup to confirm resolution works")
            }
        )

        val ordered = steps.sortedBy { it.step.order }
        val readyToProtect = device.vpnCapable && device.vpnConsentGranted
        val setupComplete = ordered.none { it.step.required && it.status != Status.DONE }

        val optionalPending = ordered.count { !it.step.required && it.status == Status.PENDING }
        if (optionalPending > 0) {
            notes.add("$optionalPending optional step(s) are available; none of them blocks protection")
        }
        if (!device.networkAvailable) {
            notes.add("verification is blocked until a network is available; setup cannot be called complete without it")
        }
        if (ordered.any { it.status == Status.BLOCKED }) {
            notes.add("a blocked step names its prerequisite; granting it is the next action")
        }

        return Plan(ordered, readyToProtect, setupComplete, notes)
    }
}
