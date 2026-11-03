package tiiehenry.android.app.snapshot.main.settings.about

import android.content.res.Configuration
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.appbar.MaterialToolbar
import tiiehenry.android.app.snapshot.R

internal fun AppCompatActivity.installSettingsToolbar(
    toolbar: MaterialToolbar,
    header: View,
    title: String,
) {
    setSupportActionBar(toolbar)
    supportActionBar?.apply {
        setDisplayHomeAsUpEnabled(true)
        this.title = title
    }
    val backgroundColor = ContextCompat.getColor(this, R.color.background)
    toolbar.setBackgroundColor(backgroundColor)
    toolbar.backgroundTintList = null
    header.setBackgroundColor(backgroundColor)
}

internal fun AppCompatActivity.installSettingsInsets(header: View, root: View) {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    val light = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
        Configuration.UI_MODE_NIGHT_YES
    controller.isAppearanceLightStatusBars = light
    ViewCompat.setOnApplyWindowInsetsListener(header) { view, insets ->
        view.updatePadding(top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top)
        insets
    }
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        view.updatePadding(bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
        insets
    }
}
