package tiiehenry.android.app.snapshot.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.ImageView
import androidx.annotation.DrawableRes
import com.bumptech.glide.Glide

/**
 * The only place that starts a Glide load. Glide throws `IllegalArgumentException` for a destroyed
 * host Activity, which kills the whole process, a running restore included; a view inflated by an
 * Activity that was recreated (dark mode switch) can still be bound, so the host is checked first.
 * The load follows the view's Fragment or Activity lifecycle.
 */
fun ImageView.loadAppIcon(model: Any?, @DrawableRes fallback: Int = android.R.drawable.sym_def_app_icon) {
    if (hostDestroyed(context)) return
    Glide.with(this).load(model).error(fallback).into(this)
}

fun ImageView.clearAppIcon(@DrawableRes placeholder: Int = android.R.drawable.sym_def_app_icon) {
    if (!hostDestroyed(context)) Glide.with(this).clear(this)
    setImageResource(placeholder)
}

private fun hostDestroyed(context: Context): Boolean = context.findActivity()?.isDestroyed == true

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current != null) {
        if (current is Activity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}
