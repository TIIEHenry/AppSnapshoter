package tiiehenry.android.app.snapshot.main.settings.about

import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.databinding.ItemAboutRowBinding

internal object AboutRows {

    fun bind(binding: ItemAboutRowBinding, model: AboutRowModel, onClick: ((View) -> Unit)?) {
        val root = binding.root
        val horizontal = root.dp(16)
        when (model.kind) {
            AboutRowStyle.Headline -> {
                root.minimumHeight = 0
                root.setPadding(horizontal, root.dp(16), horizontal, root.dp(2))
            }
            AboutRowStyle.Note -> {
                root.minimumHeight = 0
                root.setPadding(horizontal, 0, horizontal, root.dp(12))
            }
            AboutRowStyle.Action -> {
                val vertical = root.dp(10)
                root.minimumHeight = root.dp(48)
                root.setPadding(horizontal, vertical, horizontal, vertical)
            }
        }

        binding.aboutRowTitle.text = model.title
        binding.aboutRowTitle.setTextColor(
            ContextCompat.getColor(
                root.context,
                if (model.kind == AboutRowStyle.Note) R.color.on_surface_variant else R.color.on_surface,
            )
        )
        binding.aboutRowTitle.textSize = if (model.kind == AboutRowStyle.Note) 13f else 16f
        binding.aboutRowTitle.typeface = if (model.kind == AboutRowStyle.Note) {
            Typeface.DEFAULT
        } else {
            Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

        if (model.subtitle.isNullOrEmpty()) {
            binding.aboutRowValue.visibility = View.GONE
        } else {
            binding.aboutRowValue.visibility = View.VISIBLE
            binding.aboutRowValue.text = model.subtitle
        }

        val icon = AboutText.trailingIcon(model.trailing)
        if (icon == 0) {
            binding.aboutRowTrailing.visibility = View.GONE
        } else {
            binding.aboutRowTrailing.visibility = View.VISIBLE
            binding.aboutRowTrailing.setImageResource(icon)
        }

        root.contentDescription = model.contentDescription
        root.isFocusable = true
        root.isClickable = model.enabled
        root.foreground = ContextCompat.getDrawable(root.context, R.drawable.about_row_pressed)
        if (model.enabled && onClick != null) {
            root.setOnClickListener { onClick(root) }
        } else {
            root.setOnClickListener(null)
        }
    }

    fun divider(context: Context): View {
        val density = context.resources.displayMetrics.density
        val height = density.toInt().coerceAtLeast(1)
        return View(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.toolbar_divider))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                height,
            ).apply {
                marginStart = (16 * density).toInt()
            }
        }
    }

    private fun View.dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
