// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.son.gleo.BuildConfig
import dev.son.gleo.R
import dev.son.gleo.auth.Session
import dev.son.gleo.model.Channel
import dev.son.gleo.settings.AppLanguage
import dev.son.gleo.settings.AudioEnhancerMode
import dev.son.gleo.settings.SettingsState
import dev.son.gleo.settings.ThemeMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    session: Session?,
    channels: List<Channel>,
    loadingAuth: Boolean,
    settings: SettingsState,
    offlineBytes: Long,
    cacheBytes: Long,
    onBack: () -> Unit,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onSwitchChannel: (String?) -> Unit,
    onUpdateSettings: ((SettingsState) -> SettingsState) -> Unit,
    onClearAudioCache: () -> Unit,
    onLanguageChanged: (AppLanguage) -> Unit,
    checkingUpdate: Boolean = false,
    onCheckUpdates: () -> Unit = {},
) {
    var confirmingSignOut by remember { mutableStateOf(false) }

    if (confirmingSignOut) {
        AlertDialog(
            onDismissRequest = { confirmingSignOut = false },
            title = { Text(stringResource(R.string.sign_out_confirm_title)) },
            text = { Text(stringResource(R.string.sign_out_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmingSignOut = false
                    onSignOut()
                }) { Text(stringResource(R.string.sign_out), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingSignOut = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                }
            },
            title = { Text(stringResource(R.string.settings), fontWeight = FontWeight.Bold) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            windowInsets = WindowInsets(0),
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Account
            item { SettingsGroupTitle(stringResource(R.string.settings_account)) }
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (!session?.accountPhoto.isNullOrBlank()) {
                                ArtworkBox(session?.accountPhoto, Modifier.size(44.dp), round = true)
                            } else {
                                Icon(
                                    Icons.Default.AccountCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(44.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = session?.accountName ?: stringResource(if (session != null) R.string.signed_in else R.string.guest_mode),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                if (session != null && !session.accountName.isNullOrBlank()) {
                                    Text(
                                        text = stringResource(R.string.signed_in),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (loadingAuth) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        if (session == null) {
                            Button(onClick = onSignIn, enabled = !loadingAuth, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.sign_in_google))
                            }
                        } else {
                            if (channels.size > 1) {
                                HorizontalDivider()
                                Text(
                                    text = stringResource(R.string.channel_section),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                channels.forEach { ch ->
                                    val selected = session.pageId == ch.pageId
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(enabled = !loadingAuth) { onSwitchChannel(ch.pageId) }
                                            .padding(vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        RadioButton(selected = selected, onClick = { if (!loadingAuth) onSwitchChannel(ch.pageId) })
                                        Spacer(Modifier.width(8.dp))
                                        Column {
                                            Text(ch.name, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                                            Text(
                                                text = ch.handle ?: if (ch.pageId == null) stringResource(R.string.channel_own) else "",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                            OutlinedButton(
                                onClick = { confirmingSignOut = true },
                                enabled = !loadingAuth,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.sign_out))
                            }
                        }
                    }
                }
            }

            // Playback & History
            item { SettingsGroupTitle(stringResource(R.string.settings_playback)) }
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_history_sync),
                            subtitle = stringResource(R.string.settings_history_sync_desc),
                            checked = settings.reportHistory,
                            onCheckedChange = { v -> onUpdateSettings { it.copy(reportHistory = v) } },
                        )
                        HorizontalDivider()
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_prefer_audio),
                            subtitle = stringResource(R.string.settings_prefer_audio_desc),
                            checked = settings.preferAudioOverMv,
                            onCheckedChange = { v -> onUpdateSettings { it.copy(preferAudioOverMv = v) } },
                        )
                        HorizontalDivider()
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_sponsorblock),
                            subtitle = stringResource(R.string.settings_sponsorblock_desc),
                            checked = settings.sponsorBlockEnabled,
                            onCheckedChange = { v -> onUpdateSettings { it.copy(sponsorBlockEnabled = v) } },
                        )
                        HorizontalDivider()
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_volume_norm),
                            subtitle = stringResource(R.string.settings_volume_norm_desc),
                            checked = settings.volumeNormalization,
                            onCheckedChange = { v -> onUpdateSettings { it.copy(volumeNormalization = v) } },
                        )
                        HorizontalDivider()
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_auto_pause_inactive),
                            subtitle = stringResource(R.string.settings_auto_pause_inactive_desc),
                            checked = settings.autoPauseInactive,
                            onCheckedChange = { v -> onUpdateSettings { it.copy(autoPauseInactive = v) } },
                        )
                        HorizontalDivider()
                        Text(stringResource(R.string.settings_audio_enhancer), fontWeight = FontWeight.Medium)
                        Text(
                            stringResource(R.string.settings_audio_enhancer_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            val enhancerOptions = listOf(
                                AudioEnhancerMode.DEFAULT to R.string.audio_enhancer_default,
                                AudioEnhancerMode.HFR_X to R.string.audio_enhancer_hfrx,
                            )
                            enhancerOptions.forEachIndexed { idx, (mode, label) ->
                                SegmentedButton(
                                    selected = settings.audioEnhancer == mode,
                                    onClick = { onUpdateSettings { it.copy(audioEnhancer = mode) } },
                                    shape = SegmentedButtonDefaults.itemShape(idx, enhancerOptions.size),
                                    label = { Text(stringResource(label), maxLines = 1) },
                                )
                            }
                        }
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(R.string.settings_crossfade), fontWeight = FontWeight.Medium)
                            Text(
                                text = if (settings.crossfadeSeconds == 0) stringResource(R.string.settings_crossfade_off)
                                else stringResource(R.string.settings_crossfade_sec, settings.crossfadeSeconds),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Slider(
                            value = settings.crossfadeSeconds.toFloat(),
                            onValueChange = { v -> onUpdateSettings { it.copy(crossfadeSeconds = v.toInt()) } },
                            valueRange = 0f..12f,
                            steps = 11,
                        )
                    }
                }
            }

            // Storage & Offline
            item { SettingsGroupTitle(stringResource(R.string.settings_storage)) }
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_wifi_only),
                            subtitle = stringResource(R.string.settings_wifi_only_desc),
                            checked = settings.wifiOnlyDownloads,
                            onCheckedChange = { v -> onUpdateSettings { it.copy(wifiOnlyDownloads = v) } },
                        )
                        HorizontalDivider()
                        Text(stringResource(R.string.settings_audio_cache), fontWeight = FontWeight.Medium)
                        Text(
                            stringResource(R.string.settings_audio_cache_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0, 250, 500, 1024, 2048).forEach { mb ->
                                FilterChip(
                                    selected = settings.cacheLimitMb == mb,
                                    onClick = { onUpdateSettings { it.copy(cacheLimitMb = mb) } },
                                    label = {
                                        Text(
                                            when (mb) {
                                                0 -> stringResource(R.string.cache_off)
                                                1024 -> "1 GB"
                                                2048 -> "2 GB"
                                                else -> "$mb MB"
                                            }
                                        )
                                    },
                                )
                            }
                        }
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.storage_summary,
                                    offlineBytes / (1024.0 * 1024.0),
                                    cacheBytes / (1024.0 * 1024.0),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = onClearAudioCache) {
                                Text(stringResource(R.string.clear_cache))
                            }
                        }
                    }
                }
            }

            // Appearance & Language
            item { SettingsGroupTitle(stringResource(R.string.settings_appearance)) }
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.settings_theme), fontWeight = FontWeight.Medium)
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            val options = listOf(
                                ThemeMode.SYSTEM to R.string.theme_system,
                                ThemeMode.DARK to R.string.theme_dark,
                                ThemeMode.LIGHT to R.string.theme_light,
                            )
                            options.forEachIndexed { idx, (mode, label) ->
                                SegmentedButton(
                                    selected = settings.themeMode == mode,
                                    onClick = { onUpdateSettings { it.copy(themeMode = mode) } },
                                    shape = SegmentedButtonDefaults.itemShape(idx, options.size),
                                    label = { Text(stringResource(label), maxLines = 1) },
                                )
                            }
                        }

                        HorizontalDivider()
                        Text(stringResource(R.string.settings_language), fontWeight = FontWeight.Medium)
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            val langs = listOf(
                                AppLanguage.SYSTEM to R.string.lang_system,
                                AppLanguage.VI to R.string.lang_vi,
                                AppLanguage.EN to R.string.lang_en,
                            )
                            langs.forEachIndexed { idx, (lang, label) ->
                                SegmentedButton(
                                    selected = settings.language == lang,
                                    onClick = { onLanguageChanged(lang) },
                                    shape = SegmentedButtonDefaults.itemShape(idx, langs.size),
                                    label = { Text(stringResource(label), maxLines = 1) },
                                )
                            }
                        }
                    }
                }
            }

            // Quick Guide & Privacy
            item { SettingsGroupTitle(stringResource(R.string.settings_about)) }
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.guide_title), fontWeight = FontWeight.Bold)
                        Text(
                            stringResource(R.string.guide_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Image(
                                    painter = painterResource(R.drawable.gleo_logo),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(11.dp))
                                        .border(
                                            BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                                            RoundedCornerShape(11.dp),
                                        ),
                                )
                                Text(
                                    "Gleo ${BuildConfig.VERSION_NAME}",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            FilledTonalButton(
                                onClick = onCheckUpdates,
                                enabled = !checkingUpdate,
                            ) {
                                Text(
                                    stringResource(
                                        if (checkingUpdate) R.string.checking_updates else R.string.check_updates
                                    )
                                )
                            }
                        }
                        Text(
                            stringResource(R.string.settings_privacy_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsGroupTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 6.dp, start = 4.dp),
    )
}
