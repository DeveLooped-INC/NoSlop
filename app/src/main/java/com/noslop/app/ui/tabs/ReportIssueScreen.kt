package com.noslop.app.ui.tabs

import com.noslop.app.util.tr
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noslop.app.BuildConfig
import com.noslop.app.debug.Logger
import com.noslop.app.net.HttpClientProvider
import com.noslop.app.ui.theme.*
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportIssueScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var preferredName by remember { mutableStateOf("") }
    // NOSLOP_PRIVATE_REPORTS_V1 — nothing is attached and nothing is public unless the user turns it on.
    var includeDeviceInfo by remember { mutableStateOf(false) }
    var includeLogs by remember { mutableStateOf(false) }
    var makePublic by remember { mutableStateOf(false) }
    var askPublic by remember { mutableStateOf(false) }
    var showPreview by remember { mutableStateOf(false) }
    var submittedPublic by remember { mutableStateOf(false) }

    val issueTypes = listOf("Bug", "Feature Request", "Question")
    var selectedIssueType by remember { mutableStateOf(issueTypes[0]) }
    var expandedTypeDropdown by remember { mutableStateOf(false) }

    var isSubmitting by remember { mutableStateOf(false) }
    var submitSuccess by remember { mutableStateOf(false) }
    var submitError by remember { mutableStateOf<String?>(null) }
    
    if (submitSuccess) {
        AlertDialog(
            onDismissRequest = { 
                submitSuccess = false
                onBack()
            },
            title = { Text("Success".tr, color = TextLight, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    if (submittedPublic) "Your issue has been submitted successfully! Thank you for your feedback.".tr
                    else "Your report was sent privately to the NoSlop developer. Thank you for your feedback.".tr,
                    color = TextMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = { 
                        submitSuccess = false
                        onBack() 
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentGreen, contentColor = PrimaryBlack)
                ) {
                    Text("OK".tr, fontWeight = FontWeight.Bold)
                }
            },
            containerColor = SurfaceDark
        )
    }

    if (submitError != null) {
        AlertDialog(
            onDismissRequest = { submitError = null },
            title = { Text("Notice".tr, color = AccentGreen, fontWeight = FontWeight.Bold) },
            text = { Text(submitError ?: "Unknown error occurred.", color = TextMuted) },
            confirmButton = {
                Button(
                    onClick = { submitError = null },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentGreen, contentColor = PrimaryBlack)
                ) {
                    Text("Close".tr, fontWeight = FontWeight.Bold)
                }
            },
            containerColor = SurfaceDark
        )
    }

    if (askPublic) {
        AlertDialog(
            onDismissRequest = { askPublic = false },
            title = { Text("Post this report publicly?".tr, color = TemporaryAmber, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "A public report becomes a GitHub issue that anyone on the internet can read, search and copy, and it can't be fully taken back. Only choose this if nothing in it is private, and check what will be sent first.".tr,
                    color = TextMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = { makePublic = true; askPublic = false },
                    colors = ButtonDefaults.buttonColors(containerColor = TemporaryAmber, contentColor = PrimaryBlack)
                ) { Text("Make it public".tr, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { askPublic = false }) { Text("Keep it private".tr, color = TextLight) }
            },
            containerColor = SurfaceDark
        )
    }

    // The exact text that is sent, used for the preview and for the submission.
    fun buildReportBody(): String {
        val bodyBuilder = java.lang.StringBuilder()
        bodyBuilder.append("### Description\n")
        bodyBuilder.append(description.takeIf { it.isNotBlank() } ?: "No description provided.")
        bodyBuilder.append("\n\n")

        if (preferredName.isNotBlank()) {
            bodyBuilder.append("- **Reported by:** $preferredName\n\n")
        }

        if (includeDeviceInfo) {
            bodyBuilder.append("### Device Information\n")
            bodyBuilder.append("- **Device:** ${Build.MANUFACTURER} ${Build.MODEL}\n")
            bodyBuilder.append("- **Android Version:** ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
            bodyBuilder.append("- **App Version:** ${BuildConfig.VERSION_NAME} (${BuildConfig.FLAVOR}, ${com.noslop.app.util.UpdatePolicy.installedName})\n\n")
        }

        if (includeLogs) {
            bodyBuilder.append("### Recent Error Logs\n")
            // NOSLOP_REPORT_SANITIZER_V1 — scrubbed again, fully, whatever the build.
            val logs = Logger.getLogs()
                .filter { it.level == Logger.Level.ERROR || it.level == Logger.Level.WARN }
                .takeLast(25)
                .map { com.noslop.app.debug.ReportSanitizer.sanitize(it.toString()) }
            if (logs.isNotEmpty()) {
                bodyBuilder.append("```\n")
                logs.forEach { bodyBuilder.append(it).append("\n") }
                bodyBuilder.append("```\n")
            } else {
                bodyBuilder.append("No recent errors or warnings found.\n")
            }
        }
        return bodyBuilder.toString()
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 16.dp)) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back".tr, tint = TextLight)
            }
            Text(
                text = "File a Report".tr,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = TextLight,
                modifier = Modifier.padding(start = 8.dp)
            )
        }

        Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text(
                text = "Help us improve NoSlop. Reports are private by default: only the NoSlop developer sees them. Nothing from your device is attached unless you turn it on below. For a security problem, email noslop.me@proton.me instead.".tr,
                style = MaterialTheme.typography.bodyMedium,
                color = TextMuted,
                modifier = Modifier.padding(bottom = 16.dp)
            )

            OutlinedTextField(
                value = preferredName,
                onValueChange = { preferredName = it },
                label = { Text("Your Name / Handle (Optional)".tr) },
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AccentGreen,
                    unfocusedBorderColor = BorderSubtle,
                    focusedTextColor = TextLight,
                    unfocusedTextColor = TextLight,
                    cursorColor = AccentGreen
                ),
                singleLine = true
            )

            ExposedDropdownMenuBox(
                expanded = expandedTypeDropdown,
                onExpandedChange = { expandedTypeDropdown = !expandedTypeDropdown },
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
            ) {
                OutlinedTextField(
                    value = selectedIssueType,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Issue Type".tr) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandedTypeDropdown) },
                    modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AccentGreen,
                        unfocusedBorderColor = BorderSubtle,
                        focusedTextColor = TextLight,
                        unfocusedTextColor = TextLight
                    )
                )
                ExposedDropdownMenu(
                    expanded = expandedTypeDropdown,
                    onDismissRequest = { expandedTypeDropdown = false },
                    modifier = Modifier.background(SurfaceDark)
                ) {
                    issueTypes.forEach { selectionOption ->
                        DropdownMenuItem(
                            text = { Text(selectionOption, color = TextLight) },
                            onClick = {
                                selectedIssueType = selectionOption
                                expandedTypeDropdown = false
                            }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Title (e.g., 'Video player crashes on pause')".tr) },
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AccentGreen,
                    unfocusedBorderColor = BorderSubtle,
                    focusedTextColor = TextLight,
                    unfocusedTextColor = TextLight,
                    cursorColor = AccentGreen
                ),
                singleLine = true
            )

            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("Description (Steps to reproduce, expected behavior, etc.)".tr) },
                modifier = Modifier.fillMaxWidth().height(150.dp).padding(bottom = 16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AccentGreen,
                    unfocusedBorderColor = BorderSubtle,
                    focusedTextColor = TextLight,
                    unfocusedTextColor = TextLight,
                    cursorColor = AccentGreen
                ),
                maxLines = 10
            )

            Card(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                border = BorderStroke(1.dp, BorderSubtle)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Attachments".tr, fontWeight = FontWeight.Bold, color = TextLight, modifier = Modifier.padding(bottom = 4.dp))
                    Text(
                        "Off by default. They help find the problem, but turn them on only if you're happy to share them.".tr,
                        color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                            Text("Include Device Information".tr, color = TextLight, fontSize = 14.sp)
                            Text("OS Version, Device Model, App Version".tr, color = TextMuted, fontSize = 12.sp)
                        }
                        Switch(
                            checked = includeDeviceInfo,
                            onCheckedChange = { includeDeviceInfo = it },
                            colors = SwitchDefaults.colors(checkedThumbColor = AccentGreen)
                        )
                    }
                    if (includeDeviceInfo) {
                        Text(
                            "Your phone's make and model and its Android version will be in the report. Together these can narrow down who you are.".tr,
                            color = TemporaryAmber, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
                        )
                    }

                    HorizontalDivider(color = BorderSubtle, modifier = Modifier.padding(vertical = 12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                            Text("Include Recent Error Logs".tr, color = TextLight, fontSize = 14.sp)
                            Text("The last 25 warnings/errors from the local Logger".tr, color = TextMuted, fontSize = 12.sp)
                        }
                        Switch(
                            checked = includeLogs,
                            onCheckedChange = { includeLogs = it },
                            colors = SwitchDefaults.colors(checkedThumbColor = AccentGreen)
                        )
                    }
                    if (includeLogs) {
                        Text(
                            "Onion addresses, keys, IP addresses, logins, file names and web addresses are removed from the logs before they are sent, but the logs can still show what the app was doing and when. Tap “Show what will be sent” below to check them.".tr,
                            color = TemporaryAmber, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
                        )
                        if (BuildConfig.SHOW_SENSITIVE_LOGS) {
                            Text(
                                "This is a test build that keeps names and search terms in its logs. Read them before you send them.".tr,
                                color = DestructiveRed, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                    }
                }
            }

            // NOSLOP_PRIVATE_REPORTS_V1 — who can see the report. Private unless the user confirms public.
            Card(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                border = BorderStroke(1.dp, BorderSubtle)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Who can see this report".tr, fontWeight = FontWeight.Bold, color = TextLight, modifier = Modifier.padding(bottom = 8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = !makePublic,
                            onClick = { makePublic = false },
                            colors = RadioButtonDefaults.colors(selectedColor = AccentGreen)
                        )
                        Column(modifier = Modifier.padding(start = 6.dp)) {
                            Text("Private (recommended)".tr, color = TextLight, fontSize = 14.sp)
                            Text("Only the NoSlop developer sees it.".tr, color = TextMuted, fontSize = 12.sp)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        RadioButton(
                            selected = makePublic,
                            onClick = { if (!makePublic) askPublic = true },
                            colors = RadioButtonDefaults.colors(selectedColor = TemporaryAmber)
                        )
                        Column(modifier = Modifier.padding(start = 6.dp)) {
                            Text("Public GitHub issue".tr, color = TextLight, fontSize = 14.sp)
                            Text("Anyone can read it, and other users can add to it.".tr, color = TextMuted, fontSize = 12.sp)
                        }
                    }
                }
            }

            TextButton(onClick = { showPreview = !showPreview }, modifier = Modifier.padding(bottom = 8.dp)) {
                Text(if (showPreview) "Hide what will be sent".tr else "Show what will be sent".tr, color = AccentGreen)
            }
            if (showPreview) {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                    colors = CardDefaults.cardColors(containerColor = PrimaryBlack),
                    border = BorderStroke(1.dp, BorderSubtle)
                ) {
                    Text(
                        text = "[${selectedIssueType}] ${title.ifBlank { "User Report" }}\n\n" + buildReportBody(),
                        color = TextLight,
                        fontSize = 11.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Button(
                onClick = {
                    val issueTitle = "[$selectedIssueType] ${title.takeIf { it.isNotBlank() } ?: "User Report"}"
                    val reportBody = buildReportBody()
                    val isPublic = makePublic

                    isSubmitting = true
                    coroutineScope.launch {
                        try {
                            val payload = mapOf(
                                "title" to issueTitle,
                                "body" to reportBody,
                                "visibility" to if (isPublic) "public" else "private"
                            )

                            val json = com.noslop.app.util.Json.gson.toJson(payload)
                            val requestBody = json.toRequestBody("application/json".toMediaType())

                            // A private report has its own endpoint, so a relay that doesn't know about private
                            // reports answers 404 and the report goes by e-mail, never to the public issue list.
                            val request = Request.Builder()
                                .url(if (isPublic) PUBLIC_REPORT_RELAY else PRIVATE_REPORT_RELAY)
                                .post(requestBody)
                                .build()

                            val response = withContext(Dispatchers.IO) {
                                HttpClientProvider.activeClearnetClient.newCall(request).execute().use { r ->
                                    // A private report counts as sent only when the relay says it filed it privately,
                                    // so a web page answering 200 for any path can't swallow it.
                                    val ok = r.isSuccessful && (isPublic || relayConfirmedPrivate(r.body?.string()))
                                    ok to r.code
                                }
                            }

                            if (response.first) {
                                submittedPublic = isPublic
                                submitSuccess = true
                            } else {
                                throw Exception("HTTP ${response.second}")
                            }
                        } catch (e: Exception) {
                            Logger.error("GITHUB", "Relay submit failed (${if (isPublic) "public" else "private"}): ${e.message}")
                            withContext(Dispatchers.Main) {
                                submitError = if (isPublic) {
                                    try {
                                        val encodedTitle = android.net.Uri.encode(issueTitle)
                                        val encodedBody = android.net.Uri.encode(reportBody)
                                        val fallbackUrl = "https://github.com/DeveLooped-INC/NoSlop/issues/new?title=$encodedTitle&body=$encodedBody"
                                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(fallbackUrl)))
                                        com.noslop.app.util.LanguageManager.translate("Relay server is unreachable. We've opened GitHub in your browser instead so you don't lose your report.")
                                    } catch (fallbackEx: Exception) {
                                        com.noslop.app.util.LanguageManager.translate("Failed to submit and failed to open browser.")
                                    }
                                } else {
                                    // Never fall back to a public issue. E-mail, or the clipboard if there's no mail app.
                                    try {
                                        val mailto = "mailto:$PRIVATE_REPORT_EMAIL?subject=" +
                                            android.net.Uri.encode(issueTitle) + "&body=" + android.net.Uri.encode(reportBody)
                                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_SENDTO, android.net.Uri.parse(mailto)))
                                        com.noslop.app.util.LanguageManager.translate("The private report service couldn't be reached. We've opened your e-mail app with the report instead. Nothing was posted publicly.")
                                    } catch (mailEx: Exception) {
                                        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("NoSlop report", "$issueTitle\n\n$reportBody"))
                                        com.noslop.app.util.LanguageManager.translate("The private report service couldn't be reached and no e-mail app was found. The report is copied: paste it into an e-mail to noslop.me@proton.me. Nothing was posted publicly.")
                                    }
                                }
                            }
                        } finally {
                            isSubmitting = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AccentGreen,
                    contentColor = PrimaryBlack
                ),
                enabled = !isSubmitting && (title.isNotBlank() || description.isNotBlank())
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), color = PrimaryBlack, strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Submitting...".tr, fontWeight = FontWeight.Bold)
                } else {
                    Icon(Icons.Default.BugReport, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Submit Issue".tr, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

// NOSLOP_PRIVATE_REPORTS_V1 — see TECHNICAL_REFERENCE "Bug reports". The private endpoint must file the
// report somewhere only the developer can read (a private repository or an inbox), never the public repo.
private const val PUBLIC_REPORT_RELAY = "https://noslop.me/api/relay/github-issue"
private const val PRIVATE_REPORT_RELAY = "https://noslop.me/api/relay/private-report"
private const val PRIVATE_REPORT_EMAIL = "noslop.me@proton.me"

/** The private relay answers `{"visibility":"private", ...}` once the report is filed where only the developer can read it. */
internal fun relayConfirmedPrivate(body: String?): Boolean = try {
    val obj = com.google.gson.JsonParser.parseString(body ?: "").asJsonObject
    obj.get("visibility")?.asString == "private"
} catch (e: Exception) {
    false
}
