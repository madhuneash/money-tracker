package app.moneytracker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import app.moneytracker.Session

@Composable
fun SettingsScreen(session: Session, laptop: @Composable () -> Unit, toast: (String) -> Unit) {
    val activity = androidx.activity.compose.LocalActivity.current as FragmentActivity
    var bio by remember { mutableStateOf(session.vault.biometricEnabled) }
    var changing by remember { mutableStateOf(false) }
    var backingUp by remember { mutableStateOf(false) }
    var lastBackup by remember { mutableStateOf(session.main?.setting(LAST_BACKUP)) }

    LazyColumn(Modifier.imePadding(), contentPadding = PaddingValues(bottom = 96.dp)) {

        item { Heading("SECURITY") }
        item {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Fingerprint, null, tint = Palette.AccentLight)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Unlock with fingerprint or face")
                        Text(if (biometricsAvailable(activity)) "Your PIN always works as well." else "Set up a fingerprint in Android settings first.",
                            color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(bio, enabled = biometricsAvailable(activity), onCheckedChange = { on ->
                        if (!on) { session.vault.disableBiometric(); bio = false }
                        else turnOnFingerprint(activity, session, onDone = { bio = true; toast("Fingerprint unlock is on.") }, onFail = toast)
                    })
                }
                HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(vertical = 10.dp))
                Item(Icons.Rounded.Password, "Change PIN", "6 to 12 digits") { changing = true }
                HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(vertical = 10.dp))
                Item(Icons.Rounded.Lock, "Lock now", "Also locks by itself after a minute in the background") { session.lock() }
            }
        }
        item {
            SectionCard {
                Text("How your data is protected", fontWeight = FontWeight.SemiBold)
                for (line in listOf(
                    "Encrypted database (SQLCipher, AES-256), with its key locked by your PIN and this phone's secure hardware.",
                    "Statements, photos and screenshots are read in memory and never saved. Card and account numbers are masked.",
                    "Nothing is backed up by itself. A backup is made only when you ask, locked with a password only you know.",
                    "Screenshots and the recent-apps preview are blocked.",
                    "It connects only to your own laptop, checked against the certificate you paired with, and to a cloud model if you add a key and turn it on. Statements go to neither.",
                    "Wrong PINs lock the app for longer and longer.",
                )) Row(Modifier.padding(top = 6.dp)) {
                    // The dot stands apart, so a second line starts under the first.
                    Text("•", color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(12.dp))
                    Text(line, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { Heading("LOOK") }
        item {
            SectionCard {
                Text("Light or dark", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                val modes = mapOf("system" to "Phone", "light" to "Light", "dark" to "Dark")
                Segments(modes.keys.toList(), Look.mode, listOf({ modes.getValue(it) }), { Look.setMode(activity, it) })
                if (Look.wallpaperAvailable) {
                    HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(vertical = 12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Palette, null, tint = Palette.AccentLight)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Colours from your wallpaper")
                            Text("Off: the app's own navy and silver.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(Look.wallpaper, { Look.setWallpaper(activity, it) })
                    }
                }
            }
        }
        item { Heading("LAPTOP") }
        item { laptop() }
        item { Heading("READING AND ANSWERS") }
        item { CloudCard(session.cloud, toast) }
        item { Heading("CATEGORY RULES") }
        if (session.rules.isEmpty()) item {
            SectionCard { Text("None yet. Change a payment's category with \"move similar payments\" on to make one.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall) }
        }
        // Swipe a rule left, or tap its ✕, to remove it; Undo brings it back.
        items(session.rules.entries.filter { "rule:" + it.key !in Ui.hidden }, key = { it.key }) { (keyword, category) ->
            val remove = { Ui.undoable(listOf("rule:$keyword"), "Rule \"$keyword\" removed") { session.repo?.removeRule(keyword); session.reload() } }
            SwipeRow(keyword, startAction = null, endAction = SwipeAction(Icons.Rounded.Delete, "Remove", Palette.Red) { remove() }) {
                Row(Modifier.fillMaxWidth().background(Palette.Background).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("\"$keyword\"", modifier = Modifier.weight(1f))
                    Text(category, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    IconButton(onClick = { remove() }) { Icon(Icons.Rounded.Close, "Remove rule", tint = Palette.Muted) }
                }
            }
        }
        item { Heading("DATA") }
        item {
            SectionCard {
                val last = lastBackup?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
                Item(Icons.Rounded.CloudUpload, "Back up everything", if (last == null) "One locked file for Google Drive, to move to a new phone"
                    else "Last backup ${last.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.UK))}") { backingUp = true }
            }
        }
        item { Heading("ABOUT") }
        item {
            SectionCard {
                Item(Icons.Rounded.PrivacyTip, "Privacy policy", "What stays on this phone and what you can choose to send") {
                    session.holdLock()
                    if (!openPage(activity, PRIVACY_POLICY)) toast("No browser could be opened. The policy is on the app's store page too.")
                }
                Spacer(Modifier.height(8.dp))
                Text("Money tracker ${app.moneytracker.BuildConfig.VERSION_NAME}. It keeps records only: it cannot move money, and it gives no financial advice.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    if (changing) PinChangeDialog(onDismiss = { changing = false }) { pin ->
        runCatching { session.withKey { session.vault.changePin(it, pin.toCharArray()) } }
            .onSuccess { toast("PIN changed."); changing = false }.onFailure { toast(it.message ?: "Could not change the PIN.") }
    }
    BackupSheet(session, backingUp, onClose = { backingUp = false }, onSaved = { lastBackup = it }, toast)
}

@Composable
private fun Heading(text: String) = SectionHead(text)

@Composable
private fun Item(icon: ImageVector, title: String, hint: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Palette.AccentLight)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, color = Palette.Text)
            Text(hint, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun PinChangeDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    val weak = if (a.length < 6) null else app.moneytracker.core.Pins.problem(a)
    val ok = a.length in 6..12 && a == b && weak == null
    FormSheet(onDismissRequest = onDismiss, title = { Text("New PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((value, set, label) in listOf(Triple(a, { s: String -> a = s }, "New PIN"), Triple(b, { s: String -> b = s }, "Again")))
                    InputField(value, { set(it.filter(Char::isDigit).take(12)) }, label = { Text(label) }, singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword))
                // Always there, so the boxes do not move when it has something to say.
                Text(weak ?: if (b.isNotEmpty() && a != b) "The PINs do not match." else "", minLines = 1, color = Palette.Red, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(a) }, enabled = ok) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/**
 * Turns on fingerprint unlock. Tries the strict kind of key first (each use approved by its own touch);
 * if this phone's key store rejects it, at setup or after the touch, sets up the timed kind instead,
 * which asks for one more touch. Nothing here can close the app: failures end in [onFail].
 */
fun turnOnFingerprint(activity: FragmentActivity, session: Session, onDone: () -> Unit, onFail: (String) -> Unit) {
    val vault = session.vault
    fun fail(t: Throwable) { vault.disableBiometric(); onFail(fingerprintTrouble(t)) }
    fun timed() {
        try { vault.startBiometricSetup(timed = true) } catch (e: Exception) { fail(e); return }
        askBiometric(activity, "Touch the sensor once more", null,
            done = { session.withKey { k -> vault.finishBiometricSetup(null, k) }; onDone() }, failed = ::fail)
    }
    val cipher = try { vault.startBiometricSetup(timed = false) } catch (e: Exception) { timed(); return }
    askBiometric(activity, "Turn on fingerprint unlock", cipher,
        done = { c -> session.withKey { k -> vault.finishBiometricSetup(c, k) }; onDone() },
        failed = { if (it is PromptError) fail(it) else timed() })
}
