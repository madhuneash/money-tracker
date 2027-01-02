package app.moneytracker.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.moneytracker.BuildConfig

private const val PROJECT = BuildConfig.PROJECT
const val PRIVACY_POLICY = "$PROJECT/blob/main/docs/PRIVACY.md"
private val REASONS = listOf("Offensive or harmful", "Wrong or misleading", "Shows something it should not", "Something else")

/** Opens a page in the browser. */
fun openPage(context: Context, address: String): Boolean = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address))) }.isSuccess

/**
 * Reports an answer written by a model. It is hidden at once, here. What is then written to the developer holds the reason,
 * the model and the app's version, never the question, the answer or anything about your money, and is sent only by you.
 */
@Composable
fun ReportSheet(model: String, onLeave: () -> Unit, onDismiss: () -> Unit, onReport: (String) -> Unit) {
    var why by remember { mutableStateOf("") }
    val context = LocalContext.current
    FormSheet(onDismissRequest = onDismiss, title = { Text("Report this answer") },
        text = {
            Column {
                for (r in REASONS) Row(Modifier.fillMaxWidth().selectable(why == r, role = Role.RadioButton) { why = r }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(why == r, null, Modifier.padding(end = 12.dp))
                    FitText(r, modifier = Modifier.weight(1f), align = Alignment.CenterStart)
                }
                Text("The answer is hidden from this chat. " + (if (BuildConfig.SUPPORT_EMAIL.isNotEmpty()) "Then your email app opens with a short report" else "Then the project's public page opens with a short report") +
                    " for you to send. It has your reason and the model's name, not your question, the answer or your money.",
                    Modifier.padding(top = 8.dp), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { PopButton({ onReport(why); onLeave(); write(context, why, model) }, enabled = why.isNotEmpty()) { ButtonText("Report") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

private fun write(context: Context, why: String, model: String) {
    val title = "AI answer reported: $why"
    val body = "Reason: $why\nModel: $model\nApp version: ${BuildConfig.VERSION_NAME}\n\nAnything to add (please leave out private details):\n"
    if (BuildConfig.SUPPORT_EMAIL.isNotEmpty()) {
        val mail = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${BuildConfig.SUPPORT_EMAIL}?subject=${Uri.encode(title)}&body=${Uri.encode(body)}"))
        if (runCatching { context.startActivity(mail) }.isSuccess) return
    }
    openPage(context, "$PROJECT/issues/new?title=${Uri.encode(title)}&body=${Uri.encode(body)}")
}
