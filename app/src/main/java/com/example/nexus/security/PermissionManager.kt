package com.example.nexus.security

import com.example.nexus.data.AuditLogDao
import com.example.nexus.data.AuditLogEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

enum class PermissionScope(
    val key: String,
    val label: String,
    val defaultPolicy: PermissionPolicy,
    val locked: Boolean = false,
    val risky: Boolean = false
) {
    WORKSPACE_READ("workspace_read", "Workspace Read", PermissionPolicy.ALLOW),
    WORKSPACE_WRITE("workspace_write", "Workspace Write", PermissionPolicy.ASK),
    WORKSPACE_DELETE("workspace_delete", "Workspace Delete", PermissionPolicy.ASK, risky = true),
    ANDROID_STORAGE_READ("android_storage_read", "Android Storage Read", PermissionPolicy.ALLOW),
    ANDROID_STORAGE_WRITE("android_storage_write", "Android Storage Write", PermissionPolicy.ASK),
    RESTRICTED_TERMINAL("restricted_terminal", "Allowlisted Terminal", PermissionPolicy.ALLOW),
    SCRIPT_EXEC("script_exec", "Sandboxed Script Run", PermissionPolicy.ASK),
    MEMORY_READ("memory_read", "Memory Read", PermissionPolicy.ALLOW),
    MEMORY_WRITE("memory_write", "Memory Write", PermissionPolicy.ALLOW),
    TASK_MANAGE("task_manage", "Tasks & Reminders", PermissionPolicy.ALLOW),
    WEB_RESEARCH("web_research", "Web / AI Research", PermissionPolicy.ALLOW),
    ACTION_SEND("action_send", "Send Messages / Emails", PermissionPolicy.ASK, risky = true),
    ACTION_PAY("action_pay", "Payments & Purchases", PermissionPolicy.ASK, risky = true),
    ACTION_DELETE("action_delete", "Delete External Data", PermissionPolicy.ASK, risky = true),
    ACTION_INSTALL("action_install", "Install / Uninstall Apps", PermissionPolicy.ASK, risky = true),
    ACTION_POST("action_post", "Post / Publish Content", PermissionPolicy.ASK, risky = true),
    ACTION_SETTINGS_CHANGE("action_settings_change", "Change System Settings", PermissionPolicy.ASK, risky = true),
    LINUX_COMMAND("linux_command", "Linux / Termux Command", PermissionPolicy.ASK, risky = true),
    SHELL_EXEC("shell_exec", "Arbitrary Shell Exec", PermissionPolicy.DENY, locked = true)
}

enum class PermissionPolicy {
    ALLOW,
    ASK,
    DENY
}

