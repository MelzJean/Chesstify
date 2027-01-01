package com.android.casipong.chesstify

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.android.casipong.chesstify.ui.main.MainRoute
import com.android.casipong.chesstify.ui.main.MainViewModel
import com.android.casipong.chesstify.ui.theme.ChesstifyTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            ChesstifyTheme {
                val mainViewModel: MainViewModel = viewModel(factory = MainViewModel.Factory)
                MainRoute(viewModel = mainViewModel)
            }
        }
    }
}
