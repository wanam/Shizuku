package moe.shizuku.manager.home

import android.Manifest
import android.content.DialogInterface
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.shizuku.manager.starter.StartToken
import moe.shizuku.manager.starter.ServerWatchdog
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.databinding.AboutDialogBinding
import moe.shizuku.manager.databinding.HomeActivityBinding
import moe.shizuku.manager.utils.UpdateChecker
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.management.appsViewModel
import moe.shizuku.manager.settings.SettingsActivity
import moe.shizuku.manager.utils.AppIconCache
import rikka.core.ktx.unsafeLazy
import rikka.lifecycle.Status
import rikka.lifecycle.viewModels
import rikka.recyclerview.addEdgeSpacing
import rikka.recyclerview.addItemSpacing
import rikka.recyclerview.fixEdgeEffect
import rikka.shizuku.Shizuku

abstract class HomeActivity : AppBarActivity() {

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        checkServerStatus(newServer = true)
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        checkServerStatus(newServer = true)
    }

    private val homeModel by viewModels { HomeViewModel() }
    private val appsModel by appsViewModel()
    private val adapter by unsafeLazy { HomeAdapter(homeModel, appsModel) }

    private var afterLocalNetworkRequest: (() -> Unit)? = null

    private val localNetworkRequest =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Go on either way: without the permission, Android shows its device picker instead.
            afterLocalNetworkRequest?.also { afterLocalNetworkRequest = null }?.invoke()
        }

    /**
     * Runs [action], first asking for the local network permission where Android 17 wants it:
     * without it, each search for wireless debugging opens a picker of every adb device on the
     * network, and a search with no screen, as on boot, finds nothing.
     */
    fun withLocalNetworkPermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT < 37 || checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK)
            == PackageManager.PERMISSION_GRANTED) {
            action()
            return
        }
        afterLocalNetworkRequest = action
        localNetworkRequest.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val binding = HomeActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)

        homeModel.serviceStatus.observe(this) {
            if (it.status == Status.SUCCESS) {
                val status = homeModel.serviceStatus.value?.data ?: return@observe
                adapter.updateData()
                // Only from a server that runs: a stopped one has no uid, and opening the app then
                // turned a root setup into an ADB one, which broke the start on boot and the
                // watchdog, which start the way it says.
                if (status.uid != -1) {
                    ShizukuSettings.setLastLaunchMode(if (status.uid == 0) ShizukuSettings.LaunchMethod.ROOT else ShizukuSettings.LaunchMethod.ADB)
                }
            }
        }
        homeModel.update.observe(this) {
            adapter.updateData()
        }
        homeModel.updateCheckResult.observe(this) { result ->
            val text = when (result.take() ?: return@observe) {
                // The card shows it, with the version and the way to it.
                is UpdateChecker.Outcome.Newer -> R.string.home_update_title
                UpdateChecker.Outcome.UpToDate -> R.string.update_up_to_date
                UpdateChecker.Outcome.Failed -> R.string.update_check_failed
            }
            Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
        }
        appsModel.grantedCount.observe(this) {
            if (it.status == Status.SUCCESS) {
                adapter.updateData()
            }
        }

        val recyclerView = binding.list
        recyclerView.adapter = adapter
        recyclerView.fixEdgeEffect()
        recyclerView.addItemSpacing(top = 4f, bottom = 4f, unit = TypedValue.COMPLEX_UNIT_DIP)
        recyclerView.addEdgeSpacing(top = 4f, bottom = 4f, left = 16f, right = 16f, unit = TypedValue.COMPLEX_UNIT_DIP)

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
    }

    override fun onResume() {
        super.onResume()
        checkServerStatus()
    }

    private fun checkServerStatus(newServer: Boolean = false) {
        homeModel.reload()
        homeModel.checkForUpdate()
        // Each time the screen shows, not only when the binder comes: the apps may have changed
        // in the list since, and a read that failed, as one made while a new server is still
        // starting, would show 0 until the next binder. The count lists every installed app on
        // the server, so a recent one is kept when nothing was allowed or denied since.
        if (Shizuku.pingBinder()) {
            if (newServer) appsModel.load(onlyCount = true) else appsModel.loadCountIfStale()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_about -> {
                val binding = AboutDialogBinding.inflate(LayoutInflater.from(this), null, false)
                binding.sourceCode.movementMethod = LinkMovementMethod.getInstance()
                binding.sourceCode.text = getString(
                    R.string.about_view_source_code,
                    // This fork's repository, where its releases and its source are.
                    "<b><a href=\"https://github.com/${BuildConfig.UPDATE_REPO}\">GitHub</a></b>"
                ).toHtml()
                binding.icon.setImageBitmap(
                    AppIconCache.getOrLoadBitmap(
                        this,
                        applicationInfo,
                        Process.myUid() / 100000,
                        resources.getDimensionPixelOffset(R.dimen.default_app_icon_size)
                    )
                )
                binding.versionName.text = packageManager.getPackageInfo(packageName, 0).versionName
                MaterialAlertDialogBuilder(this)
                    .setView(binding.root)
                    .show()
                true
            }
            R.id.action_check_update -> {
                homeModel.checkForUpdateNow()
                true
            }
            R.id.action_stop -> {
                // Not asked with a ping: a server that does not answer is one to stop too.
                if (Shizuku.getBinder() == null) {
                    return true
                }
                MaterialAlertDialogBuilder(this)
                    .setMessage(R.string.dialog_stop_message)
                    .setPositiveButton(android.R.string.ok) { _: DialogInterface?, _: Int ->
                        val app = applicationContext
                        // Off the main thread: the server may not answer.
                        Thread({
                            try {
                                // A stop the user asked for is not one to undo.
                                ServerWatchdog.onStoppedByUser(app)
                                StartToken.forget()
                                Shizuku.exit()
                            } catch (e: Throwable) {
                            }
                        }, "stop-server").start()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                true
            }
            R.id.action_settings -> {
                startActivity(Intent(this, SettingsActivity::class.java))
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

}
