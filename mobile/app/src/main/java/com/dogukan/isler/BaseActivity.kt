package com.dogukan.isler

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import java.util.Locale

enum class ThemeChoice(val label: String) { SYSTEM("Sistem"), LIGHT("Açık"), DARK("Koyu") }

/** Applies the chosen theme and Turkish to everything on the screen, including the system's date and time pickers. */
abstract class BaseActivity : ComponentActivity() {
    private lateinit var shownTheme: ThemeChoice

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        shownTheme = base.app.settings.theme
        applyOverrideConfiguration(Configuration().apply {
            setLocale(Locale.forLanguageTag("tr-TR"))
            fontScale = 0f // 0 = keep the phone's own setting
            uiMode = when (shownTheme) {
                ThemeChoice.SYSTEM -> Configuration.UI_MODE_NIGHT_UNDEFINED
                ThemeChoice.LIGHT -> Configuration.UI_MODE_NIGHT_NO
                ThemeChoice.DARK -> Configuration.UI_MODE_NIGHT_YES
            }
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        super.onCreate(savedInstanceState)
    }

    override fun onStart() {
        super.onStart()
        if (shownTheme != app.settings.theme) recreate()
    }
}
