package com.noslop.app.ui

import com.noslop.app.util.tr

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noslop.app.data.MeshPreferences
import com.noslop.app.data.MeshTopics
import com.noslop.app.ui.theme.*

/**
 * NOSLOP_MESH_TOPICS_V1 — choosing topics: fixed lists as chips (shown translated, kept in English) and
 * free tags in one field. Used by the mesh preferences (onboarding, Settings) and the creator profile
 * (Studio), where [maxSelected] limits the genres.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun TopicChips(
    options: List<String>,
    selected: List<String>,
    onToggle: (String) -> Unit,
    maxSelected: Int = Int.MAX_VALUE
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        options.forEach { option ->
            val isSelected = option in selected
            FilterChip(
                selected = isSelected,
                enabled = isSelected || selected.size < maxSelected,
                onClick = { onToggle(option) },
                label = { Text(option.tr, fontSize = 12.sp) },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = PrimaryBlack,
                    labelColor = TextLight,
                    selectedContainerColor = AccentGreen.copy(alpha = 0.2f),
                    selectedLabelColor = AccentGreen
                )
            )
        }
    }
}

/** A list with [item] added, or taken out when it is there. */
internal fun List<String>.toggled(item: String): List<String> = if (item in this) this - item else this + item

/** The section label above a group of topics. */
@Composable
internal fun TopicLabel(text: String) {
    Text(
        text = text,
        color = TextMuted,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
    )
}

@Composable
internal fun TagsField(value: String, onValueChange: (String) -> Unit, label: String, limit: Int) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        supportingText = {
            val tags = MeshTopics.parseTags(value, limit)
            Text(
                if (tags.isEmpty()) "Separate tags with commas or spaces.".tr
                else tags.joinToString(" ") { "#$it" },
                fontSize = 11.sp,
                color = TextMuted
            )
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = AccentGreen, unfocusedBorderColor = BorderSubtle,
            focusedTextColor = TextLight, unfocusedTextColor = TextLight
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

/** Categories, genres and tags to prefer: the body of the Settings screen and of the onboarding page. */
@Composable
internal fun MeshPreferencesPicker(
    categories: List<String>,
    genres: List<String>,
    tagsText: String,
    onCategoriesChange: (List<String>) -> Unit,
    onGenresChange: (List<String>) -> Unit,
    onTagsTextChange: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        TopicLabel("Categories".tr)
        TopicChips(MeshTopics.CATEGORIES, categories, { onCategoriesChange(categories.toggled(it)) })
        TopicLabel("Genres".tr)
        TopicChips(MeshTopics.GENRES, genres, { onGenresChange(genres.toggled(it)) })
        TopicLabel("Tags".tr)
        TagsField(tagsText, onTagsTextChange, "Tags you follow".tr, MeshTopics.MAX_PREFERENCES)
    }
}

/**
 * Settings → Content → Mesh Preferences. In every build: with clearnet left out, these are the only
 * content preferences there are (NOSLOP_CLEARNET_BUILD_SWITCH_V1).
 */
@Composable
fun MeshPreferencesScreen(viewModel: NoSlopViewModel, onBack: () -> Unit) {
    val settings by viewModel.meshFilterSettings.collectAsState()
    val saved = settings.preferences
    var categories by remember(saved) { mutableStateOf(saved.categories) }
    var genres by remember(saved) { mutableStateOf(saved.genres) }
    var tagsText by remember(saved) { mutableStateOf(saved.tags.joinToString(", ")) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val edited = MeshTopics.clean(MeshPreferences(categories, genres, MeshTopics.parseTags(tagsText, MeshTopics.MAX_PREFERENCES)))

    Column(modifier = Modifier.fillMaxSize().background(PrimaryBlack)) {
        Row(
            modifier = Modifier.fillMaxWidth().background(SurfaceDark).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back".tr, tint = AccentGreen)
            }
            Text(
                text = "Mesh Preferences".tr,
                style = MaterialTheme.typography.titleLarge,
                color = TextLight,
                fontWeight = FontWeight.Bold
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            Text(
                "Choose what the mesh brings you. A public post from a creator who isn't your contact is left out when neither the topics that creator has set nor the post's own #tags match. Posts from your contacts, and from people who set no topics, always come through. Choose nothing to get everything.".tr,
                color = TextMuted,
                style = MaterialTheme.typography.bodyMedium
            )
            MeshPreferencesPicker(
                categories = categories,
                genres = genres,
                tagsText = tagsText,
                onCategoriesChange = { categories = it },
                onGenresChange = { genres = it },
                onTagsTextChange = { tagsText = it }
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = {
                    categories = emptyList(); genres = emptyList(); tagsText = ""
                },
                border = BorderStroke(1.dp, BorderSubtle),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = TextLight),
                modifier = Modifier.weight(1f).height(50.dp)
            ) { Text("Clear Choices".tr, textAlign = TextAlign.Center) }
            Button(
                onClick = {
                    viewModel.setMeshPreferences(edited)
                    android.widget.Toast.makeText(
                        context,
                        com.noslop.app.util.LanguageManager.translate(
                            if (edited.isEmpty) "Mesh preferences cleared: the mesh brings everything." else "Mesh preferences saved."
                        ),
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    onBack()
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentGreen, contentColor = PrimaryBlack),
                modifier = Modifier.weight(1f).height(50.dp)
            ) { Text("Save Preferences".tr, fontWeight = FontWeight.Bold) }
        }
    }
}

/** The onboarding page (key "mesh", after the identity; in every build). */
@Composable
internal fun StepMeshPreferences(
    categories: List<String>,
    genres: List<String>,
    tagsText: String,
    onCategoriesChange: (List<String>) -> Unit,
    onGenresChange: (List<String>) -> Unit,
    onTagsTextChange: (String) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "What should the mesh bring you?".tr,
            style = MaterialTheme.typography.titleLarge,
            color = TextLight,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        Text(
            text = "Public posts from creators whose topics don't match what you choose here are left out. Posts from your contacts, and from people who set no topics, always come through. Choose nothing to get everything; you can change it later in Settings > Content > Mesh Preferences.".tr,
            style = MaterialTheme.typography.bodyMedium,
            color = TextMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        MeshPreferencesPicker(categories, genres, tagsText, onCategoriesChange, onGenresChange, onTagsTextChange)
    }
}
