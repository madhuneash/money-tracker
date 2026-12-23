package app.moneytracker.ui

import android.app.Activity
import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import app.moneytracker.core.Categories

/**
 * How the app looks: light or dark (or as the phone is), and the app's navy and silver or the phone's own wallpaper
 * colours (Material You, Android 12 and later). Kept in plain preferences: it says nothing about your money.
 */
object Look {
    var mode by mutableStateOf("system") // "system", "light" or "dark"
    var wallpaper by mutableStateOf(false)
    val wallpaperAvailable get() = Build.VERSION.SDK_INT >= 31

    private fun prefs(c: Context) = c.getSharedPreferences("look", Context.MODE_PRIVATE)
    fun load(c: Context) { prefs(c).let { mode = it.getString("mode", "system") ?: "system"; wallpaper = it.getBoolean("wallpaper", false) } }
    /** The look's settings, to go in a backup and come back from one. */
    fun saved(c: Context): Map<String, String> = prefs(c).all.mapValues { it.value.toString() }
    fun restore(c: Context, from: Map<String, String>) {
        prefs(c).edit().apply {
            from["mode"]?.takeIf { it in setOf("system", "light", "dark") }?.let { putString("mode", it) }
            for (k in listOf("wallpaper", "hidden")) from[k]?.let { putBoolean(k, it == "true") }
        }.commit()
        android.os.Handler(android.os.Looper.getMainLooper()).post { load(c); app.moneytracker.core.Money.hidden = prefs(c).getBoolean("hidden", false) }
    }
    fun setMode(c: Context, m: String) { mode = m; prefs(c).edit().putString("mode", m).apply() }
    fun setWallpaper(c: Context, on: Boolean) { wallpaper = on; prefs(c).edit().putBoolean("wallpaper", on).apply() }
}

// Deep navy and brushed silver: navy surfaces, a thin silver edge on cards, platinum for the main actions.
private val NavyDark = darkColorScheme(
    primary = Color(0xFFE2E8F0), onPrimary = Color(0xFF0A1128), primaryContainer = Color(0xFF1B2B56), onPrimaryContainer = Color(0xFFF8FAFC),
    secondary = Color(0xFFCBD5E1), onSecondary = Color(0xFF0A1128), secondaryContainer = Color(0xFF1B2B56), onSecondaryContainer = Color(0xFFF8FAFC),
    tertiary = Color(0xFF7DA2D6), onTertiary = Color(0xFF0A1128), tertiaryContainer = Color(0xFF203565), onTertiaryContainer = Color(0xFFDCE7F7),
    error = Color(0xFFF43F5E), onError = Color.White, errorContainer = Color(0xFF4C1426), onErrorContainer = Color(0xFFFFD9DF),
    background = Color(0xFF0A1128), onBackground = Color(0xFFF8FAFC),
    surface = Color(0xFF0A1128), onSurface = Color(0xFFF8FAFC), surfaceVariant = Color(0xFF1B2B56), onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF64748B), outlineVariant = Color(0x4D94A3B8),
    inverseSurface = Color(0xFFE2E8F0), inverseOnSurface = Color(0xFF0A1128), inversePrimary = Color(0xFF132043),
    surfaceContainerLowest = Color(0xFF070D1F), surfaceContainerLow = Color(0xFF0D1630), surfaceContainer = Color(0xFF0F1938),
    surfaceContainerHigh = Color(0xFF132043), surfaceContainerHighest = Color(0xFF1B2B56),
    surfaceBright = Color(0xFF223463), surfaceDim = Color(0xFF070D1F),
)

