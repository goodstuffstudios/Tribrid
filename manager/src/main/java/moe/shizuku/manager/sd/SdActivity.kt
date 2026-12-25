package moe.shizuku.manager.sd

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import moe.shizuku.manager.reliability.Shortcuts

class SdActivity : ComponentActivity() {
    private val vm: SdViewModel by viewModels()
    // Only for the progress notification; moving works either way
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TribridTheme {
                SdScreen(
                    vm = vm,
                    back = ::finish,
                    openAppInfo = { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", it, null))) },
                    openDeveloperOptions = { Shortcuts.forceAllow(this) },
                    openStorageSettings = { open(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) },
                    beforeMove = {
                        if (Build.VERSION.SDK_INT >= 33 &&
                            checkSelfPermission(POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) askNotifications.launch(POST_NOTIFICATIONS)
                    },
                    shareDiagnostics = {
                        vm.diagnostics { text ->
                            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Tribrid", text))
                            vm.say("Details copied")
                        }
                    },
                )
            }
        }
    }

    // Also picks up moves and switches made in system Settings
    override fun onResume() {
        super.onResume()
        vm.refresh()
    }

    private fun open(intent: Intent) = try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(this, "This phone doesn't have that settings page", Toast.LENGTH_LONG).show()
    }
}
