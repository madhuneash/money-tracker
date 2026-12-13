package app.moneytracker.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.moneytracker.core.Categories

/** Colours from the design: deep purple, violet accent, green money in, red money out. */
object Palette {
    val Background = Color(0xFF140B24)
    val Surface = Color(0xFF1D1132)
    val Card = Color(0xFF2A1A45)
    val CardHigh = Color(0xFF37235A)
    val Line = Color(0xFF3A2860)
    val Accent = Color(0xFF8B5CF6)
    val AccentLight = Color(0xFFB79BFF)
    val Text = Color(0xFFF2ECFF)
    val Muted = Color(0xFF9E90BC)
    val Green = Color(0xFF4ADE80)
    val Red = Color(0xFFF87171)
    val Amber = Color(0xFFFBBF24)

    /** Ring and chip colours, in order of size. */
    val Slices = listOf(
        Color(0xFFF5A524), Color(0xFF3B82F6), Color(0xFF8B5CF6), Color(0xFF22C55E),
        Color(0xFFEF4444), Color(0xFFEC4899), Color(0xFF14B8A6), Color(0xFF94A3B8))
}

@Composable
fun MoneyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.Accent, onPrimary = Color.White, secondary = Palette.AccentLight,
            background = Palette.Background, onBackground = Palette.Text,
            surface = Palette.Surface, onSurface = Palette.Text, surfaceVariant = Palette.Card,
            onSurfaceVariant = Palette.Muted, outline = Palette.Line, error = Palette.Red,
            surfaceContainer = Palette.Surface, surfaceContainerHigh = Palette.Card, surfaceContainerHighest = Palette.CardHigh,
        ),
        typography = Typography(
            headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold),
            titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
            titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
            bodyLarge = TextStyle(fontSize = 15.sp),
            bodyMedium = TextStyle(fontSize = 14.sp),
            bodySmall = TextStyle(fontSize = 12.sp),
            labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
        ),
    ) {
        // Text without its own colour is light on the dark background, everywhere.
        androidx.compose.material3.Surface(color = Palette.Background, contentColor = Palette.Text, content = content)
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
