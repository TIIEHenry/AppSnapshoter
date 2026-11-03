package tiiehenry.android.app.snapshot.main.settings.about

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.databinding.ActivityOpenSourceBinding
import tiiehenry.android.app.snapshot.databinding.ItemAboutRowBinding

class OpenSourceActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityOpenSourceBinding.inflate(layoutInflater)
        setContentView(binding.root)
        installSettingsToolbar(
            binding.toolbar,
            binding.toolbarHeader,
            getString(R.string.about_attributions),
        )
        installSettingsInsets(binding.toolbarHeader, binding.openSourceRoot)
        AboutContent.attributions.forEachIndexed { index, item ->
            if (index > 0) {
                binding.openSourceCard.addView(AboutRows.divider(this))
            }
            val row = ItemAboutRowBinding.inflate(layoutInflater, binding.openSourceCard, false)
            AboutRows.bind(row, AboutText.attribution(this, item), onClick = null)
            binding.openSourceCard.addView(row.root)
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
