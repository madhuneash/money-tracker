package app.moneytracker.ui

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Savings
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import app.moneytracker.Session
import app.moneytracker.security.Vault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.crypto.Cipher

fun biometricsAvailable(activity: FragmentActivity) =
    BiometricManager.from(activity).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

/**
 * Shows the system fingerprint prompt. [done] gets the unlocked cipher (or null when [cipher] was null).
 * Anything the prompt or [done] throws comes back through [failed] instead of closing the app.
 */
fun askBiometric(activity: FragmentActivity, title: String, cipher: Cipher?, done: (Cipher?) -> Unit, failed: (Throwable) -> Unit) {
    try {
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                try {
                    val unlocked = result.cryptoObject?.cipher
                    if (cipher != null && unlocked == null) throw IllegalStateException("The fingerprint check returned no key")
                    done(unlocked)
                } catch (e: Throwable) { failed(e) }
            }
            override fun onAuthenticationError(code: Int, message: CharSequence) {
                if (code != BiometricPrompt.ERROR_NEGATIVE_BUTTON && code != BiometricPrompt.ERROR_USER_CANCELED &&
                    code != BiometricPrompt.ERROR_CANCELED) failed(PromptError(app.moneytracker.core.Words.plain(message.toString())))
            }
        })
        val info = BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle("Money tracker")
            .setAllowedAuthenticators(BIOMETRIC_STRONG).setNegativeButtonText("Use PIN").build()
        if (cipher != null) prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher)) else prompt.authenticate(info)
    } catch (e: Throwable) { failed(e) }
}

/** The prompt's own message (too many tries, sensor busy...), shown as it is. */
class PromptError(message: String) : Exception(message)

/** What to show when a fingerprint step fails: the prompt's own words, or the error's kind. */
fun fingerprintTrouble(t: Throwable) = when {
    t is PromptError -> t.message ?: ""
    // Seen on an Infinix (Android 13): the phone's key store was never set up with the screen lock,
    // so it refuses every fingerprint-locked key. Setting the screen lock again sets it up.
    generateSequence(t) { it.cause }.any { it.message?.contains("Keystore not initialized") == true } ->
        "This phone's secure key store isn't ready for fingerprint keys. Open Android Settings, then Security, then " +
            "Screen lock. Set your screen lock again (the same PIN is fine), then turn this on again. Your app PIN still works."
    else -> "Fingerprint did not work (${describe(t)}). Use your PIN."
}

/** A padlock inside the app's spending ring, with what the app looks after around it. Smaller sizes keep only the padlock. */
@Composable
private fun LockArt(size: androidx.compose.ui.unit.Dp) {
    val drawn = remember { Animatable(0f) }
    LaunchedEffect(Unit) { drawn.animateTo(1f, tween(900)) }
    val colours = listOf(Palette.Amber, Palette.Green, Palette.Platinum, Palette.Red, Palette.Muted)
    val edge = Palette.Edge
    val glow = Palette.CardHigh
    val ring = size >= 96.dp
    Box(Modifier.size(size), Alignment.Center) {
        if (ring) androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val r = this.size.minDimension / 2
            drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = 0.55f), glow.copy(alpha = 0f)), radius = r), r)
            drawCircle(edge.copy(alpha = 0.7f), r * 0.86f, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            val wide = r * 0.09f
            val at = r * 0.62f
            var from = -90f
            for ((i, share) in listOf(0.36f, 0.22f, 0.18f, 0.13f, 0.11f).withIndex()) {
                val sweep = share * 360f
                drawArc(colours[i], from + 7f, ((sweep - 14f) * drawn.value).coerceAtLeast(0.1f), false,
                    topLeft = center - androidx.compose.ui.geometry.Offset(at, at), size = androidx.compose.ui.geometry.Size(at * 2, at * 2),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(wide, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                from += sweep
            }
        }
        if (ring) for ((icon, angle) in listOf(Icons.Rounded.ShoppingCart to -150.0, Icons.Rounded.Savings to -30.0, Icons.Rounded.CreditCard to 90.0)) {
            val far = size * 0.43f
            Box(Modifier.offset(far * kotlin.math.cos(Math.toRadians(angle)).toFloat(), far * kotlin.math.sin(Math.toRadians(angle)).toFloat())
                .size(size * 0.17f).clip(CircleShape).background(Palette.Card).border(1.dp, Palette.Edge, CircleShape), Alignment.Center) {
                Icon(icon, null, tint = Palette.Platinum, modifier = Modifier.size(size * 0.09f))
            }
        }
        val middle = if (ring) size * 0.4f else 64.dp
        Box(Modifier.size(middle).silverCard(Palette.CardHigh, Palette.EdgeBright.copy(alpha = 0.5f), CircleShape), Alignment.Center) {
            Icon(Icons.Rounded.Lock, null, tint = Palette.Platinum, modifier = Modifier.size(middle * 0.46f))
        }
    }
}

