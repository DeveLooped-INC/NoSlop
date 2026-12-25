package com.noslop.app.ui

import com.noslop.app.util.tr

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.noslop.app.ui.theme.*

/**
 * Settings → Content → Mesh Filters: which kinds of mesh broadcast this node accepts, and the banned
 * mesh nodes. Both are mesh settings, so they live here in every build (NOSLOP_CLEARNET_BUILD_SWITCH_V1);
 * the banned nodes used to sit among the clearnet preferences.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MeshFiltersScreen(viewModel: NoSlopViewModel, onBack: () -> Unit) {
    val settings by viewModel.meshFilterSettings.collectAsState()

    Column(modifier = Modifier.fillMaxSize().background(PrimaryBlack)) {
        Row(
            modifier = Modifier.fillMaxWidth().background(SurfaceDark).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back".tr, tint = AccentGreen)
            }
            Text(
                text = "Mesh Filters".tr,
                style = MaterialTheme.typography.titleLarge,
                color = TextLight,
                fontWeight = FontWeight.Bold
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 16.dp)
        ) {
            item {
                Text(
                    text = "Control what gets sent and received over the mesh. This helps save bandwidth and reduce noise.".tr,
                    color = TextMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 24.dp)
                )
            }

            item {
                FilterCategorySingle(
                    title = "TEXT BROADCASTS".tr,
                    description = "Standard text-only user broadcasts without attachments.".tr,
                    incomingChecked = settings.allowIncomingTextPosts,
                    onIncomingChange = { viewModel.updateMeshFilterSettings(settings.copy(allowIncomingTextPosts = it)) }
                )
            }

            item {
                FilterCategorySingle(
                    title = "IMAGE BROADCASTS".tr,
                    description = "Broadcasts containing user-generated images.".tr,
                    incomingChecked = settings.allowIncomingImagePosts,
                    onIncomingChange = { viewModel.updateMeshFilterSettings(settings.copy(allowIncomingImagePosts = it)) }
                )
            }

            item {
                FilterCategorySingle(
                    title = "VIDEO BROADCASTS".tr,
                    description = "Broadcasts containing user-generated videos.".tr,
                    incomingChecked = settings.allowIncomingVideoPosts,
                    onIncomingChange = { viewModel.updateMeshFilterSettings(settings.copy(allowIncomingVideoPosts = it)) }
                )
            }

            item {
                // Clearnet links that contacts share are shown in every build. Sharing one needs the
                // clearnet feed, so the outgoing switch exists only where the aggregator is built in.
                if (com.noslop.app.ClearnetFeature.enabled) {
                    FilterCategory(
                        title = "CLEARNET SHARES".tr,
                        description = "Broadcasts sharing URLs from the regular internet.".tr,
                        incomingChecked = settings.allowIncomingClearnetShares,
                        outgoingChecked = settings.allowOutgoingClearnetShares,
                        onIncomingChange = { viewModel.updateMeshFilterSettings(settings.copy(allowIncomingClearnetShares = it)) },
                        onOutgoingChange = { viewModel.updateMeshFilterSettings(settings.copy(allowOutgoingClearnetShares = it)) }
                    )
                } else {
                    FilterCategorySingle(
                        title = "CLEARNET SHARES".tr,
                        description = "Broadcasts sharing URLs from the regular internet.".tr,
                        incomingChecked = settings.allowIncomingClearnetShares,
                        onIncomingChange = { viewModel.updateMeshFilterSettings(settings.copy(allowIncomingClearnetShares = it)) }
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // ────────────────── BANNED MESH NODES (COLLAPSIBLE) ──────────────────
            item {
                val bannedNodes by viewModel.bannedNodes.collectAsState()
                var isBannedNodesExpanded by remember { mutableStateOf(false) }
                var manualNodeBanInput by remember { mutableStateOf("") }

                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                    border = BorderStroke(1.dp, if (isBannedNodesExpanded) DestructiveRed else BorderSubtle)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { isBannedNodesExpanded = !isBannedNodesExpanded },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Banned Mesh Nodes 🚫".tr, style = MaterialTheme.typography.titleMedium, color = DestructiveRed, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.width(8.dp))
                                Surface(
                                    color = DestructiveRed.copy(alpha = 0.15f),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text(
                                        text = "{count} banned".tr.replace("{count}", bannedNodes.size.toString()),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = DestructiveRed,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Icon(
                                imageVector = if (isBannedNodesExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = "Toggle Banned Nodes",
                                tint = DestructiveRed
                            )
                        }

                        if (isBannedNodesExpanded) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Banned mesh nodes are dropped at the firewall and hidden from discoverable lists until they permanently exit or are unbanned.".tr,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted
                            )
                            Spacer(modifier = Modifier.height(12.dp))

                            if (bannedNodes.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    bannedNodes.forEach { node ->
                                        FilterChip(
                                            selected = true,
                                            onClick = { viewModel.unbanNode(node.publicKeyB64) },
                                            label = { Text("${node.handle} (${node.publicKeyB64.take(6)}...)", style = MaterialTheme.typography.labelSmall) },
                                            trailingIcon = {
                                                Icon(
                                                    imageVector = Icons.Default.Close,
                                                    contentDescription = "Unban",
                                                    tint = DestructiveRed,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = DestructiveRed.copy(alpha = 0.15f),
                                                selectedLabelColor = DestructiveRed
                                            ),
                                            border = FilterChipDefaults.filterChipBorder(
                                                enabled = true,
                                                selected = true,
                                                borderColor = DestructiveRed,
                                                selectedBorderColor = DestructiveRed
                                            )
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = manualNodeBanInput,
                                    onValueChange = { manualNodeBanInput = it },
                                    label = { Text("Ban by public key".tr) },
                                    placeholder = { Text("MCowBQ...".tr) },
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = DestructiveRed, unfocusedBorderColor = BorderSubtle,
                                        focusedTextColor = TextLight, unfocusedTextColor = TextLight
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Button(
                                    onClick = {
                                        if (manualNodeBanInput.isNotBlank()) {
                                            viewModel.banNode(manualNodeBanInput.trim(), "Custom")
                                            manualNodeBanInput = ""
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = DestructiveRed, contentColor = TextLight),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.height(54.dp)
                                ) {
                                    Text("Ban".tr, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

        }
    }
}

@Composable
fun FilterCategorySingle(
    title: String,
    description: String,
    incomingChecked: Boolean,
    onIncomingChange: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        border = BorderStroke(1.dp, BorderSubtle),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = AccentGreen,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
                modifier = Modifier.padding(bottom = 12.dp)
            )
            
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Allow Incoming".tr, color = TextLight, style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = incomingChecked,
                    onCheckedChange = onIncomingChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = PrimaryBlack,
                        checkedTrackColor = AccentGreen,
                        uncheckedThumbColor = TextMuted,
                        uncheckedTrackColor = SurfaceDark,
                        uncheckedBorderColor = BorderSubtle
                    )
                )
            }
        }
    }
}

@Composable
fun FilterCategory(
    title: String,
    description: String,
    incomingChecked: Boolean,
    outgoingChecked: Boolean,
    onIncomingChange: (Boolean) -> Unit,
    onOutgoingChange: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        border = BorderStroke(1.dp, BorderSubtle),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = AccentGreen,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
                modifier = Modifier.padding(bottom = 12.dp)
            )
            
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Allow Incoming".tr, color = TextLight, style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = incomingChecked,
                    onCheckedChange = onIncomingChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = PrimaryBlack,
                        checkedTrackColor = AccentGreen,
                        uncheckedThumbColor = TextMuted,
                        uncheckedTrackColor = SurfaceDark,
                        uncheckedBorderColor = BorderSubtle
                    )
                )
            }
            
            Spacer(modifier = Modifier.height(4.dp))
            
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Allow Outgoing".tr, color = TextLight, style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = outgoingChecked,
                    onCheckedChange = onOutgoingChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = PrimaryBlack,
                        checkedTrackColor = AccentGreen,
                        uncheckedThumbColor = TextMuted,
                        uncheckedTrackColor = SurfaceDark,
                        uncheckedBorderColor = BorderSubtle
                    )
                )
            }
        }
    }
}
