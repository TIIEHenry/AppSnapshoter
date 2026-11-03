package tiiehenry.android.app.snapshot.main.settings.about

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import tiiehenry.android.app.snapshot.BuildConfig
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.databinding.ActivityAboutBinding
import tiiehenry.android.app.snapshot.databinding.ItemAboutRowBinding
import tiiehenry.android.app.snapshot.databinding.ItemAboutSectionBinding

class AboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)
        installSettingsToolbar(binding.toolbar, binding.toolbarHeader, getString(R.string.about))
        installSettingsInsets(binding.toolbarHeader, binding.aboutRoot)
        bindIdentity(binding)
        addSection(binding, R.string.about_section_developer, AboutContent.developer())
        addSection(binding, R.string.about_section_community, AboutContent.community())
        addSection(binding, R.string.about_section_app_info, AboutContent.appInfo())
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun bindIdentity(binding: ActivityAboutBinding) {
        val version = AboutContent.versionText(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        val tagline = getString(R.string.about_tagline)
        val name = getString(R.string.app_name)
        binding.aboutName.text = name
        binding.aboutVersion.text = version
        binding.aboutTagline.text = tagline
        binding.aboutIdentity.contentDescription = getString(
            R.string.about_identity_cd,
            name,
            version,
            tagline,
        )
    }

    private fun addSection(binding: ActivityAboutBinding, titleRes: Int, items: List<AboutItem>) {
        val section = ItemAboutSectionBinding.inflate(layoutInflater, binding.aboutSections, true)
        section.sectionTitle.setText(titleRes)
        items.forEachIndexed { index, item ->
            if (index > 0 && item.style == AboutRowStyle.Action) {
                section.sectionCard.addView(AboutRows.divider(this))
            }
            val row = ItemAboutRowBinding.inflate(layoutInflater, section.sectionCard, false)
            AboutRows.bind(row, AboutText.row(this, item)) { anchor ->
                AboutActions.perform(this, anchor, item)
            }
            section.sectionCard.addView(row.root)
        }
    }
}
