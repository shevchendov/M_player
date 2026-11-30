package com.mplayer.local

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.mplayer.local.ui.library.LibraryScreen
import com.mplayer.local.ui.theme.MplayerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MplayerTheme {
                Box(Modifier.fillMaxSize().background(MplayerTheme.colors.paper)) {
                    LibraryScreen()
                }
            }
        }
    }
}
