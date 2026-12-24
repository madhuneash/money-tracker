package app.moneytracker.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.moneytracker.Session
import app.moneytracker.core.Backup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** The locked file between making it and choosing where it goes. Kept here so turning the phone does not lose it. */
private object Waiting { var file: ByteArray? = null }

const val LAST_BACKUP = "backup.last"

/**
 * Asks for a backup password, locks everything into one file, then opens Android's own "Save to" screen,
 * where Google Drive is one of the places. The app itself never signs in to Drive or sees what is there.
 */
@Composable
fun BackupSheet(session: Session, asking: Boolean, onClose: () -> Unit, onSaved: (String) -> Unit, toast: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = Waiting.file
        Waiting.file = null
        if (uri == null || file == null) toast("No backup was saved.")
        else scope.launch {
            runCatching { withContext(Dispatchers.IO) { write(context, uri, file) } }
                .onSuccess {
                    LocalDate.now().toString().let { day -> session.main?.setSetting(LAST_BACKUP, day); onSaved(day) }
                    toast("Backup saved. Keep its password safe: nobody can reset it.")
                }
                .onFailure { toast("The backup was not saved: ${describe(it)}") }
        }
    }
    if (!asking) return
    val close = { a = ""; b = ""; onClose() }
    val problem = Backup.problem(a)
    FormSheet(onDismissRequest = { if (!busy) close() }, title = { Text("Back up everything") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("All your payments, bills, budgets, rules, gift cards, settings and laptop pairing go into one locked file. " +
                    "Next, choose Google Drive, or anywhere else, to keep it.", color = Palette.Muted)
                Password(a, "Backup password") { a = it }
                Password(b, "Again") { b = it }
                val note = when {
                    a.isNotEmpty() && problem != null -> problem
                    b.isNotEmpty() && a != b -> "The passwords do not match."
                    else -> null
                }
                Text(note.orEmpty(), minLines = 1, color = Palette.Red, style = MaterialTheme.typography.bodySmall)
                Text("You need this password on the new phone. If you forget it, the backup cannot be opened.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && problem == null && a == b, onClick = {
                busy = true
                scope.launch {
                    try {
                        val password = a
                        Waiting.file = withContext(Dispatchers.IO) { Backup.seal(session.backup(context), password) }
                        session.holdLock()
                        save.launch("MoneyTracker-${LocalDate.now()}.mtbackup")
                        close()
                    } catch (e: Exception) {
                        Waiting.file = null
                        close()
                        toast("The backup could not be made: ${describe(e)}")
                    } finally { busy = false }
                }
            }) { if (busy) ButtonText("Locking the file…", "Locking…") else ButtonText("Choose where", "Next") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } })
}

/** On a new phone: pick the backup (from Drive or anywhere), type its password, and [onOpened] gets what is in it. */
@Composable
fun rememberRestore(onOpened: (Backup.Contents) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var file by remember { mutableStateOf<Uri?>(null) }
    var password by remember { mutableStateOf("") }
    var trouble by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> file = uri; password = ""; trouble = "" }
    file?.let { uri ->
        FormSheet(onDismissRequest = { if (!busy) file = null }, title = { Text("Open your backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Type the password you chose when you made it.", color = Palette.Muted)
                    Password(password, "Backup password") { password = it; trouble = "" }
                    if (trouble.isNotEmpty()) Text(trouble, color = Palette.Red, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && password.isNotEmpty(), onClick = {
                    busy = true
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { Backup.open(read(context, uri), password) } }
                            .onSuccess { file = null; password = ""; onOpened(it) }
                            .onFailure { trouble = it.message ?: describe(it) }
                        busy = false
                    }
                }) { Text(if (busy) "Opening…" else "Open") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { file = null }) { Text("Cancel") } })
    }
    return { pick.launch(arrayOf("*/*")) }
}

@Composable
private fun Password(value: String, label: String, onChange: (String) -> Unit) =
    InputField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))

/** Writes the file; one left half-written would look like a good backup, so it is deleted. */
fun write(context: Context, uri: Uri, file: ByteArray) {
    try {
        (context.contentResolver.openOutputStream(uri, "w") ?: throw java.io.IOException("That place cannot be written to.")).use { it.write(file) }
    } catch (e: Exception) {
        runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }
        throw e
    }
}

fun read(context: Context, uri: Uri): ByteArray =
    (context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("That file cannot be read.")).use { input ->
        val out = java.io.ByteArrayOutputStream()
        val part = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(part)
            if (n < 0) break
            out.write(part, 0, n)
            if (out.size() > Backup.LARGEST) throw Backup.NotABackup("That file is too large to be a Money tracker backup.")
        }
        out.toByteArray()
    }
