package moe.shizuku.manager.freeze

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** What a home screen shortcut opens: wakes the app, starts it and gets out of the way. Has no screen of its own. */
class OpenFrozenActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra(PKG) ?: return finish()
        lifecycleScope.launch {
            val (open, problem) = Freezer.wake(pkg)
            if (open != null) startActivity(open) else Toast.makeText(applicationContext, problem, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    companion object {
        private const val PKG = "pkg"

        /** Returns false if the home screen doesn't take shortcuts. */
        fun pin(c: Context, app: FreezeApp): Boolean {
            if (!ShortcutManagerCompat.isRequestPinShortcutSupported(c)) return false
            val icon = c.packageManager.getApplicationIcon(app.pkg).toBitmap(192, 192)
            return ShortcutManagerCompat.requestPinShortcut(c, ShortcutInfoCompat.Builder(c, "open_${app.pkg}").setShortLabel(app.label)
                .setIcon(IconCompat.createWithBitmap(icon))
                .setIntent(Intent(c, OpenFrozenActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(PKG, app.pkg)).build(), null)
        }
    }
}
