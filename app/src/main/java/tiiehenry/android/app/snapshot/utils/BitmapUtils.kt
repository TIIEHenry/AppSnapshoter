package tiiehenry.android.app.snapshot.utils

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable

fun drawableToBitmap(drawable: Drawable?): Bitmap? {
    if (drawable == null) return null
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
        return drawable.bitmap
    }
    val sized = drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0
    val bitmap = Bitmap.createBitmap(
        if (sized) drawable.intrinsicWidth else 1,
        if (sized) drawable.intrinsicHeight else 1,
        Bitmap.Config.ARGB_8888
    )
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bitmap
}