data class PendingApproval(
    val id: String = UUID.randomUUID().toString().take(8),
    val toolName: String,
    val scope: PermissionScope,
    val summary: String,
    val params: Map<String, String>,
    val taskId: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

sealed interface PermissionDecision {
    data object Allowed : PermissionDecision
    data class RequiresApproval(val reason: String) : PermissionDecision
    data class Denied(val reason: String) : PermissionDecision
}

class PermissionManager(
    private val auditLogDao: AuditLogDao? = null
) {
    private val _policies = MutableStateFlow(defaultPolicyMap())
    val policies: StateFlow<Map<PermissionScope, PermissionPolicy>> = _policies.asStateFlow()

    private val _pendingApprovals = MutableStateFlow<List<PendingApproval>>(emptyList())
    val pendingApprovals: StateFlow<List<PendingApproval>> = _pendingApprovals.asStateFlow()

    fun loadPolicies(serialized: String) {
        if (serialized.isBlank()) return
        val updated = defaultPolicyMap().toMutableMap()
        serialized.split(";").forEach { entry ->
            val parts = entry.split("=")
            if (parts.size == 2) {
                val scope = PermissionScope.entries.find { it.key == parts[0] }
                val policy = runCatching { PermissionPolicy.valueOf(parts[1]) }.getOrNull()
                if (scope != null && policy != null && !scope.locked) {
                    updated[scope] = if (scope.risky && policy == PermissionPolicy.ALLOW) {
                        PermissionPolicy.ASK
                    } else {
                        policy
                    }
                }
            }
        }
        updated[PermissionScope.SHELL_EXEC] = PermissionPolicy.DENY
        PermissionScope.entries.filter { it.risky }.forEach { riskyScope ->
            if (updated[riskyScope] == PermissionPolicy.ALLOW) {
                updated[riskyScope] = PermissionPolicy.ASK
            }
        }
        _policies.value = updated
    }

    fun serializePolicies(): String {
        return _policies.value.entries.joinToString(";") { "${it.key.key}=${it.value.name}" }
    }

    suspend fun setPolicy(
        scope: PermissionScope,
        policy: PermissionPolicy,
        fromWizard: Boolean = false
    ): Boolean {
        if (scope.locked || scope == PermissionScope.SHELL_EXEC) {
            recordAudit(
                action = "policy_change_blocked",
                scope = scope.key,
                decision = "DENIED",
                detail = "Attempted to unlock permanently locked scope ${scope.key}"
            )
            return false
        }
        if (scope.risky && policy == PermissionPolicy.ALLOW) {
            val source = if (fromWizard) "onboarding wizard" else "security policy"
            recordAudit(
                action = "risky_policy_allow_blocked",
                scope = scope.key,
                decision = "DENIED",
                detail = "Risky scope ${scope.label} cannot be set to ALLOW from $source; kept on ASK/DENY"
            )
            return false
        }
        val next = _policies.value.toMutableMap()
        next[scope] = policy
        _policies.value = next
        recordAudit(
            action = "policy_updated",
            scope = scope.key,
            decision = policy.name,
            detail = "Scope ${scope.label} set to ${policy.name}"
        )
        return true
    }

    suspend fun resetToSafetyDefaults() {
        _policies.value = defaultPolicyMap()
        recordAudit(
            action = "safety_defaults_restored",
            scope = "system",
            decision = "ALLOWED",
            detail = "Restored default least-privilege policies; all risky scopes on ASK, shell_exec locked to DENY."
        )
    }

    fun evaluate(scope: PermissionScope, consequential: Boolean): PermissionDecision {
        if (scope == PermissionScope.SHELL_EXEC || scope.locked) {
            return PermissionDecision.Denied("${scope.label} is permanently locked to DENY.")
        }
        val policy = _policies.value[scope] ?: scope.defaultPolicy
        return when (policy) {
            PermissionPolicy.DENY -> PermissionDecision.Denied("${scope.label} is denied by security policy.")
            PermissionPolicy.ASK -> PermissionDecision.RequiresApproval("${scope.label} requires explicit user approval.")
            PermissionPolicy.ALLOW -> if (scope.risky || (consequential && scope == PermissionScope.WORKSPACE_DELETE)) {
                PermissionDecision.RequiresApproval("Risky action (${scope.label}) always requires explicit confirmation.")
            } else {
                PermissionDecision.Allowed
            }
        }
    }

    suspend fun enqueueApproval(approval: PendingApproval) {
        _pendingApprovals.value = _pendingApprovals.value + approval
        recordAudit(
            action = approval.toolName,
            scope = approval.scope.key,
            decision = "AWAITING_APPROVAL",
            detail = approval.summary
        )
    }

    fun consumeApproval(id: String): PendingApproval? {
        val target = _pendingApprovals.value.find { it.id == id } ?: return null
        _pendingApprovals.value = _pendingApprovals.value.filterNot { it.id == id }
        return target
    }

    suspend fun rejectApproval(id: String): PendingApproval? {
        val target = consumeApproval(id) ?: return null
        recordAudit(
            action = target.toolName,
            scope = target.scope.key,
            decision = "REJECTED",
            detail = "User rejected: ${target.summary}"
        )
        return target
    }

    suspend fun recordAudit(action: String, scope: String, decision: String, detail: String) {
        val dao = auditLogDao ?: return
        dao.insert(
            AuditLogEntity(
                action = action,
                scope = scope,
                decision = decision,
                detail = detail
            )
        )
        dao.pruneOldLogs(MAX_AUDIT_LOG_ENTRIES)
    }

    companion object {
        const val MAX_AUDIT_LOG_ENTRIES = 500

        fun defaultPolicyMap(): Map<PermissionScope, PermissionPolicy> =
            PermissionScope.entries.associateWith { it.defaultPolicy }
    }
}
