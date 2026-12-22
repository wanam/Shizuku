package moe.shizuku.manager.home

import android.content.pm.PackageManager
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import java.util.concurrent.atomic.AtomicBoolean
import moe.shizuku.manager.starter.StartToken
import moe.shizuku.manager.application
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.Manifest
import moe.shizuku.manager.model.ServiceStatus
import moe.shizuku.manager.utils.Logger.LOGGER
import moe.shizuku.manager.utils.ShizukuSystemApis
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.UpdateChecker
import rikka.lifecycle.Resource
import rikka.shizuku.Shizuku

class HomeViewModel : ViewModel() {

    private val _serviceStatus = MutableLiveData<Resource<ServiceStatus>>()
    val serviceStatus = _serviceStatus as LiveData<Resource<ServiceStatus>>

    private val _update = MutableLiveData<UpdateChecker.Release?>()

    /** A newer release of this fork, once one is found. */
    val update = _update as LiveData<UpdateChecker.Release?>

    init {
        // Off the main thread, before the home screen asks for it.
        viewModelScope.launch(Dispatchers.IO) { EnvironmentUtils.isRooted() }
    }

    /** What a check asked for by the user found, for the screen showing then to say once. */
    class CheckResult(private val outcome: UpdateChecker.Outcome) {
        private val taken = AtomicBoolean()

        /** The outcome, the first time only: a screen made again does not say it twice. */
        fun take(): UpdateChecker.Outcome? = if (taken.compareAndSet(false, true)) outcome else null
    }

    private val _updateCheckResult = MutableLiveData<CheckResult>()

    /**
     * The result of [checkForUpdateNow]. Observed by the screen: a callback passed in kept the
     * screen it came from, closed or turned since, until GitHub answered.
     */
    val updateCheckResult = _updateCheckResult as LiveData<CheckResult>

    private var updateCheck: Job? = null

    /**
     * Asks GitHub now, as the user asked, and shows the update card if there is a newer release.
     * Taps while a check is under way are that check: each one queued another request.
     */
    fun checkForUpdateNow() {
        if (updateCheck?.isActive == true) return
        updateCheck = viewModelScope.launch {
            val outcome = UpdateChecker.checkNow()
            if (outcome !is UpdateChecker.Outcome.Failed) {
                val release = (outcome as? UpdateChecker.Outcome.Newer)?.release
                if (release != _update.value) _update.value = release
            }
            _updateCheckResult.value = CheckResult(outcome)
        }
    }

    /** Looks for a newer release: GitHub is asked once a day at most, see [UpdateChecker]. */
    fun checkForUpdate() {
        viewModelScope.launch {
            val release = UpdateChecker.newerRelease()
            if (release != _update.value) _update.value = release
        }
    }

    private fun load(): ServiceStatus {
        if (!Shizuku.pingBinder()) {
            return ServiceStatus()
        }

        val uid = Shizuku.getUid()
        val apiVersion = Shizuku.getVersion()
        val patchVersion = Shizuku.getServerPatchVersion().let { if (it < 0) 0 else it }
        val seContext = if (apiVersion >= 6) {
            try {
                Shizuku.getSELinuxContext()
            } catch (tr: Throwable) {
                LOGGER.w(tr, "getSELinuxContext")
                null
            }
        } else null
        val permissionTest =
            Shizuku.checkRemotePermission("android.permission.GRANT_RUNTIME_PERMISSIONS") == PackageManager.PERMISSION_GRANTED

        // Before a526d6bb, server will not exit on uninstall, manager installed later will get not permission
        // Run a random remote transaction here, report no permission as not running
        ShizukuSystemApis.checkPermission(Manifest.permission.API_V23, BuildConfig.APPLICATION_ID, 0)
        val verification = StartToken.verify(application)
        if (verification == StartToken.Verification.MISMATCH) {
            LOGGER.w("The running server did not answer with the token of the start made from here")
        }
        return ServiceStatus(uid, apiVersion, patchVersion, seContext, permissionTest, verification)
    }

    private var statusRead: Job? = null

    /**
     * Reads the status again. Only the read asked for last is shown: an older one, held up by a
     * server that is going away, could come after it and say that nothing runs.
     */
    fun reload() {
        statusRead?.cancel()
        // Not begun at once: asked for again right after, for the binder and for the screen, the
        // status is read once.
        statusRead = viewModelScope.launch(Dispatchers.Main) {
            _serviceStatus.value = try {
                Resource.success(withContext(Dispatchers.IO) { load() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Resource.error(e, ServiceStatus())
            }
        }
    }
}
