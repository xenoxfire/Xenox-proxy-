package com.example.presentation.proxies

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.model.AuthMethod
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyProtocol
import com.example.presentation.components.ProtocolBadge

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ImportProxyDialog(
    parseProxy: (String, ProxyProtocol) -> Result<ProxyProfile>,
    onImport: (ProxyProfile) -> Unit,
    onDismiss: () -> Unit
) {
    var rawText by remember { mutableStateOf("") }
    var defaultProtocol by remember { mutableStateOf(ProxyProtocol.SOCKS5) }

    val parsedResult = remember(rawText, defaultProtocol) {
        if (rawText.isBlank()) null else parseProxy(rawText, defaultProtocol)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = "Import Proxy", style = MaterialTheme.typography.headlineSmall)
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Paste host:port:user:pass or a full URL like socks5://user:pass@host:port#MyProxy",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    label = { Text("Proxy string or URL") },
                    placeholder = { Text("192.0.2.10:1080:user:pass") },
                    minLines = 2,
                    maxLines = 4,
                    textStyle = MaterialTheme.typography.labelMedium.copy(
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("import_proxy_input")
                )

                Text(
                    text = "Default protocol (when no URL scheme)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProxyProtocol.entries.forEach { proto ->
                        FilterChip(
                            selected = defaultProtocol == proto,
                            onClick = { defaultProtocol = proto },
                            label = { Text(proto.displayName) }
                        )
                    }
                }

                parsedResult?.fold(
                    onSuccess = { preview ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ProtocolBadge(preview.protocol)
                                    Text(
                                        text = preview.name,
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "${preview.host}:${preview.port}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = if (preview.authMethod == AuthMethod.USER_PASS) {
                                        "Auth: ${preview.username} (password masked)"
                                    } else {
                                        "Auth: None"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    onFailure = { err ->
                        Text(
                            text = err.message ?: "Invalid proxy string",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    parsedResult?.getOrNull()?.let { onImport(it) }
                },
                enabled = parsedResult?.isSuccess == true,
                modifier = Modifier.testTag("confirm_import_button")
            ) {
                Text("Import")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
