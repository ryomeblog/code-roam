package io.github.ryomeblog.coderoam

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.ryomeblog.coderoam.ui.AppRoot
import io.github.ryomeblog.coderoam.ui.theme.CodeRoamTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val container get() = (application as CodeRoamApp).container
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 前面にある間だけ自動判定。設定・ターミナルから戻るたびに再判定（onResume相当）。
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { container.setup.autoCheckWhileVisible() }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) // 拒否されても動作する
        }
        setContent { CodeRoamTheme { AppRoot(container) } }
    }
}
