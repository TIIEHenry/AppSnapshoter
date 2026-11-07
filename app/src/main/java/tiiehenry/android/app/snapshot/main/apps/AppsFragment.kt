package tiiehenry.android.app.snapshot.main.apps

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.Toast
import com.google.android.material.tabs.TabLayout
import androidx.recyclerview.widget.RecyclerView
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.main.MainActivity
import tiiehenry.android.app.snapshot.main.launch.app.AppConfigFragment
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.databinding.FragmentAppsBinding
import tiiehenry.android.app.snapshot.databinding.LayoutSearchFieldBinding
import tiiehenry.android.app.snapshot.group.GroupMembershipResolver
import tiiehenry.android.app.snapshot.group.UninstallAppResult
import tiiehenry.android.app.snapshot.ui.widget.TagsFilterLayout

class AppsFragment : BaseAppsFragment<FragmentAppsBinding>() {

    private lateinit var appsAdapter: AppsAdapter
    private var appsPopup: AppsItemPopupMenu? = null

    override val ignoredAppsMode: AppsListComponent.IgnoredAppsMode =
        AppsListComponent.IgnoredAppsMode.HIDE_IGNORED

    override fun createBinding(inflater: LayoutInflater, container: ViewGroup?): FragmentAppsBinding {
        return FragmentAppsBinding.inflate(inflater, container, false)
    }

    override fun getRecyclerView(binding: FragmentAppsBinding): RecyclerView = binding.appsRecyclerView

    override fun getUserTabLayout(binding: FragmentAppsBinding): TabLayout =
        binding.appsFilterRow.userTabLayout

    override fun getFilterSystemButton(binding: FragmentAppsBinding): ImageButton =
        binding.appsFilterRow.btnFilterSystem

    override fun getFilterUserButton(binding: FragmentAppsBinding): ImageButton =
        binding.appsFilterRow.btnFilterUser

    override fun getUngroupedFilterButton(binding: FragmentAppsBinding): ImageButton =
        binding.appsFilterRow.btnFilterUngrouped

    override fun getGroupedFilterButton(binding: FragmentAppsBinding): ImageButton =
        binding.appsFilterRow.btnFilterGrouped

    override fun getTagsFilterLayout(binding: FragmentAppsBinding): TagsFilterLayout = binding.tagsFilterLayout

    override fun getSearchFieldBinding(binding: FragmentAppsBinding): LayoutSearchFieldBinding =
        binding.searchField

    override fun getSearchToggle(binding: FragmentAppsBinding): ImageView =
        binding.appsFilterRow.btnSearchToggle

    override fun getSearchTransitionHost(binding: FragmentAppsBinding): ViewGroup =
        binding.appsFilterHeader

    override fun setupRecyclerViewAdapter(binding: FragmentAppsBinding) {
        appsPopup = AppsItemPopupMenu(
            context = requireContext(),
            fragmentManager = parentFragmentManager,
            snapshotViewModel = snapshotViewModel,
            onNavigateToGroup = { groupId, packageName ->
                snapshotViewModel.requestNavigateToGroup(groupId, packageName)
                (requireActivity() as MainActivity).selectBottomNavTab(R.id.launcherFragment)
            },
            onUninstall = { appInfo ->
                snapshotViewModel.uninstallApp(appInfo.packageName, appInfo.userId) { result ->
                    val ctx = context ?: return@uninstallApp
                    when (result) {
                        UninstallAppResult.Success -> Unit
                        UninstallAppResult.Busy -> Toast.makeText(
                            ctx,
                            R.string.batch_operation_in_progress,
                            Toast.LENGTH_SHORT,
                        ).show()
                        UninstallAppResult.Failed -> Toast.makeText(
                            ctx,
                            R.string.apps_popup_uninstall_failed,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            },
        )
        appsAdapter = AppsAdapter(
            membershipIndexProvider = {
                GroupMembershipResolver.buildMembershipIndex(
                    snapshotViewModel.groupList.value.orEmpty()
                )
            },
            onItemClick = { appInfo ->
                val fragment = AppConfigFragment.newInstance(appInfo.packageName, appInfo.userId)
                fragment.show(parentFragmentManager, fragment.tag)
            },
            onItemLongClick = { anchor, appInfo, membership ->
                appsPopup?.show(anchor, appInfo, membership)
            },
        )
        binding.appsRecyclerView.adapter = appsAdapter

        snapshotViewModel.groupList.observe(viewLifecycleOwner) {
            if (::appsAdapter.isInitialized) {
                appsAdapter.refreshMembership()
            }
        }
    }

    override fun onAppsLoadingStateChanged(isLoading: Boolean) {
        if (isLoading) {
            binding.progressBar.visibility = android.view.View.VISIBLE
            binding.appsRecyclerView.visibility = android.view.View.GONE
        } else {
            binding.progressBar.visibility = android.view.View.GONE
            binding.appsRecyclerView.visibility = android.view.View.VISIBLE
        }
    }

    override fun onFilteredAppsChanged(apps: List<AppInfo>) {
        appsAdapter.submitList(apps)
    }

    override fun onDestroyView() {
        appsPopup?.dismiss()
        appsPopup = null
        super.onDestroyView()
    }
}
