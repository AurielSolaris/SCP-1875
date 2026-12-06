package chess

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.Button
import androidx.compose.material.Checkbox
import androidx.compose.material.MaterialTheme
import androidx.compose.material.RadioButton
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.awt.Dimension
import java.util.prefs.Preferences

internal enum class WindowSize(val label: String, val width: Int, val height: Int) {
    MAXIMIZED("Fit display (maximized)", 1100, 820),
    COMPACT("1100 × 820", 1100, 820),
    MEDIUM("1280 × 900", 1280, 900),
    LARGE("1440 × 1000", 1440, 1000),
    EXTRA_LARGE("1600 × 1050", 1600, 1050);

    fun fit(workArea: Dimension) = Dimension(minOf(width, workArea.width), minOf(height, workArea.height))
}

internal data class DisplaySettings(val size: WindowSize = WindowSize.MAXIMIZED, val lockSize: Boolean = false) {
    val resizable get() = size == WindowSize.MAXIMIZED || !lockSize

    fun save(preferences: Preferences) {
        preferences.put("window", "${size.name}:$lockSize")
        preferences.flush()
    }

    companion object {
        fun load(preferences: Preferences): DisplaySettings {
            val saved = preferences.get("window", "").split(':', limit = 2)
            val size = WindowSize.entries.find { it.name == saved.first() } ?: return DisplaySettings()
            return DisplaySettings(size, saved.getOrNull(1).toBoolean())
        }
    }
}

@Composable
internal fun DisplaySettingsPage(current: DisplaySettings, onClose: () -> Unit, onApply: (DisplaySettings) -> Unit) {
    var size by remember { mutableStateOf(current.size) }
    var locked by remember { mutableStateOf(current.lockSize) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TextButton(onClose) { Text("← Back") }
        Text("Display settings", fontSize = 32.sp)
        Column(Modifier.widthIn(max = 500.dp).background(Panel, Shape).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Choose the size Chess Ception opens at.", color = Muted)
            for (option in WindowSize.entries) {
                Row(Modifier.selectable(size == option, role = Role.RadioButton, onClick = { size = option })
                    .padding(vertical = 6.dp, horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = size == option, onClick = null)
                    Text(option.label)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = locked && size != WindowSize.MAXIMIZED,
                    onCheckedChange = { locked = it }, enabled = size != WindowSize.MAXIMIZED)
                Text("Lock window size")
            }
            error?.let { Text(it, color = MaterialTheme.colors.error) }
            Button({
                runCatching { onApply(DisplaySettings(size, locked)) }
                    .onFailure { error = it.message ?: "Could not save display settings." }
            }) { Text("Apply and reopen") }
        }
    }
}