private val NavyDaylight = lightColorScheme(
    primary = Color(0xFF132043), onPrimary = Color(0xFFF8FAFC), primaryContainer = Color(0xFFDCE3EE), onPrimaryContainer = Color(0xFF0A1128),
    secondary = Color(0xFF334155), onSecondary = Color.White, secondaryContainer = Color(0xFFE2E8F0), onSecondaryContainer = Color(0xFF0A1128),
    tertiary = Color(0xFF3B5B94), onTertiary = Color.White, tertiaryContainer = Color(0xFFDCE7F7), onTertiaryContainer = Color(0xFF0A1128),
    error = Color(0xFFBE123C), onError = Color.White, errorContainer = Color(0xFFFFE4E8), onErrorContainer = Color(0xFF4C0519),
    background = Color(0xFFF3F5F9), onBackground = Color(0xFF0A1128),
    surface = Color(0xFFF3F5F9), onSurface = Color(0xFF0A1128), surfaceVariant = Color(0xFFEEF2F8), onSurfaceVariant = Color(0xFF5B6B85),
    outline = Color(0xFF94A3B8), outlineVariant = Color(0x1F0A1128),
    inverseSurface = Color(0xFF132043), inverseOnSurface = Color(0xFFF8FAFC), inversePrimary = Color(0xFFE2E8F0),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color(0xFFF8FAFC),
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFEEF2F8),
    surfaceBright = Color.White, surfaceDim = Color(0xFFE7EBF2),
)

/** True when the scheme in use is dark, whichever setting made it so. */
val SchemeIsDark: Boolean
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surface.luminance() < 0.5f

/**
 * The colours screens use, by their job. They come from the theme, so they suit dark, daylight and
 * wallpaper colours alike. Money in and out keep emerald and coral in every look; ring slices are fixed.
 */
object Palette {
    val Background: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.background
    /** Behind sheets and the bottom bar, a step deeper than the page. */
    val Deep: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerLowest.let { if (SchemeIsDark) it else Color(0xFFE7EBF2) }
    val Surface: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerLow
    val Card: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerHigh
    val CardHigh: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerHighest
    val Line: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.outlineVariant
    /** The 1dp specular border on cards, and the bright one on picked or focused cards. */
    val Edge: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.outlineVariant
    val EdgeBright: Color @Composable @ReadOnlyComposable get() = if (SchemeIsDark) Color(0xFFCBD5E1) else Color(0xFF334155)
    val Accent: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
    val AccentLight: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
    /** The platinum face of the main buttons, and the navy text on it. */
    val Platinum: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
    val OnPlatinum: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onPrimary
    val Text: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurface
    val Muted: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant
    val Green: Color @Composable @ReadOnlyComposable get() = if (SchemeIsDark) Color(0xFF10B981) else Color(0xFF047857)
    val Red: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.error
    val Amber: Color @Composable @ReadOnlyComposable get() = if (SchemeIsDark) Color(0xFFF59E0B) else Color(0xFFB45309)
    /** Money in savings: a dark, quiet yellow, apart from the green and red of money in and out. */
    val Savings: Color @Composable @ReadOnlyComposable get() = if (SchemeIsDark) Color(0xFFCBA135) else Color(0xFF856404)
    /** Neutral progress and information: a cool silver-blue. */
    val Steel: Color @Composable @ReadOnlyComposable get() = if (SchemeIsDark) Color(0xFF7DA2D6) else Color(0xFF3B5B94)
    /** The reveal behind a row swiped right. */
    val Teal: Color @Composable @ReadOnlyComposable get() = if (SchemeIsDark) Color(0x405EEAD4) else Color(0x4014B8A6)

    /** Brushed silver, for button faces and the top edge of money cards. */
    val Silver: Brush @Composable @ReadOnlyComposable get() =
        if (SchemeIsDark) Brush.linearGradient(listOf(Color(0xFFB8C4D4), Color(0xFFE2E8F0), Color(0xFF94A3B8)))
        else Brush.linearGradient(listOf(Color(0xFF1B2B56), Color(0xFF132043), Color(0xFF0A1128)))

    /** Ring and chip colours, in order of size. */
    val Slices = listOf(
        Color(0xFFF5A524), Color(0xFF3B82F6), Color(0xFF8B5CF6), Color(0xFF10B981),
        Color(0xFFF43F5E), Color(0xFFEC4899), Color(0xFF14B8A6), Color(0xFF94A3B8))
}

