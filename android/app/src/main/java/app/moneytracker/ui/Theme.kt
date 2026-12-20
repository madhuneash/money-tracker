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
 * How the app looks: light or dark (or as the phone is), and the app's violet or the phone's own wallpaper
 * colours (Material You, Android 12 and later). Kept in plain preferences: it says nothing about your money.
 */
object Look {
    var mode by mutableStateOf("system") // "system", "light" or "dark"
    var wallpaper by mutableStateOf(false)
    val wallpaperAvailable get() = Build.VERSION.SDK_INT >= 31

    private fun prefs(c: Context) = c.getSharedPreferences("look", Context.MODE_PRIVATE)
    fun load(c: Context) { prefs(c).let { mode = it.getString("mode", "system") ?: "system"; wallpaper = it.getBoolean("wallpaper", false) } }
    fun setMode(c: Context, m: String) { mode = m; prefs(c).edit().putString("mode", m).apply() }
    fun setWallpaper(c: Context, on: Boolean) { wallpaper = on; prefs(c).edit().putBoolean("wallpaper", on).apply() }
}

private val VioletDark = darkColorScheme(
    primary = Color(0xFFB79BFF), onPrimary = Color(0xFF2E0D6E), primaryContainer = Color(0xFF5B34B8), onPrimaryContainer = Color(0xFFEADDFF),
    secondary = Color(0xFFCBC0E6), onSecondary = Color(0xFF332B48), secondaryContainer = Color(0xFF443A63), onSecondaryContainer = Color(0xFFE9DEFF),
    tertiary = Color(0xFFF2B8D4), onTertiary = Color(0xFF4A2539), tertiaryContainer = Color(0xFF643B50), onTertiaryContainer = Color(0xFFFFD8EA),
    error = Color(0xFFF87171), onError = Color(0xFF4A0E0E), errorContainer = Color(0xFF7A1F1F), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF140B24), onBackground = Color(0xFFF2ECFF),
    surface = Color(0xFF140B24), onSurface = Color(0xFFF2ECFF), surfaceVariant = Color(0xFF2A1A45), onSurfaceVariant = Color(0xFFA99BC6),
    outline = Color(0xFF7B6C99), outlineVariant = Color(0xFF3A2860),
    inverseSurface = Color(0xFFF2ECFF), inverseOnSurface = Color(0xFF241A38), inversePrimary = Color(0xFF6D45D6),
    surfaceContainerLowest = Color(0xFF0F081C), surfaceContainerLow = Color(0xFF1D1132), surfaceContainer = Color(0xFF231640),
    surfaceContainerHigh = Color(0xFF2A1A45), surfaceContainerHighest = Color(0xFF37235A),
    surfaceBright = Color(0xFF3B2A5C), surfaceDim = Color(0xFF140B24),
)

private val VioletLight = lightColorScheme(
    primary = Color(0xFF6D45D6), onPrimary = Color.White, primaryContainer = Color(0xFFE9DDFF), onPrimaryContainer = Color(0xFF240060),
    secondary = Color(0xFF625B71), onSecondary = Color.White, secondaryContainer = Color(0xFFE8DEF8), onSecondaryContainer = Color(0xFF1E192B),
    tertiary = Color(0xFF7E5260), onTertiary = Color.White, tertiaryContainer = Color(0xFFFFD9E3), onTertiaryContainer = Color(0xFF31101D),
    error = Color(0xFFB3261E), onError = Color.White, errorContainer = Color(0xFFF9DEDC), onErrorContainer = Color(0xFF410E0B),
    background = Color(0xFFFDF7FF), onBackground = Color(0xFF1D1A24),
    surface = Color(0xFFFDF7FF), onSurface = Color(0xFF1D1A24), surfaceVariant = Color(0xFFE7E0EC), onSurfaceVariant = Color(0xFF5A5468),
    outline = Color(0xFF7A7389), outlineVariant = Color(0xFFCCC4D6),
    inverseSurface = Color(0xFF322F39), inverseOnSurface = Color(0xFFF5EFFA), inversePrimary = Color(0xFFCFBDFF),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF7F1FC), surfaceContainer = Color(0xFFF1EBF7),
    surfaceContainerHigh = Color(0xFFEBE5F1), surfaceContainerHighest = Color(0xFFE5DFEB),
    surfaceBright = Color(0xFFFDF7FF), surfaceDim = Color(0xFFDED8E3),
)

/** True when the scheme in use is dark, whichever setting made it so. */
val SchemeIsDark: Boolean
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surface.luminance() < 0.5f

/**
 * The colours screens use, by their job. They come from the theme, so they suit light, dark and wallpaper
 * colours alike. Money in and out keep their green and red in every look; ring slices keep fixed colours.
 */
object Palette {
    val Background: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.background
    val Surface: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerLow
    val Card: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerHigh
    val CardHigh: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.secondaryContainer
    val Line: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.outlineVariant
    val Accent: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
    val AccentLight: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
    val Text: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurface
    val Muted: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant
    val Green: Color @Composable @ReadOnlyComposable get() = if (SchemeIsDark) Color(0xFF4ADE80) else Color(0xFF1B7F3B)
    val Red: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.error
    val Amber: Color @Composable @ReadOnlyComposable get() = if (SchemeIsDark) Color(0xFFFBBF24) else Color(0xFF8F5300)

    /** Ring and chip colours, in order of size. */
    val Slices = listOf(
        Color(0xFFF5A524), Color(0xFF3B82F6), Color(0xFF8B5CF6), Color(0xFF22C55E),
        Color(0xFFEF4444), Color(0xFFEC4899), Color(0xFF14B8A6), Color(0xFF94A3B8))
}

private val MoneyShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(28.dp),
)

private val MoneyType = Typography(
    displaySmall = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineLarge = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp, lineHeight = 36.sp),
    headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp, lineHeight = 32.sp),
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp, lineHeight = 28.sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 26.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
)

@Composable
private fun isAppDark() = when (Look.mode) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }

@Composable
fun MoneyTheme(content: @Composable () -> Unit) {
    val dark = isAppDark()
    val ctx = LocalContext.current
    val scheme: ColorScheme = when {
        Look.wallpaper && Look.wallpaperAvailable -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> VioletDark
        else -> VioletLight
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
