package tiiehenry.android.app.snapshot.external

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.color.MaterialColors
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.databinding.FragmentExternalAccessBinding
import tiiehenry.android.app.snapshot.databinding.ItemExternalCallerBinding

class ExternalAccessFragment : BottomSheetDialogFragment() {
    private var _binding: FragmentExternalAccessBinding? = null
    private val binding get() = _binding!!
    private val access by lazy { ExternalAccessStore(requireContext()) }
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (_binding != null) renderNotifyHint()
        }

    override fun getTheme(): Int = R.style.ThemeOverlay_AppSnapshot_BottomSheet

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentExternalAccessBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // Retry a listener that failed at startup, so the status below is current.
        ExternalRuntime.refresh(requireContext())
        render()
        binding.targetMode.setOnCheckedChangeListener { _, checkedId ->
            val mode = if (checkedId == R.id.mode_all) TargetMode.ALL else TargetMode.WHITELIST
            access.update { it.copy(targetMode = mode) }
        }
        binding.whitelist.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveWhitelist()
        }
        binding.btnRevoke.setOnClickListener {
            access.update { it.copy(approved = emptySet(), pending = emptySet(), mcpEnabled = false, mcpTokenHash = "") }
            binding.mcpToken.text = ""
            ExternalRuntime.refresh(requireContext())
            render()
        }
        binding.notifyHint.setOnClickListener { openNotificationSettings() }
    }

    override fun onResume() {
        super.onResume()
        // The user may come back from system notification settings, or from an app that just called in.
        if (_binding != null) {
            renderNotifyHint()
            renderCallers()
        }
    }

    private fun saveWhitelist() {
        val packages = binding.whitelist.text?.toString().orEmpty()
            .split('\n', ' ', ',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        access.update { it.copy(targetPackages = packages) }
    }

    private fun render() {
        val state = access.read()
        binding.switchEnabled.setOnCheckedChangeListener(null)
        binding.switchMcp.setOnCheckedChangeListener(null)
        binding.switchEnabled.isChecked = state.enabled
        binding.switchMcp.isChecked = state.mcpEnabled
        binding.modeAll.isChecked = state.targetMode == TargetMode.ALL
        binding.modeWhitelist.isChecked = state.targetMode == TargetMode.WHITELIST
        if (!binding.whitelist.hasFocus()) {
            binding.whitelist.setText(state.targetPackages.joinToString("\n"))
        }
        renderCallers()
        renderNotifyHint()
        renderMcpStatus()
        binding.switchEnabled.setOnCheckedChangeListener { _, checked ->
            access.update { it.copy(enabled = checked) }
            ExternalRuntime.refresh(requireContext())
            if (checked) requestNotificationPermission()
            renderNotifyHint()
            renderMcpStatus()
        }
        binding.switchMcp.setOnCheckedChangeListener { _, checked ->
            val token = if (checked) ExternalRuntime.newToken() else ""
            access.update { stateNow ->
                if (!checked) {
                    stateNow.copy(mcpEnabled = false)
                } else {
                    stateNow.copy(
                        mcpEnabled = true,
                        mcpTokenHash = McpInstanceServer.sha256(token),
                        approved = stateNow.approved + ExternalAccess.mcpCaller,
                    )
                }
            }
            binding.mcpToken.text = if (checked) getString(R.string.external_mcp_token, token) else ""
            ExternalRuntime.refresh(requireContext())
            renderMcpStatus()
        }
    }

    /** 待同意行可同意或拒绝，已同意行可撤销。`local.mcp` 由 MCP 开关管理，不画在这里。 */
    private fun renderCallers() {
        val state = access.read()
        binding.callers.removeAllViews()
        addCallerRows(getString(R.string.external_caller_pending_title), state.pending, pending = true)
        addCallerRows(getString(R.string.external_caller_approved_title), state.approved, pending = false)
    }

    private fun addCallerRows(title: String, callers: Set<CallerId>, pending: Boolean) {
        val visible = callers
            .filter { it != ExternalAccess.mcpCaller }
            .sortedWith(compareBy(CallerId::packageName, CallerId::certSha256))
        if (visible.isEmpty()) return
        binding.callers.addView(TextView(requireContext()).apply {
            text = title
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            val pad = (8 * resources.displayMetrics.density).toInt()
            setPadding(0, pad, 0, pad / 2)
        })
        visible.forEach { caller ->
            val row = ItemExternalCallerBinding.inflate(layoutInflater, binding.callers, true)
            row.callerLabel.text = getString(
                R.string.external_caller_label,
                caller.packageName,
                caller.certSha256.take(12),
            )
            row.btnApprove.visibility = if (pending) View.VISIBLE else View.GONE
            row.btnReject.visibility = if (pending) View.VISIBLE else View.GONE
            row.btnRevoke.visibility = if (pending) View.GONE else View.VISIBLE
            if (pending) {
                row.btnApprove.setOnClickListener { changeCaller { ExternalAccess.approve(it, caller) } }
                row.btnReject.setOnClickListener { changeCaller { ExternalAccess.reject(it, caller) } }
            } else {
                row.btnRevoke.setOnClickListener { changeCaller { ExternalAccess.revoke(it, caller) } }
            }
        }
    }

    private fun changeCaller(block: (ExternalAccessState) -> ExternalAccessState) {
        access.update(block)
        if (_binding != null) renderCallers()
    }

    /** Without notifications a background switch request has no way to reach the confirm page. */
    private fun renderNotifyHint() {
        val blocked = access.read().enabled && !InstanceConfirmations.canNotify(requireContext())
        binding.notifyHint.visibility = if (blocked) View.VISIBLE else View.GONE
    }

    private fun renderMcpStatus() {
        val status = ExternalRuntime.mcpStatus(requireContext())
        val text = when (status) {
            McpStatus.Off -> ""
            McpStatus.ServiceDisabled -> getString(R.string.external_mcp_service_off)
            McpStatus.Listening -> getString(R.string.external_mcp_listening, McpInstanceServer.PORT)
            is McpStatus.Failed ->
                if (status.reason.isEmpty()) {
                    getString(R.string.external_mcp_failed, McpInstanceServer.PORT)
                } else {
                    getString(R.string.external_mcp_failed_reason, McpInstanceServer.PORT, status.reason)
                }
        }
        val colorAttr = if (status is McpStatus.Failed) {
            androidx.appcompat.R.attr.colorError
        } else {
            com.google.android.material.R.attr.colorOnSurfaceVariant
        }
        binding.mcpStatus.text = text
        binding.mcpStatus.setTextColor(MaterialColors.getColor(binding.mcpStatus, colorAttr))
        binding.mcpStatus.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            requireContext(), Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun openNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, requireContext().packageName)
        runCatching { startActivity(intent) }
    }

    override fun onDestroyView() {
        saveWhitelist()
        _binding = null
        super.onDestroyView()
    }
}
