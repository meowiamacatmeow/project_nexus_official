package com.example.nexus

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.example.nexus.onboarding.OnboardingState
import com.example.nexus.onboarding.OnboardingStep
import com.example.nexus.onboarding.SystemPermissionHelper
import com.example.nexus.security.PermissionDecision
import com.example.nexus.security.PermissionManager
import com.example.nexus.security.PermissionPolicy
import com.example.nexus.security.PermissionScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NexusOnboardingAndPermissionsTests {

    @Test
    fun wizardState_progressesThroughAllSevenStepsAndCompletes() {
        var state = OnboardingState()
        assertFalse(state.completed)
        assertEquals(OnboardingStep.WELCOME, state.currentStep)
        assertEquals(7, OnboardingStep.entries.size)
        assertTrue(state.isFirstStep)

        // Back at first step stays at first step
        assertEquals(OnboardingStep.WELCOME, state.withBack().currentStep)

        // Walk forward through all 7 steps
        repeat(OnboardingStep.entries.size - 1) {
            state = state.withNext()
            assertFalse("Should not complete before finishing last step", state.completed)
        }
        assertEquals(OnboardingStep.SAFETY_DEFAULTS, state.currentStep)
        assertTrue(state.isLastStep)

        // Back from last step returns to APP_ALLOWLIST
        assertEquals(OnboardingStep.APP_ALLOWLIST, state.withBack().currentStep)

        // Next on last step completes wizard
        state = state.withNext()
        assertTrue(state.completed)

        // Re-opening preserves skipped steps and allowlist
        val reopened = state
            .copy(
                skippedSteps = setOf(OnboardingStep.NOTIFICATIONS),
                allowedAppPackages = setOf("com.example.notes")
            )
            .reopenedAt(OnboardingStep.WORKSPACE_FOLDER)
        assertEquals(OnboardingStep.WORKSPACE_FOLDER, reopened.currentStep)
        assertTrue(reopened.isStepSkipped(OnboardingStep.NOTIFICATIONS))
        assertEquals(setOf("com.example.notes"), reopened.allowedAppPackages)
    }

    @Test
    fun wizardSkippedSteps_everyStepIsSkippableAndRoundTrips() {
        var state = OnboardingState()
        OnboardingStep.entries.forEach { step ->
            assertEquals(step, state.currentStep)
            state = state.withSkipCurrent()
            assertTrue("Step $step should be marked skipped", state.isStepSkipped(step))
        }
        assertTrue(state.completed)
        assertEquals(OnboardingStep.entries.toSet(), state.skippedSteps)

        // Completing a step clears it from skippedSteps
        val cleared = state.withStepCompleted(OnboardingStep.WORKSPACE_FOLDER)
        assertFalse(cleared.isStepSkipped(OnboardingStep.WORKSPACE_FOLDER))
        assertTrue(cleared.isStepSkipped(OnboardingStep.PHONE_CONTROL))

        // Serialization round-trip ignores invalid tokens
        val serialized = OnboardingState.serializeSkippedSteps(cleared.skippedSteps)
        val parsed = OnboardingState.parseSkippedSteps("$serialized,UNKNOWN_STEP, ")
        assertEquals(cleared.skippedSteps, parsed)
    }

    @Test
    fun appAllowlist_defaultsEmptyAndValidatesPackageNames() {
        var state = OnboardingState()
        assertTrue(state.allowedAppPackages.isEmpty())

        state = state.withAppToggled("com.android.calendar", allowed = true)
        state = state.withAppToggled("org.mozilla.firefox", allowed = true)
        assertEquals(setOf("com.android.calendar", "org.mozilla.firefox"), state.allowedAppPackages)

        state = state.withAppToggled("com.android.calendar", allowed = false)
        assertEquals(setOf("org.mozilla.firefox"), state.allowedAppPackages)

        val serialized = OnboardingState.serializeAllowedPackages(state.allowedAppPackages)
        val parsed = OnboardingState.parseAllowedPackages("$serialized,bad pkg!,com.valid.app,../hack")
        assertEquals(setOf("org.mozilla.firefox", "com.valid.app"), parsed)
    }

    @Test
    fun riskyScopes_defaultToAskAndCannotBeSetToAllow() = runBlocking {
        val manager = PermissionManager(auditLogDao = null)
        val expectedRisky = setOf(
            PermissionScope.WORKSPACE_DELETE,
            PermissionScope.ACTION_SEND,
            PermissionScope.ACTION_PAY,
            PermissionScope.ACTION_DELETE,
            PermissionScope.ACTION_INSTALL,
            PermissionScope.ACTION_POST,
            PermissionScope.ACTION_SETTINGS_CHANGE,
            PermissionScope.LINUX_COMMAND
        )
        assertEquals(expectedRisky, PermissionScope.entries.filter { it.risky }.toSet())

        expectedRisky.forEach { scope ->
            // Default policy is ASK
            assertEquals(PermissionPolicy.ASK, manager.policies.value[scope])

            // Cannot be set to ALLOW from wizard or security screen
            assertFalse(manager.setPolicy(scope, PermissionPolicy.ALLOW, fromWizard = true))
            assertEquals(PermissionPolicy.ASK, manager.policies.value[scope])
            assertFalse(manager.setPolicy(scope, PermissionPolicy.ALLOW, fromWizard = false))
            assertEquals(PermissionPolicy.ASK, manager.policies.value[scope])

            // Evaluation always requires approval
            val decision = manager.evaluate(scope, consequential = true)
            assertTrue("Expected RequiresApproval for $scope", decision is PermissionDecision.RequiresApproval)

            // Can be restricted to DENY and returned to ASK
            assertTrue(manager.setPolicy(scope, PermissionPolicy.DENY, fromWizard = true))
            assertEquals(PermissionPolicy.DENY, manager.policies.value[scope])
            assertTrue(manager.evaluate(scope, consequential = true) is PermissionDecision.Denied)
            assertTrue(manager.setPolicy(scope, PermissionPolicy.ASK, fromWizard = true))
            assertEquals(PermissionPolicy.ASK, manager.policies.value[scope])
        }
    }

    @Test
    fun permissionManager_clampsTamperedRiskyPoliciesAndResetsDefaults() = runBlocking {
        val manager = PermissionManager(auditLogDao = null)
        manager.loadPolicies(
            "action_pay=ALLOW;action_send=ALLOW;action_delete=ALLOW;action_install=ALLOW;" +
                "action_post=ALLOW;action_settings_change=ALLOW;workspace_delete=ALLOW;shell_exec=ALLOW;" +
                "workspace_read=DENY"
        )

        PermissionScope.entries.filter { it.risky }.forEach { scope ->
            assertEquals("Tampered $scope must clamp back to ASK", PermissionPolicy.ASK, manager.policies.value[scope])
        }
        assertEquals(PermissionPolicy.DENY, manager.policies.value[PermissionScope.SHELL_EXEC])
        assertEquals(PermissionPolicy.DENY, manager.policies.value[PermissionScope.WORKSPACE_READ])

        manager.resetToSafetyDefaults()
        assertEquals(PermissionPolicy.ALLOW, manager.policies.value[PermissionScope.WORKSPACE_READ])
        assertEquals(PermissionPolicy.DENY, manager.policies.value[PermissionScope.SHELL_EXEC])
        PermissionScope.entries.filter { it.risky }.forEach { scope ->
            assertEquals(PermissionPolicy.ASK, manager.policies.value[scope])
        }
    }

    @Test
    fun manifest_declaresPostNotificationsAndNoBroadOrRestrictedPermissions() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val perms = info.requestedPermissions?.toSet().orEmpty()
        assertTrue("POST_NOTIFICATIONS should be declared", perms.contains("android.permission.POST_NOTIFICATIONS"))
        assertFalse("QUERY_ALL_PACKAGES must not be declared", perms.contains("android.permission.QUERY_ALL_PACKAGES"))
        assertFalse("READ_EXTERNAL_STORAGE must not be declared", perms.contains("android.permission.READ_EXTERNAL_STORAGE"))
        assertFalse("READ_MEDIA_IMAGES must not be declared", perms.contains("android.permission.READ_MEDIA_IMAGES"))
        assertFalse("READ_MEDIA_VIDEO must not be declared", perms.contains("android.permission.READ_MEDIA_VIDEO"))
    }

    @Test
    fun systemPermissionHelper_inspectsSnapshotForApi36() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val snap = SystemPermissionHelper.inspectAll(
            context = context,
            workspaceSafLinked = false,
            workspaceFolderLabel = "App Documents"
        )
        assertEquals(36, snap.apiLevel)
        assertTrue(snap.notificationsRequiresRuntime)
        assertTrue(snap.restrictedSettingsApplicable)
        assertFalse(snap.workspaceSafLinked)
        assertEquals("App Documents", snap.workspaceFolderLabel)
    }
}
