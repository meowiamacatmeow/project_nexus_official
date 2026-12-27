package com.example.nexus.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.nexus.security.PendingApproval
import com.example.nexus.terminal.LinuxCommandPolicy
import com.example.nexus.terminal.LinuxCommandRisk
import com.example.nexus.terminal.ShellBackendType
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NexusAmber
import com.example.ui.theme.NexusCoral
import com.example.ui.theme.NexusEmerald

/**
 * Mandatory approval dialog for the `linux_command` agent tool.
 * Always displays the full, untruncated, scrollable command along with target backend,
 * risk tags, prominent warnings for COMPLEX and pipe-to-shell HIGH RISK commands, and workspace path.
 */
@Composable
fun LinuxCommandApprovalDialog(
    approval: PendingApproval,
    sharedWorkspacePath: String,
    onApprove: () -> Unit,
    onReject: () -> Unit
) {
    val command = approval.params["command"].orEmpty()
    val backendRaw = approval.params["backend"].orEmpty()
    val backendType = ShellBackendType.fromStored(backendRaw)
    val risks = LinuxCommandPolicy.classifyRisks(command)
    val isComplex = LinuxCommandRisk.COMPLEX in risks
    val isHighRisk = LinuxCommandRisk.HIGH_RISK in risks

    AlertDialog(
        onDismissRequest = onReject,
        icon = {
            Icon(
                imageVector = if (risks.isNotEmpty()) Icons.Filled.Warning else Icons.Filled.Security,
                contentDescription = null,
                tint = when {
                    isHighRisk || isComplex -> NexusCoral
                    risks.isNotEmpty() -> NexusAmber
                    else -> NexusAmber
                }
            )
        },
        title = {
            Text(
                text = when {
                    isHighRisk -> "High-Risk Linux Command"
                    isComplex -> "Complex Linux Command"
                    else -> "Approve Linux Command?"
                },
                style = MaterialTheme.typography.titleLarge,
                color = if (isHighRisk) NexusCoral else MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "Backend: ${backendType.displayName}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )

                if (isHighRisk) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = NexusCoral.copy(alpha = 0.2f),
                        border = BorderStroke(1.5.dp, NexusCoral),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("linux_approval_high_risk_warning")
                    ) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier.padding(10.dp)
                        ) {
                            Icon(Icons.Filled.Warning, contentDescription = null, tint = NexusCoral)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "HIGH RISK: Piping curl/wget directly into a shell executes unreviewed remote code. Reject unless you explicitly trust the source and inspected the script.",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = NexusCoral
                            )
                        }
                    }
                }

                if (isComplex) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = NexusAmber.copy(alpha = 0.18f),
                        border = BorderStroke(1.5.dp, NexusAmber),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("linux_approval_complex_warning")
                    ) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier.padding(10.dp)
                        ) {
                            Icon(Icons.Filled.Warning, contentDescription = null, tint = NexusAmber)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "COMPLEX COMMAND: Contains dynamic execution (subshell, backticks, eval, pipe-to-shell, python -c, or base64 decode pipe). Review every character carefully before approving.",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = NexusAmber
                            )
                        }
                    }
                }

                if (risks.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        risks.forEach { risk ->
                            val chipColor = if (risk == LinuxCommandRisk.HIGH_RISK || risk == LinuxCommandRisk.DELETE || risk == LinuxCommandRisk.COMPLEX) {
                                NexusCoral
                            } else {
                                NexusAmber
                            }
                            Surface(
                                shape = MaterialTheme.shapes.extraSmall,
                                color = chipColor.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, chipColor.copy(alpha = 0.65f))
                            ) {
                                Text(
                                    text = risk.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = chipColor,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = "Risk level: Standard (always requires approval)",
                        style = MaterialTheme.typography.labelMedium,
                        color = NexusAmber
                    )
                }

                // Always show the FULL untruncated command inside a scrollable, selectable container
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp)
                    ) {
                        SelectionContainer {
                            Text(
                                text = command,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("linux_approval_full_command")
                            )
                        }
                    }
                }

                Text(
                    text = "Full command length: ${command.length} chars (not truncated)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Workspace: ${sharedWorkspacePath.ifBlank { "(default shared folder)" }}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Every linux_command run is recorded in the Security audit log. AI shell_exec remains permanently locked to DENY.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onApprove,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (risks.isNotEmpty()) NexusCoral else NexusEmerald
                ),
                modifier = Modifier.testTag("linux_approval_approve_button")
            ) {
                Text("Approve & Run")
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onReject,
                modifier = Modifier.testTag("linux_approval_reject_button")
            ) {
                Text("Reject")
            }
        },
        modifier = Modifier.testTag("linux_command_approval_dialog")
    )
}