private val MoneyShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(28.dp),
)

// Tabular figures everywhere, so pounds and pence line up down a column.
private const val TNUM = "tnum"
private val MoneyType = Typography(
    displayLarge = TextStyle(fontSize = 44.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp, fontFeatureSettings = TNUM),
    displayMedium = TextStyle(fontSize = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp, fontFeatureSettings = TNUM),
    displaySmall = TextStyle(fontSize = 34.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp, fontFeatureSettings = TNUM),
    headlineLarge = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp, lineHeight = 36.sp, fontFeatureSettings = TNUM),
    headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp, lineHeight = 32.sp, fontFeatureSettings = TNUM),
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp, lineHeight = 28.sp, fontFeatureSettings = TNUM),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 26.sp, fontFeatureSettings = TNUM),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp, fontFeatureSettings = TNUM),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp, fontFeatureSettings = TNUM),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 24.sp, fontFeatureSettings = TNUM),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = TNUM),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontFeatureSettings = TNUM),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp, fontFeatureSettings = TNUM),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp, fontFeatureSettings = TNUM),
    // Section labels: small capitals, widely spaced.
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp, letterSpacing = 1.2.sp),
)

/** The smallest text: tags and calendar squares. Its own line height keeps it from stretching what holds it. */
val Tiny = TextStyle(fontSize = 10.sp, lineHeight = 13.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = TNUM)

@Composable
private fun isAppDark() = when (Look.mode) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }

@Composable
fun MoneyTheme(content: @Composable () -> Unit) {
    val dark = isAppDark()
    val ctx = LocalContext.current
    val scheme: ColorScheme = when {
        Look.wallpaper && Look.wallpaperAvailable -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> NavyDark
        else -> NavyDaylight
    }
    // Dark icons on light bars and light icons on dark ones; the app draws behind both bars.
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        (view.context as? Activity)?.window?.let { w ->
            WindowCompat.getInsetsController(w, view).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        }
    }
    MaterialTheme(colorScheme = scheme, typography = MoneyType, shapes = MoneyShapes) {
        // Text without its own colour takes the theme's, everywhere.
        CompositionLocalProvider(LocalContentColor provides scheme.onSurface) {
            androidx.compose.material3.Surface(color = scheme.background, contentColor = scheme.onSurface, content = content)
        }
    }
}

fun categoryIcon(name: String): ImageVector = when (name) {
    "Groceries" -> Icons.Rounded.ShoppingCart
    "Eating out" -> Icons.Rounded.Restaurant
    "Shopping" -> Icons.Rounded.ShoppingBag
    "Electronics & home" -> Icons.Rounded.Devices
    "Transport" -> Icons.Rounded.DirectionsCar
    "Bills" -> Icons.AutoMirrored.Rounded.ReceiptLong
    "Electricity" -> Icons.Rounded.Bolt
    "Gas" -> Icons.Rounded.LocalFireDepartment
    "Water" -> Icons.Rounded.WaterDrop
    "Rent" -> Icons.Rounded.House
    "Wifi & broadband" -> Icons.Rounded.Wifi
    "Mobile" -> Icons.Rounded.PhoneAndroid
    "Council tax" -> Icons.Rounded.AccountBalance
    "Insurance" -> Icons.Rounded.Shield
    "TV licence" -> Icons.Rounded.Tv
    "Subscriptions" -> Icons.Rounded.Subscriptions
    "Health" -> Icons.Rounded.LocalHospital
    "Entertainment" -> Icons.Rounded.Movie
    "Cash" -> Icons.Rounded.Payments
    "Fees & interest" -> Icons.Rounded.AccountBalance
    Categories.INCOME -> Icons.Rounded.Work
    Categories.TRANSFER -> Icons.Rounded.SwapHoriz
    Categories.INDIA -> Icons.Rounded.Flight
    Categories.SAVINGS -> Icons.Rounded.Savings
    Categories.GIFT_CARDS -> Icons.Rounded.CardGiftcard
    else -> Icons.Rounded.Category
}
