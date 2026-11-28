package dev.bullskanr

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.bullskanr.ui.AppScaffold
import dev.bullskanr.ui.theme.BullSkanrTheme

/** Single activity; all screens are Compose (see [AppScaffold]). */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { BullSkanrTheme { AppScaffold() } }
    }
}
