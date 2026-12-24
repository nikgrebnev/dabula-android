package org.dabula.vpn.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.launch
import org.dabula.vpn.R
import org.dabula.vpn.databinding.BottomSheetLogsBinding
import org.dabula.vpn.vpn.VpnStateBus

class LogsBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetLogsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetLogsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        val sheet = (dialog as? BottomSheetDialog)
            ?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?: return
        val behavior = BottomSheetBehavior.from(sheet)
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
        behavior.skipCollapsed = true
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val initialPaddingBottom = view.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, windowInsets ->
            val bottomInset = windowInsets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
            ).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, initialPaddingBottom + bottomInset)
            windowInsets
        }
        ViewCompat.requestApplyInsets(view)

        binding.copyLogsButton.setOnClickListener {
            val text = VpnStateBus.logs.value.joinToString("\n")
            if (text.isEmpty()) return@setOnClickListener
            val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText(getString(R.string.more_logs_title), text))
            Toast.makeText(requireContext(), R.string.more_logs_copied, Toast.LENGTH_SHORT).show()
        }

        binding.shareLogsButton.setOnClickListener {
            val text = VpnStateBus.logs.value.joinToString("\n")
            if (text.isEmpty()) return@setOnClickListener
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            startActivity(Intent.createChooser(sendIntent, getString(R.string.more_logs_share)))
        }

        binding.clearLogsButton.setOnClickListener {
            VpnStateBus.clearLogs()
        }

        renderLogs(VpnStateBus.logs.value)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                VpnStateBus.logs.collect { lines ->
                    renderLogs(lines)
                }
            }
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun renderLogs(lines: List<String>) {
        val b = _binding ?: return
        val hasLogs = lines.isNotEmpty()
        b.copyLogsButton.isEnabled = hasLogs
        b.shareLogsButton.isEnabled = hasLogs
        b.clearLogsButton.isEnabled = hasLogs
        val actionAlpha = if (hasLogs) 1.0f else 0.4f
        b.copyLogsButton.alpha = actionAlpha
        b.shareLogsButton.alpha = actionAlpha
        b.clearLogsButton.alpha = actionAlpha

        if (!hasLogs) {
            b.logsContentText.setText(R.string.more_logs_empty)
            b.logsContentText.setTextColor(
                ContextCompat.getColor(requireContext(), R.color.dabula_on_surface_variant)
            )
            return
        }

        b.logsContentText.setTextColor(
            ContextCompat.getColor(requireContext(), R.color.dabula_on_surface)
        )
        b.logsContentText.text = lines.joinToString("\n")
        b.logsScrollView.post {
            _binding?.logsScrollView?.fullScroll(View.FOCUS_DOWN)
        }
    }

    companion object {
        const val TAG = "LogsBottomSheet"

        fun newInstance(): LogsBottomSheet = LogsBottomSheet()
    }
}
