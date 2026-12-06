package app.moneytracker

import android.app.Application
import androidx.lifecycle.ProcessLifecycleOwner

class MoneyTrackerApp : Application() {
    lateinit var session: Session
        private set

    override fun onCreate() {
        super.onCreate()
        recordCrashes()
        app.moneytracker.data.Capture.wipeAll(this) // a bill photo left behind if the app stopped mid-read
        session = Session(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(session)
    }

    /**
     * If the app ever stops unexpectedly, note the kind of error and where in the code, so it can be
     * shown on the next start and read out for fixing. Only code names are kept, never your data.
     */
    private fun recordCrashes() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val root = generateSequence(error) { it.cause }.last()
                val where = root.stackTrace.take(6).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                getSharedPreferences("diagnostics", MODE_PRIVATE).edit()
                    .putString("last_crash", "${root.javaClass.name} at $where (version ${BuildConfig.VERSION_NAME})")
                    .commit()
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** The note from the last crash, once; null if there was none. */
    fun takeCrashNote(): String? {
        val prefs = getSharedPreferences("diagnostics", MODE_PRIVATE)
        return prefs.getString("last_crash", null)?.also { prefs.edit().remove("last_crash").apply() }
    }
}