@Composable
fun LockScreen(session: Session) {
    val activity = androidx.activity.compose.LocalActivity.current as FragmentActivity
    val scope = rememberCoroutineScope()
    val vault = session.vault
    // A PIN stored but no database: an earlier setup stopped part-way, so it starts again cleanly.
    var firstRun by remember {
        if (vault.isSetUp && !app.moneytracker.data.Repository.exists(activity)) vault.destroy()
        mutableStateOf(!vault.isSetUp)
    }
    /** Something went wrong that is not a wrong PIN: shown in full, with a way to start again. */
    var problem by remember { mutableStateOf("") }
    var confirmErase by remember { mutableStateOf(false) }
    val crashNote = remember { (activity.application as app.moneytracker.MoneyTrackerApp).takeCrashNote() }
    LaunchedEffect(Unit) { if (crashNote != null) problem = "The app stopped last time. Please tell me this: $crashNote" }

    var pin by remember { mutableStateOf("") }
    var firstPin by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    // A backup opened with its password, waiting for this phone's new PIN.
    var restored by remember { mutableStateOf<app.moneytracker.core.Backup.Contents?>(null) }
    val restore = rememberRestore { restored = it; pin = ""; firstPin = null; message = ""; problem = "" }
    var busy by remember { mutableStateOf(false) }
    var lockedUntil by remember { mutableLongStateOf(vault.lockedOutUntil()) }
    val shake = remember { Animatable(0f) }
    val haptic = rememberHaptic()
    // Unlocking opens the moment the last digit is typed: there is no OK. Until the PIN's length is known
    // (the first unlock after an update), it is tried after each digit from the sixth. Choosing a PIN of 6 to
    // 12 digits ends with Next, since its length is yours to pick; typing it again ends by itself.
    val length = if (firstRun) firstPin?.length ?: 0 else vault.pinLength
    val trying = remember { kotlinx.coroutines.sync.Mutex() }
    var counted by remember { mutableStateOf(false) } // this run of digits has been counted as a try

    suspend fun wrong(text: String) {
        message = text
        pin = ""
        haptic(HapticFeedbackType.LongPress)
        shake.shake()
    }

    fun biometricUnlock() {
        val cipher = try { vault.biometricUnlockCipher() } catch (e: Exception) {
            message = "Fingerprints changed. Use your PIN, then turn fingerprint on again in Settings."; return
        }
        askBiometric(activity, "Unlock", cipher, done = { c ->
            // Straight away: a timed key only works for a few seconds after the touch.
            val key = vault.finishBiometricUnlock(c)
            scope.launch {
                busy = true
                runCatching { withContext(Dispatchers.IO) { session.open(key) } }
                    .onFailure { problem = "Could not open your data: ${describe(it)}" }
                busy = false
            }
        }, failed = { message = fingerprintTrouble(it) })
    }

    // Offered straight away when it is set up.
    LaunchedEffect(Unit) { if (!firstRun && vault.biometricEnabled && lockedUntil == 0L) biometricUnlock() }
    LaunchedEffect(lockedUntil) {
        while (lockedUntil > System.currentTimeMillis()) { delay(1000); if (vault.lockedOutUntil() == 0L) lockedUntil = 0 }
        if (lockedUntil != 0L) { lockedUntil = 0; message = "" }
    }

    /** Tries what is typed so far; a longer PIN carries on, and deleting a digit starts a new try. */
    fun trySoFar() {
        val entered = pin
        scope.launch {
            trying.lock()
            try {
                if (pin != entered) return@launch // another digit came while waiting: that one is tried instead
                when (val result = withContext(Dispatchers.IO) { vault.unlock(entered.toCharArray(), carriesOn = counted) }) {
                    is Vault.PinResult.Unlocked -> { busy = true; withContext(Dispatchers.IO) { session.open(result.key) } }
                    is Vault.PinResult.Wrong -> {
                        counted = true
                        if (entered.length >= 12) wrong("Wrong PIN.")
                    }
                    is Vault.PinResult.LockedOut -> { lockedUntil = result.untilMillis; wrong("Too many wrong PINs.") }
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                pin = ""
                problem = "Could not open your data: ${describe(t)}"
            } finally {
                busy = false
                trying.unlock()
            }
        }
    }

    fun submit() {
        val entered = pin
        if (firstRun) {
            when {
                firstPin == null && app.moneytracker.core.Pins.problem(entered) != null ->
                    scope.launch { wrong(app.moneytracker.core.Pins.problem(entered)!!) }
                firstPin == null -> { firstPin = entered; pin = ""; message = "" }
                firstPin != entered -> { firstPin = null; scope.launch { wrong("The PINs did not match. Start again.") } }
                else -> scope.launch {
                    busy = true
                    try {
                        withContext(Dispatchers.IO) {
                            restored?.let { session.restore(it, entered.toCharArray()) } ?: session.open(vault.create(entered.toCharArray()))
                        }
                    } catch (t: Throwable) {
                        // Nothing is stored yet, so undo the half-made setup and let you try again.
                        withContext(Dispatchers.IO) { runCatching { session.eraseAll() } }
                        firstPin = null
                        pin = ""
                        problem = "Setting up failed: ${describe(t)}"
                    }
                    busy = false
                }
            }
            return
        }
        scope.launch {
            busy = true
            try {
                when (val result = withContext(Dispatchers.IO) { vault.unlock(entered.toCharArray()) }) {
                    is Vault.PinResult.Unlocked -> withContext(Dispatchers.IO) { session.open(result.key) }
                    is Vault.PinResult.Wrong -> wrong("Wrong PIN. ${result.triesBeforeLockout} tries before a pause.")
                    is Vault.PinResult.LockedOut -> { lockedUntil = result.untilMillis; wrong("Too many wrong PINs.") }
                }
            } catch (t: Throwable) {
                pin = ""
                problem = "Could not open your data: ${describe(t)}"
            }
            busy = false
        }
    }

    val locked = lockedUntil > System.currentTimeMillis()
    LaunchedEffect(pin) {
        if (pin.isEmpty()) counted = false
        if (busy || locked) return@LaunchedEffect
        if (length > 0) { if (pin.length == length) submit() }
        else if (!firstRun && pin.length >= 6) {
            trySoFar()
            delay(2500) // no more digits came
            message = "Not that PIN. Keep typing if yours is longer, or delete to try again."
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Palette.Surface, Palette.Background)))
        .systemBarsPadding().padding(horizontal = 28.dp)) {
    // On its side the phone has the pad beside the words; on a small one the keys shrink and the padlock goes.
    val short = isShort()
    // Larger text needs more of the height, so the keys and the picture give some up.
    val larger = ((androidx.compose.ui.platform.LocalDensity.current.fontScale - 1f) * 220).coerceAtLeast(0f).dp
    val height = if (short) maxHeight else maxHeight - larger
    val small = height < 640.dp
    val offerRestore = firstRun && firstPin == null && restored == null
    val keySize = (if (short) (height - 36.dp - 72.dp) / 4 else (height - (if (small) 316.dp else 398.dp) - (if (offerRestore) 48.dp else 0.dp)) / 4).coerceIn(44.dp, 72.dp)
    // The picture takes up what the words and keys leave free, so a tall phone has no empty stretches.
    val art = if (short) 96.dp else ((height - 334.dp - (if (offerRestore) 48.dp else 0.dp) - keySize * 4) * 0.86f).coerceIn(64.dp, 220.dp)
    val restoreLink: @Composable () -> Unit = {
        if (offerRestore) TextButton(onClick = restore, enabled = !busy) {
            FitText("Moving from another phone? Restore a backup", "Restore a backup", "Restore")
        }
    }
    val words: @Composable ColumnScope.() -> Unit = {
        if (!small) LockArt(art)
        Spacer(Modifier.height(18.dp))
        FitText(if (firstRun) "WELCOME TO MONEY TRACKER" else "WELCOME BACK", color = Palette.Muted, style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(6.dp))
        Text(
            when {
                !firstRun -> "Enter your PIN"
                firstPin == null -> "Choose a PIN"
                else -> "Enter it again"
            },
            style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            if (restored != null) "Your backup from ${java.text.SimpleDateFormat("d MMMM yyyy", java.util.Locale.UK).format(restored!!.made)} is open. Choose a PIN of 6 to 12 digits for this phone."
            else if (firstRun) "6 to 12 digits. It protects your data, which is encrypted and stays on this phone."
            else "Your data is encrypted and stays on this phone.",
            color = Palette.Muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(if (small) 14.dp else 26.dp))
        BoxWithConstraints {
        // A long PIN's dots stand closer together, so all of them show.
        val dots = maxOf(if (length > 0) length else 6, pin.length)
        val room = (maxWidth / dots).coerceAtMost(36.dp)
        val halo = room.coerceAtMost(22.dp)
        Row(Modifier.graphicsLayer { translationX = shake.value.dp.toPx() }) {
            repeat(dots) { i ->
                val filled = i < pin.length
                val scale by animateFloatAsState(if (filled) 1f else 0.72f, spring(Spring.DampingRatioMediumBouncy), label = "dot")
                val glow by animateFloatAsState(if (filled) 1f else 0f, tween(180), label = "glow")
                Box(Modifier.width(room).height(22.dp), Alignment.Center) {
                    // A soft silver glow behind each filled dot.
                    Box(Modifier.size(halo).graphicsLayer { alpha = glow * 0.35f; scaleX = 0.6f + glow * 0.4f; scaleY = 0.6f + glow * 0.4f }
                        .clip(CircleShape).background(Palette.Platinum))
                    Box(Modifier.size(halo * 0.64f).graphicsLayer { scaleX = scale; scaleY = scale }.clip(CircleShape)
                        .background(if (filled) Palette.Platinum else Palette.CardHigh).border(1.dp, if (filled) Palette.EdgeBright else Palette.Edge, CircleShape))
                }
            }
        }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            if (locked) "Try again in ${((lockedUntil - System.currentTimeMillis()) / 1000).coerceAtLeast(1)} s" else message,
            color = Palette.Red, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.heightIn(min = 34.dp),
        )
        if (busy) Text(if (firstRun) "Setting up the encryption…" else "Opening…", color = Palette.Muted,
            style = MaterialTheme.typography.bodySmall)
        if (problem.isNotEmpty()) Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.Card).padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(problem, color = Palette.Amber, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            if (firstRun) Text("Nothing was saved. Choose your PIN again; if it keeps failing, tell me the message above.",
                color = Palette.Muted, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            else TextButton(onClick = { confirmErase = true }) { Text("Erase and start again", color = Palette.Red) }
        }
        if (short) restoreLink()
    }
    val fingerprint = !firstRun && vault.biometricEnabled && biometricsAvailable(activity)
    val pad: @Composable ColumnScope.() -> Unit = {
        PinPad(keySize,
            enabled = !busy && !locked,
            fingerprint = fingerprint,
            onDigit = { if (pin.length < 12 && (length == 0 || pin.length < length)) { haptic(HapticFeedbackType.TextHandleMove); pin += it; message = "" } },
            onDelete = { haptic(HapticFeedbackType.TextHandleMove); counted = false; message = ""; pin = pin.dropLast(1) },
            onFingerprint = ::biometricUnlock,
            onClear = { haptic(HapticFeedbackType.TextHandleMove); counted = false; message = ""; pin = "" },
        )
        Spacer(Modifier.height(16.dp))
        // Only while choosing a new PIN: the app cannot know when you have finished picking one.
        if (firstRun && firstPin == null) PopButton(onClick = ::submit, enabled = !busy && pin.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { ButtonText("Next") }
        if (!short) restoreLink()
        if (fingerprint) {
            GhostButton(onClick = ::biometricUnlock, enabled = !busy && !locked, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Fingerprint, null)
                Spacer(Modifier.width(8.dp))
                ButtonText("Unlock with fingerprint or face", "Use fingerprint or face", "Fingerprint")
            }
        }
    }
    if (short) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { words() }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { pad() }
    }
    // Large text can still need more than the screen: then it scrolls.
    else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = height), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(0.4f))
        words()
        Spacer(Modifier.weight(0.4f))
        pad()
        Spacer(Modifier.height(20.dp))
    }
    }
    if (confirmErase) FormSheet(onDismissRequest = { confirmErase = false },
        title = { Text("Erase everything on this phone?") },
        text = { Text("Your data here cannot be opened, so it is deleted with its keys. Anything synced to the laptop stays there and comes back at the next sync.") },
        confirmButton = {
            TextButton(onClick = {
                confirmErase = false
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { session.eraseAll() } }
                    problem = ""; message = ""; pin = ""; firstPin = null; firstRun = true
                }
            }) { Text("Erase", color = Palette.Red) }
        },
        dismissButton = { TextButton(onClick = { confirmErase = false }) { Text("Cancel") } })
}

