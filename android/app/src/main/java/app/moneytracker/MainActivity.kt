package app.moneytracker

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.fragment.app.FragmentActivity
import app.moneytracker.ui.LockScreen
import app.moneytracker.ui.MainScreen
import app.moneytracker.ui.MoneyTheme
import app.moneytracker.ui.PageWidth
import app.moneytracker.ui.GiftCardsPanel
import app.moneytracker.ui.laptop.LaptopCard
import app.moneytracker.ui.laptop.syncWithLaptop

/** A FragmentActivity because the fingerprint prompt needs one. */
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No screenshots, screen recording, or preview in the recent-apps list. Debug builds, used only
        // for testing on the laptop with made-up data, leave screenshots on so the screens can be checked.
        if (!BuildConfig.DEBUG) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
            if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        }
        // Drawn behind the status and navigation bars; the theme picks light or dark icons for them.
        enableEdgeToEdge()
        app.moneytracker.ui.Look.load(this)
        app.moneytracker.ui.Privacy.load(this)
        val session = (application as MoneyTrackerApp).session
        setContent {
            MoneyTheme { PageWidth {
                AnimatedContent(session.unlocked, transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) }, label = "lock") { open ->
                    if (open) MainScreen(session, gifts = { GiftCardsPanel(session) { syncWithLaptop(session, quiet = false) } },
                        laptop = { LaptopCard(session) },
                        autoSync = { syncWithLaptop(session, quiet = true) })
                    else LockScreen(session)
                }
            } }
        }
    }
}
