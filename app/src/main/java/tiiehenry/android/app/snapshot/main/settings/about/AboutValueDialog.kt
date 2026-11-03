package tiiehenry.android.app.snapshot.main.settings.about

import android.app.Dialog
import android.os.Bundle
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.databinding.DialogAboutQrBinding

/**
 * 二维码和手动复制。跟 Activity 一起保存，配置变更后还在。
 * 中间内容滚动，关闭和复制留在底部。
 */
internal class AboutValueDialog : DialogFragment() {

    private var binding: DialogAboutQrBinding? = null
    private var capListener: ViewTreeObserver.OnGlobalLayoutListener? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = DialogAboutQrBinding.inflate(layoutInflater)
        this.binding = binding
        val args = requireArguments()
        val label = args.getString(ARG_LABEL).orEmpty()
        val value = args.getString(ARG_VALUE).orEmpty()
        val note = args.getString(ARG_NOTE).orEmpty()
        val imageRes = args.getInt(ARG_IMAGE)
        binding.qrLabel.isVisible = label.isNotEmpty()
        binding.qrLabel.text = label
        binding.qrValue.text = value
        binding.qrNote.text = note
        if (imageRes == 0) {
            binding.qrImage.isVisible = false
        } else {
            binding.qrImage.isVisible = true
            binding.qrImage.setImageResource(imageRes)
        }
        val dialog = Dialog(requireContext())
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(binding.root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.setCanceledOnTouchOutside(true)
        binding.btnCopy.setOnClickListener {
            val host = activity ?: return@setOnClickListener
            if (AboutActions.copyToClipboard(host, value)) {
                AboutActions.toast(host, R.string.about_copied)
            } else {
                AboutActions.toast(host, R.string.about_copy_failed)
            }
        }
        binding.btnClose.setOnClickListener { dismiss() }
        return dialog
    }

    override fun onStart() {
        super.onStart()
        val window = dialog?.window ?: return
        val root = binding?.root ?: return
        window.setLayout(dialogWidth(), WindowManager.LayoutParams.WRAP_CONTENT)
        if (capListener == null) {
            val listener = ViewTreeObserver.OnGlobalLayoutListener { capScroll() }
            capListener = listener
            root.viewTreeObserver.addOnGlobalLayoutListener(listener)
        }
        capScroll()
    }

    override fun onDestroyView() {
        val root = binding?.root
        val listener = capListener
        if (root != null && listener != null && root.viewTreeObserver.isAlive) {
            root.viewTreeObserver.removeOnGlobalLayoutListener(listener)
        }
        capListener = null
        binding = null
        super.onDestroyView()
    }

    private fun capScroll() {
        val binding = binding ?: return
        val scroll = binding.qrScroll
        val fields = scroll.getChildAt(0) ?: return
        val actions = binding.qrActions
        if (fields.height == 0 || actions.height == 0) return
        val maxDialog = (resources.displayMetrics.heightPixels * 0.9f).toInt()
        val chrome = actions.height + binding.root.paddingTop + binding.root.paddingBottom +
            (actions.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin.orZero() +
            (actions.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin.orZero()
        val maxScroll = (maxDialog - chrome).coerceAtLeast(0)
        val target = if (fields.height > maxScroll) {
            maxScroll
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        if (scroll.layoutParams.height != target) {
            scroll.layoutParams.height = target
            scroll.requestLayout()
        }
    }

    private fun dialogWidth(): Int {
        val density = resources.displayMetrics.density
        val margin = (16 * density).toInt() * 2
        val max = (480 * density).toInt()
        return (resources.displayMetrics.widthPixels - margin).coerceAtMost(max)
    }

    companion object {
        const val TAG = "about-value"
        private const val ARG_LABEL = "label"
        private const val ARG_VALUE = "value"
        private const val ARG_NOTE = "note"
        private const val ARG_IMAGE = "image"

        fun show(
            activity: FragmentActivity,
            label: String,
            value: String,
            note: String,
            imageRes: Int,
        ) {
            val fm = activity.supportFragmentManager
            if (fm.isStateSaved) return
            (fm.findFragmentByTag(TAG) as? DialogFragment)?.dismiss()
            AboutValueDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_LABEL, label)
                    putString(ARG_VALUE, value)
                    putString(ARG_NOTE, note)
                    putInt(ARG_IMAGE, imageRes)
                }
            }.show(fm, TAG)
        }
    }
}

private fun Int?.orZero(): Int = this ?: 0