/** The error's kind and message, for you to read out if something goes wrong. */
fun describe(t: Throwable): String {
    val root = generateSequence(t) { it.cause }.last()
    val own = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
    return app.moneytracker.core.Words.plain(if (root === t) own else "$own (${root.javaClass.simpleName}: ${root.message ?: ""})").take(300)
}

/** Round keys that press in, each with a tick. The bottom-right key is the fingerprint, or clears what was typed. */
@Composable
private fun PinPad(size: androidx.compose.ui.unit.Dp, enabled: Boolean, fingerprint: Boolean, onDigit: (String) -> Unit, onDelete: () -> Unit, onFingerprint: () -> Unit, onClear: () -> Unit) {
    val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("⌫", "0", "corner"))
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (row in rows) Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            for (key in row) {
                val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                val pressed by source.collectIsPressedAsState()
                val squeeze by animateFloatAsState(if (pressed) 0.92f else 1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessHigh), label = "key")
                Box(
                    Modifier.size(size).graphicsLayer { scaleX = squeeze; scaleY = squeeze }
                        .silverCard(if (pressed) Palette.Card else Palette.CardHigh,
                            if (pressed) Palette.EdgeBright else Palette.Edge, CircleShape)
                        .clickable(source, indication = null, enabled = enabled) {
                            when (key) { "⌫" -> onDelete(); "corner" -> if (fingerprint) onFingerprint() else onClear(); else -> onDigit(key) }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        key == "⌫" -> Icon(Icons.AutoMirrored.Rounded.Backspace, "Delete", tint = Palette.Text)
                        key == "corner" && !fingerprint -> Icon(Icons.Rounded.Close, "Clear the PIN", tint = Palette.Text)
                        key == "corner" -> Icon(Icons.Rounded.Fingerprint, "Unlock with fingerprint", tint = Palette.Platinum)
                        else -> Text(key, fontSize = 26.sp, fontWeight = FontWeight.Medium, color = Palette.Text)
                    }
                }
            }
        }
    }
}
