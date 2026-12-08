package dev.estante.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.estante.core.config.AppTheme
import dev.estante.core.config.Config
import dev.estante.core.config.LineSpacing
import dev.estante.core.config.ReaderFont
import dev.estante.core.config.ReaderTheme
import dev.estante.core.config.ReaderWidth
import dev.estante.core.library.SortMode

@Composable
fun SettingsScreen(
    config: Config,
    storageSummary: String,
    onConfigChange: (Config) -> Unit,
    onImportFolder: () -> Unit,
    onSignOut: () -> Unit,
    appVersion: String = "",
    update: UpdateUiState = UpdateUiState(),
    onCheckUpdates: () -> Unit = {},
    onInstallUpdate: () -> Unit = {},
    onOpenReleases: () -> Unit = {},
) {
    val colors = LocalEstanteColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .testTag("settings-screen"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        // Cards stop at 720dp, so on a tablet they sit in the middle instead of
        // hugging the left edge of a very wide window.
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineLarge, color = colors.textPrimary)

        SettingsCard("Appearance", colors) {
            SettingsRow("Theme", colors) {
                SegmentedRow(
                    options = listOf("Dark", "Light"),
                    selectedIndex = if (config.theme == AppTheme.Dark) 0 else 1,
                    onSelect = { index ->
                        onConfigChange(config.copy(theme = if (index == 0) AppTheme.Dark else AppTheme.Light))
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SettingsRow("Sort books by", colors) {
                SegmentedRow(
                    options = SortMode.all().map { it.label },
                    selectedIndex = SortMode.all().indexOf(config.defaultSort),
                    onSelect = { onConfigChange(config.copy(defaultSort = SortMode.all()[it])) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ToggleRow(
                label = "Keep the screen awake while reading",
                checked = config.keepScreenOn,
                colors = colors,
            ) { onConfigChange(config.copy(keepScreenOn = it)) }
        }

        SettingsCard("Reading", colors) {
            SettingsRow("Page theme", colors) {
                SegmentedRow(
                    options = ReaderTheme.entries.map { it.label },
                    selectedIndex = ReaderTheme.entries.indexOf(config.reader.theme),
                    onSelect = { onConfigChange(config.copy(reader = config.reader.copy(theme = ReaderTheme.entries[it]))) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SettingsRow("Typeface", colors) {
                SegmentedRow(
                    options = listOf("Serif", "Sans"),
                    selectedIndex = if (config.reader.font == ReaderFont.Serif) 0 else 1,
                    onSelect = { index ->
                        onConfigChange(
                            config.copy(
                                reader = config.reader.copy(
                                    font = if (index == 0) ReaderFont.Serif else ReaderFont.Sans,
                                ),
                            ),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SettingsRow("Text size", colors) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GhostButton("A−") {
                        onConfigChange(config.copy(reader = config.reader.smallerFont()))
                    }
                    Text(
                        "${config.reader.fontSize.toInt()} px",
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                    )
                    GhostButton("A+") {
                        onConfigChange(config.copy(reader = config.reader.largerFont()))
                    }
                }
            }
            SettingsRow("Line spacing", colors) {
                SegmentedRow(
                    options = LineSpacing.entries.map { it.label },
                    selectedIndex = LineSpacing.entries.indexOf(config.reader.lineChoice()),
                    onSelect = { index ->
                        onConfigChange(
                            config.copy(reader = config.reader.copy(lineHeight = LineSpacing.entries[index].value)),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SettingsRow("Page width", colors) {
                SegmentedRow(
                    options = ReaderWidth.entries.map { it.label },
                    selectedIndex = ReaderWidth.entries.indexOf(config.reader.pageWidth),
                    onSelect = { index ->
                        onConfigChange(
                            config.copy(reader = config.reader.copy(pageWidth = ReaderWidth.entries[index])),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ToggleRow("Justified text", config.reader.justify, colors) {
                onConfigChange(config.copy(reader = config.reader.copy(justify = it)))
            }
        }

        SettingsCard("Storage", colors) {
            Text(
                storageSummary,
                color = colors.textSecondary,
                fontSize = 12.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostButton("Import a folder", onClick = onImportFolder)
            }
        }

        SettingsCard("Z-Library account", colors) {
            if (config.zlibEmail.isBlank()) {
                Text("Not signed in", color = colors.textSecondary, fontSize = 13.sp)
            } else {
                Text(
                    "Signed in as ${config.zlibEmail}",
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                )
                GhostButton("Sign out", onClick = onSignOut)
            }
            Text(
                "Estante remembers the session so you only sign in once.",
                color = colors.textDisabled,
                fontSize = 11.sp,
            )
        }

        SettingsCard("Updates", colors) {
            Text(
                if (appVersion.isBlank()) "Version unknown" else "Version $appVersion",
                color = colors.textSecondary,
                fontSize = 12.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostButton(
                    if (update.phase == UpdatePhase.Checking) "Checking…" else "Check for updates",
                    onClick = onCheckUpdates,
                )
                if (update.phase == UpdatePhase.Available || update.phase == UpdatePhase.Ready ||
                    update.phase == UpdatePhase.Downloading
                ) {
                    AccentButton(
                        label = when (update.phase) {
                            UpdatePhase.Downloading -> "Downloading…"
                            UpdatePhase.Ready -> "Open installer"
                            else -> "Download version ${update.version}"
                        },
                        enabled = update.phase != UpdatePhase.Downloading,
                        onClick = onInstallUpdate,
                    )
                }
            }
            Text(
                text = when (update.phase) {
                    UpdatePhase.Idle -> "Updates come from Estante's GitHub releases."
                    UpdatePhase.Checking -> "Looking for a newer release…"
                    UpdatePhase.UpToDate -> "You are on the newest version."
                    UpdatePhase.Available -> "Version ${update.version} is available."
                    UpdatePhase.Downloading -> "Downloading version ${update.version}…"
                    UpdatePhase.Ready -> "Version ${update.version} is downloaded. Android will ask before installing."
                    UpdatePhase.Failed -> update.error.ifBlank { "Could not check for updates." }
                },
                color = if (update.phase == UpdatePhase.Failed) colors.textPrimary else colors.textSecondary,
                fontSize = 12.sp,
            )
            if (update.notes.isNotBlank() && update.phase == UpdatePhase.Available) {
                Text(
                    update.notes.take(400),
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    modifier = Modifier.testTag("update-notes"),
                )
            }
            if (update.pageUrl.isNotBlank()) {
                GhostButton("Release notes", onClick = onOpenReleases)
            }
        }

        Text(
            "Estante · an ebook hub and reader",
            color = colors.textDisabled,
            fontSize = 11.sp,
            modifier = Modifier.padding(bottom = 12.dp),
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    colors: EstanteColors,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 720.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
        content()
    }
}

@Composable
private fun SettingsRow(label: String, colors: EstanteColors, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 12.sp, color = colors.textSecondary)
        content()
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    colors: EstanteColors,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Switch) { onChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 13.sp,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .height(24.dp)
                .widthIn(min = 44.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(if (checked) colors.accent else colors.neutral)
                .padding(2.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                Modifier
                    .height(20.dp)
                    .widthIn(min = 20.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (checked) colors.onAccent else colors.surface),
            )
        }
        Text(
            if (checked) "On" else "Off",
            fontSize = 11.sp,
            color = if (checked) colors.textSuccess else colors.textSecondary,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
