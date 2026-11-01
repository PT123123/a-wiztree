package com.mediaguardian.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.mediaguardian.app.navigation.MediaGuardianApp
import com.mediaguardian.core.designsystem.theme.MediaGuardianTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge-to-edge before the theme draws anything, or the gradient stops at the status bar.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MediaGuardianTheme { MediaGuardianApp() }
        }
    }
}
