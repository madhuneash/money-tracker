package app.moneytracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.moneytracker.data.Shared

/** Asks what was shared, when its contents do not show it. A CSV statement does not say whose it is, so its account is asked too. */
@Composable
fun ShareSheet(shared: Shared, accounts: List<String>, onBill: (List<Shared.File>) -> Unit, onStatement: (List<Shared.File>, String?) -> Unit, onClose: () -> Unit) {
    val files = shared.files
    var account by remember(shared) { mutableStateOf(files.isNotEmpty() && files.all { it.kind == Shared.Kind.CSV }) }
    val bills = shared.bills
    val statements = shared.statements
    FormSheet(onDismissRequest = onClose,
        title = { Text(when { files.isEmpty() || (bills.isEmpty() && statements.isEmpty()) -> "Can't add this"; account -> "Which account is this CSV from?"
            files.size == 1 -> "What is this file?"; else -> "What are these files?" }) },
        text = {
            Column {
                for (f in files.take(3)) Text(f.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
                val more = files.size - 3
                if (more > 0) Text("and $more more", color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
                if (shared.leftOut > 0) Text("Only the first ${Shared.MOST} are taken at once. Share the other ${shared.leftOut} afterwards.",
                    color = Palette.Amber, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                if (!account && (bills.isNotEmpty() || statements.isNotEmpty())) Text("Its contents don't make it clear, so please choose.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 10.dp))
                Spacer(Modifier.height(12.dp))
                if (bills.isEmpty() && statements.isEmpty())
                    Text("Money Tracker reads PDFs, photos and CSV files.", style = MaterialTheme.typography.bodyMedium)
                else if (account) for (a in accounts) Text(a, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { onStatement(statements, a) }.padding(vertical = 12.dp, horizontal = 8.dp))
                else {
                    fun about(of: List<Shared.File>, all: String) = if (of.size < files.size) "Only ${of.size} of these ${files.size} files" else all
                    Choice(Icons.AutoMirrored.Rounded.ReceiptLong, "Bill or invoice",
                        if (bills.isEmpty()) "Needs a PDF or photo" else about(bills, "From a shop or website"), bills.isNotEmpty()) { onBill(bills) }
                    Spacer(Modifier.height(10.dp))
                    Choice(Icons.Rounded.AccountBalance, "Bank statement",
                        if (statements.isEmpty()) "Needs a PDF or CSV" else about(statements, "From a bank or card"), statements.isNotEmpty()) {
                        if (statements.any { it.kind == Shared.Kind.CSV }) account = true else onStatement(statements, null)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cancel") } })
}

@Composable
private fun Choice(icon: ImageVector, title: String, about: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(color = Palette.CardHigh, contentColor = Palette.Text, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f)
        .clip(RoundedCornerShape(16.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = Palette.Platinum, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                FitText(title, style = MaterialTheme.typography.titleMedium)
                FitText(about, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
