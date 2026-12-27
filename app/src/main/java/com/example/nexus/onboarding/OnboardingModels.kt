package com.example.nexus.onboarding

enum class OnboardingStep(
    val title: String,
    val shortLabel: String,
    val description: String
) {
    WELCOME(
        title = "Welcome & Limits",
        shortLabel = "Welcome",
        description = "Local-first architecture, sandbox boundaries, and privacy defaults."
    ),
    AI_PROVIDER(
        title = "AI Provider Setup",
        shortLabel = "AI Setup",
        description = "Choose offline Local llama.cpp, OpenRouter Cloud, or optional Gemini."
    ),
    NOTIFICATIONS(
        title = "Notifications",
        shortLabel = "Alerts",
        description = "Optional runtime permission (Android 13+) for download and task alerts."
    ),
    WORKSPACE_FOLDER(
        title = "Workspace Folder",
        shortLabel = "Folder",
        description = "Optionally link a shared folder via zero-permission Android SAF."
    ),
    PHONE_CONTROL(
        title = "Optional Phone Control",
        shortLabel = "Control",
        description = "Review risks and deep-link to system Accessibility, App Info, Overlay, and Battery settings."
    ),
    APP_ALLOWLIST(
        title = "Per-App Allowlist",
        shortLabel = "Apps",
        description = "Pick individual apps allowed for future phone-control tasks. Never allows all."
    ),
    SAFETY_DEFAULTS(
        title = "Safety Defaults",
        shortLabel = "Safety",
        description = "Risky actions (send, pay, delete, install, post, settings) always require ASK."
    );

    companion object {
        fun fromIndex(index: Int): OnboardingStep =
            entries[index.coerceIn(0, entries.lastIndex)]
    }
}

data class OnboardingState(
    val completed: Boolean = false,
    val currentStep: OnboardingStep = OnboardingStep.WELCOME,
    val skippedSteps: Set<OnboardingStep> = emptySet(),
    val allowedAppPackages: Set<String> = emptySet()
) {
    val isFirstStep: Boolean get() = currentStep == OnboardingStep.entries.first()
    val isLastStep: Boolean get() = currentStep == OnboardingStep.entries.last()
    val progressFraction: Float
        get() = (currentStep.ordinal + 1).toFloat() / OnboardingStep.entries.size.toFloat()

    fun isStepSkipped(step: OnboardingStep): Boolean = step in skippedSteps

    fun withNext(): OnboardingState =
        if (isLastStep) copy(completed = true)
        else copy(currentStep = OnboardingStep.fromIndex(currentStep.ordinal + 1))

    fun withBack(): OnboardingState =
        if (isFirstStep) this
        else copy(currentStep = OnboardingStep.fromIndex(currentStep.ordinal - 1))

    fun withSkipCurrent(): OnboardingState {
        val nextSkipped = skippedSteps + currentStep
        return if (isLastStep) {
            copy(skippedSteps = nextSkipped, completed = true)
        } else {
            copy(
                skippedSteps = nextSkipped,
                currentStep = OnboardingStep.fromIndex(currentStep.ordinal + 1)
            )
        }
    }

    fun withStepCompleted(step: OnboardingStep): OnboardingState =
        copy(skippedSteps = skippedSteps - step)

    fun withAppToggled(packageName: String, allowed: Boolean): OnboardingState {
        val clean = packageName.trim()
        if (clean.isEmpty()) return this
        val next = if (allowed) allowedAppPackages + clean else allowedAppPackages - clean
        return copy(allowedAppPackages = next)
    }

    fun reopenedAt(step: OnboardingStep = OnboardingStep.WELCOME): OnboardingState =
        copy(currentStep = step)

    companion object {
        fun parseSkippedSteps(raw: String): Set<OnboardingStep> {
            if (raw.isBlank()) return emptySet()
            return raw.split(",")
                .mapNotNull { token -> runCatching { OnboardingStep.valueOf(token.trim()) }.getOrNull() }
                .toSet()
        }

        fun serializeSkippedSteps(steps: Set<OnboardingStep>): String =
            steps.sortedBy { it.ordinal }.joinToString(",") { it.name }

        fun parseAllowedPackages(raw: String): Set<String> {
            if (raw.isBlank()) return emptySet()
            return raw.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() && PACKAGE_REGEX.matches(it) }
                .toSet()
        }

        fun serializeAllowedPackages(packages: Set<String>): String =
            packages.map { it.trim() }
                .filter { it.isNotEmpty() && PACKAGE_REGEX.matches(it) }
                .sorted()
                .joinToString(",")

        private val PACKAGE_REGEX = Regex("^[a-zA-Z0-9._-]+$")
    }
}

data class LaunchableAppInfo(
    val packageName: String,
    val label: String
)

data class SystemPermissionSnapshot(
    val notificationsGranted: Boolean,
    val notificationsRequiresRuntime: Boolean,
    val workspaceSafLinked: Boolean,
    val workspaceFolderLabel: String,
    val termuxInstalled: Boolean,
    val termuxRunCommandGranted: Boolean,
    val accessibilityEnabled: Boolean,
    val overlayGranted: Boolean,
    val batteryOptimizationIgnored: Boolean,
    val apiLevel: Int,
    val checkedAt: Long = System.currentTimeMillis()
) {
    /**
     * Android does not expose a public API to read the "Allow restricted settings" toggle state,
     * so we honestly note that the user must verify it manually in App Info on Android 13+.
     */
    val restrictedSettingsApplicable: Boolean
        get() = apiLevel >= 33
}
