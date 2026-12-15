package com.usbtether.livemonitor.ui

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.usbtether.livemonitor.ui.theme.TetherMonitorTheme
import com.usbtether.livemonitor.watcher.TetherWatcher

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        TetherWatcher.ensureArmed(this)
        setContent {
            TetherMonitorTheme {
                MainScreen()
            }
        }
    }
}
