package org.dabula.vpn.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dabula.vpn.R
import org.dabula.vpn.databinding.DialogAppUpdateBinding
import org.dabula.vpn.update.DownloadFailReason
import org.dabula.vpn.update.DownloadVerifyResult
import org.dabula.vpn.update.ReleaseInfo
import org.dabula.vpn.update.UpdateCheckResult
import org.dabula.vpn.update.UpdateChecker
import java.io.File

object UpdateDialog {

    fun show(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        onStatusChanged: () -> Unit = {}
    ): AlertDialog {
        val inflater = LayoutInflater.from(context)
        val dialogBinding = DialogAppUpdateBinding.inflate(inflater)
        val appContext = context.applicationContext
        val currentVersion = UpdateChecker.resolveInstalledVersion(appContext)
        val scope = lifecycleOwner.lifecycleScope

        var activeJob: Job? = null
        var availableRelease: ReleaseInfo? = null
        var verifiedApkFile: File? = null
        var waitingForUnknownSourcesPermission = false

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.update_dialog_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.update_download_install_button, null)
            .setNeutralButton(R.string.retry, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        val lifecycleObserver = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                activeJob?.cancel()
                if (dialog.isShowing) {
                    dialog.dismiss()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)

        fun positiveBtn(): Button? = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        fun neutralBtn(): Button? = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        fun negativeBtn(): Button? = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

        fun renderChecking() {
            dialogBinding.updateStatusText.setText(R.string.update_checking)
            dialogBinding.updateVersionDetailText.visibility = View.GONE
            dialogBinding.updateNotesScroll.visibility = View.GONE
            dialogBinding.updateProgressBar.visibility = View.VISIBLE
            dialogBinding.updateProgressBar.isIndeterminate = true
            dialogBinding.updateProgressText.visibility = View.GONE
            positiveBtn()?.visibility = View.GONE
            neutralBtn()?.visibility = View.GONE
            negativeBtn()?.setText(R.string.cancel)
        }

        fun renderUpToDate(latestVersion: String?) {
            val shownVersion = latestVersion?.removePrefix("v")?.takeIf { it.isNotEmpty() } ?: currentVersion
            dialogBinding.updateStatusText.text =
                context.getString(R.string.update_up_to_date, shownVersion)
            dialogBinding.updateVersionDetailText.visibility = View.GONE
            dialogBinding.updateNotesScroll.visibility = View.GONE
            dialogBinding.updateProgressBar.visibility = View.GONE
            dialogBinding.updateProgressText.visibility = View.GONE
            positiveBtn()?.visibility = View.GONE
            neutralBtn()?.visibility = View.GONE
            negativeBtn()?.setText(R.string.close)
        }

        fun renderUpdateAvailable(release: ReleaseInfo) {
            availableRelease = release
            dialogBinding.updateStatusText.text =
                context.getString(R.string.update_available_title, release.tagName)
            dialogBinding.updateVersionDetailText.text = context.getString(
                R.string.update_version_detail,
                currentVersion,
                release.apkAssetName
            )
            dialogBinding.updateVersionDetailText.visibility = View.VISIBLE
            if (release.releaseNotes.isNotBlank()) {
                dialogBinding.updateNotesText.text = release.releaseNotes
                dialogBinding.updateNotesScroll.visibility = View.VISIBLE
            } else {
                dialogBinding.updateNotesScroll.visibility = View.GONE
            }
            dialogBinding.updateProgressBar.visibility = View.GONE
            dialogBinding.updateProgressText.visibility = View.GONE
            positiveBtn()?.apply {
                visibility = View.VISIBLE
                isEnabled = true
                setText(R.string.update_download_install_button)
            }
            neutralBtn()?.visibility = View.GONE
            negativeBtn()?.setText(R.string.cancel)
        }

        fun renderCheckError(message: String) {
            dialogBinding.updateStatusText.text =
                context.getString(R.string.update_error_check, message)
            dialogBinding.updateVersionDetailText.visibility = View.GONE
            dialogBinding.updateNotesScroll.visibility = View.GONE
            dialogBinding.updateProgressBar.visibility = View.GONE
            dialogBinding.updateProgressText.visibility = View.GONE
            positiveBtn()?.visibility = View.GONE
            neutralBtn()?.apply {
                visibility = View.VISIBLE
                isEnabled = true
                setText(R.string.retry)
            }
            negativeBtn()?.setText(R.string.close)
        }

        fun renderDownloading(pct: Int) {
            dialogBinding.updateStatusText.setText(R.string.update_downloading)
            dialogBinding.updateProgressBar.visibility = View.VISIBLE
            dialogBinding.updateProgressBar.isIndeterminate = pct <= 0
            if (pct > 0) {
                dialogBinding.updateProgressBar.setProgressCompat(pct, true)
                dialogBinding.updateProgressText.text =
                    context.getString(R.string.update_progress_pct, pct)
                dialogBinding.updateProgressText.visibility = View.VISIBLE
            } else {
                dialogBinding.updateProgressText.visibility = View.GONE
            }
            positiveBtn()?.isEnabled = false
            neutralBtn()?.visibility = View.GONE
            negativeBtn()?.setText(R.string.cancel)
        }

        fun launchInstaller(apkFile: File) {
            if (!UpdateChecker.canInstallPackages(appContext)) {
                waitingForUnknownSourcesPermission = true
                dialogBinding.updateStatusText.setText(R.string.update_permission_needed)
                positiveBtn()?.apply {
                    visibility = View.VISIBLE
                    isEnabled = true
                    setText(R.string.update_open_settings)
                }
                neutralBtn()?.apply {
                    visibility = View.VISIBLE
                    isEnabled = true
                    setText(R.string.update_install_button)
                }
                return
            }
            waitingForUnknownSourcesPermission = false
            val launched = runCatching {
                context.startActivity(UpdateChecker.buildInstallIntent(appContext, apkFile))
            }.isSuccess
            if (launched) {
                dialog.dismiss()
            } else {
                Toast.makeText(
                    context,
                    R.string.update_install_launch_failed,
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        fun renderVerified(apkFile: File, release: ReleaseInfo) {
            verifiedApkFile = apkFile
            dialogBinding.updateStatusText.text =
                context.getString(R.string.update_ready_to_install, release.tagName)
            dialogBinding.updateProgressBar.visibility = View.GONE
            dialogBinding.updateProgressText.visibility = View.GONE
            positiveBtn()?.apply {
                visibility = View.VISIBLE
                isEnabled = true
                setText(R.string.update_install_button)
            }
            neutralBtn()?.visibility = View.GONE
            negativeBtn()?.setText(R.string.cancel)
            launchInstaller(apkFile)
        }

        fun renderDownloadError(failure: DownloadVerifyResult.Failed) {
            val message = when (failure.reason) {
                DownloadFailReason.INSECURE_URL -> context.getString(R.string.update_error_insecure)
                DownloadFailReason.MISSING_CHECKSUM ->
                    context.getString(R.string.update_error_missing_checksum)
                DownloadFailReason.CHECKSUM_MISMATCH ->
                    context.getString(R.string.update_error_checksum)
                DownloadFailReason.SIGNING_MISMATCH ->
                    context.getString(R.string.update_error_signing)
                DownloadFailReason.DOWNGRADE_BLOCKED ->
                    context.getString(R.string.update_error_downgrade)
                DownloadFailReason.NETWORK ->
                    context.getString(R.string.update_error_network, failure.detail.ifEmpty { "unknown" })
                DownloadFailReason.IO_ERROR ->
                    context.getString(R.string.update_error_io, failure.detail.ifEmpty { "unknown" })
            }
            dialogBinding.updateStatusText.text = message
            dialogBinding.updateProgressBar.visibility = View.GONE
            dialogBinding.updateProgressText.visibility = View.GONE
            positiveBtn()?.visibility = View.GONE
            neutralBtn()?.apply {
                visibility = View.VISIBLE
                isEnabled = true
                setText(R.string.retry)
            }
            negativeBtn()?.setText(R.string.close)
        }

        fun startCheck() {
            activeJob?.cancel()
            verifiedApkFile = null
            waitingForUnknownSourcesPermission = false
            renderChecking()
            activeJob = scope.launch {
                val result = withContext(Dispatchers.IO) {
                    UpdateChecker.checkForUpdateAndRecord(appContext, currentVersion)
                }
                if (!dialog.isShowing) return@launch
                onStatusChanged()
                when (result) {
                    is UpdateCheckResult.UpToDate -> renderUpToDate(result.latestVersion)
                    is UpdateCheckResult.UpdateAvailable -> renderUpdateAvailable(result.release)
                    is UpdateCheckResult.Error -> renderCheckError(result.message)
                }
            }
        }

        fun startDownload(release: ReleaseInfo) {
            activeJob?.cancel()
            verifiedApkFile = null
            waitingForUnknownSourcesPermission = false
            renderDownloading(0)
            activeJob = scope.launch {
                val result = withContext(Dispatchers.IO) {
                    UpdateChecker.downloadAndVerifyApk(appContext, release) { pct ->
                        dialogBinding.updateProgressBar.post {
                            if (dialog.isShowing) {
                                renderDownloading(pct)
                            }
                        }
                    }
                }
                if (!dialog.isShowing) return@launch
                when (result) {
                    is DownloadVerifyResult.Verified -> renderVerified(result.apkFile, result.release)
                    is DownloadVerifyResult.Failed -> renderDownloadError(result)
                }
            }
        }

        dialog.setOnShowListener {
            positiveBtn()?.setOnClickListener {
                val readyApk = verifiedApkFile
                if (readyApk != null && readyApk.isFile) {
                    if (waitingForUnknownSourcesPermission && !UpdateChecker.canInstallPackages(appContext)) {
                        runCatching {
                            context.startActivity(UpdateChecker.buildManageUnknownSourcesIntent(appContext))
                        }
                    } else {
                        launchInstaller(readyApk)
                    }
                    return@setOnClickListener
                }
                availableRelease?.let { startDownload(it) }
            }
            neutralBtn()?.setOnClickListener {
                val readyApk = verifiedApkFile
                if (readyApk != null && readyApk.isFile && waitingForUnknownSourcesPermission) {
                    launchInstaller(readyApk)
                    return@setOnClickListener
                }
                val rel = availableRelease
                if (rel != null) {
                    startDownload(rel)
                } else {
                    startCheck()
                }
            }
            startCheck()
        }

        dialog.setOnDismissListener {
            activeJob?.cancel()
            activeJob = null
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        }

        dialog.show()
        return dialog
    }
}
