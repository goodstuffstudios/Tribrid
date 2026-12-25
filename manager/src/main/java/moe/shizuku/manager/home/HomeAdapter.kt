package moe.shizuku.manager.home

import android.os.Build
import kotlinx.coroutines.CoroutineScope
import moe.shizuku.manager.R
import moe.shizuku.manager.authorization.EarlierApp
import moe.shizuku.manager.backup.BackupActivity
import moe.shizuku.manager.boost.BoostActivity
import moe.shizuku.manager.freeze.FreezeActivity
import moe.shizuku.manager.patch.PatchActivity
import moe.shizuku.manager.remove.RemoveActivity
import moe.shizuku.manager.running.RunningActivity
import moe.shizuku.manager.cache.CacheActivity
import moe.shizuku.manager.files.FilesActivity
import moe.shizuku.manager.space.SpaceActivity
import moe.shizuku.manager.devhide.DevHideActivity
import moe.shizuku.manager.management.AppsViewModel
import moe.shizuku.manager.reliability.ReliabilityActivity
import moe.shizuku.manager.sd.SdActivity
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.recyclerview.IdBasedRecyclerViewAdapter
import rikka.recyclerview.IndexCreatorPool
import rikka.shizuku.Shizuku

class HomeAdapter(private val homeModel: HomeViewModel, private val appsModel: AppsViewModel, private val scope: CoroutineScope) :
    IdBasedRecyclerViewAdapter(ArrayList()) {

    var earlier: List<EarlierApp> = emptyList()
    var onReviewEarlier: () -> Unit = {}

    init {
        updateData()
        setHasStableIds(true)
    }

    companion object {

        private const val ID_STATUS = 0L
        private const val ID_APPS = 1L
        private const val ID_TERMINAL = 2L
        private const val ID_START_ROOT = 3L
        private const val ID_START_WADB = 4L
        private const val ID_START_ADB = 5L
        private const val ID_LEARN_MORE = 6L
        private const val ID_ADB_PERMISSION_LIMITED = 7L
        private const val ID_AUTOMATION = 8L
        private const val ID_STEALTH = 9L
        private const val ID_SD = 10L
        private const val ID_RELIABILITY = 11L
        private const val ID_EARLIER = 12L
        private const val ID_CACHE = 13L
        private const val ID_HIDE = 14L
        private const val ID_FILES = 16L
        private const val ID_SPACE = 17L
        private const val ID_BOOST = 15L
        private const val ID_FREEZE = 31L
        private const val ID_PATCH = 32L
        private const val ID_RUNNING = 33L
        private const val ID_BACKUP = 34L
        private const val ID_REMOVE = 35L
        private const val ID_NET = 36L
        private const val ID_FIT = 37L
        private const val ID_FTP = 38L
        private const val ID_TRACES = 39L
    }

    override fun onCreateCreatorPool(): IndexCreatorPool {
        return IndexCreatorPool()
    }

    fun updateData() {
        val status = homeModel.serviceStatus.value?.data ?: return
        val grantedCount = appsModel.grantedCount.value?.data ?: 0
        val adbPermission = status.permission
        val running = status.isRunning
        val isPrimaryUser = UserHandleCompat.myUserId() == 0

        clear()
        addItem(ServerStatusViewHolder.CREATOR, status, ID_STATUS)
        if (running && adbPermission && earlier.isNotEmpty()) {
            val n = earlier.size
            addItem(LinkViewHolder.CREATOR, HomeLink(
                if (n == 1) "Approve 1 app you used before" else "Approve $n apps you used before",
                earlier.joinToString { it.label }, R.drawable.ic_shield_24, onClick = { onReviewEarlier() }), ID_EARLIER)
        }
        addItem(LinkViewHolder.CREATOR, HomeLink("Data and network", "Your package, daily limits, speed and a steady connection",
            R.drawable.ic_net_24, moe.shizuku.manager.net.NetActivity::class.java), ID_NET)
        addItem(LinkViewHolder.CREATOR, HomeLink("Apps on SD card", "See what can move, and move it",
            R.drawable.ic_sd_card_24, SdActivity::class.java), ID_SD)
        addItem(LinkViewHolder.CREATOR, HomeLink("Files", "Phone and every SD card partition",
            R.drawable.ic_folder_24, FilesActivity::class.java), ID_FILES)
        addItem(LinkViewHolder.CREATOR, HomeLink("FTP server", "Reach your folders from a computer, without a cable",
            R.drawable.ic_ftp_24, moe.shizuku.manager.ftp.FtpActivity::class.java), ID_FTP)
        addItem(LinkViewHolder.CREATOR, HomeLink("Back up apps", "The app and its files, to the phone or a card",
            R.drawable.ic_backup_24, BackupActivity::class.java), ID_BACKUP)
        addItem(LinkViewHolder.CREATOR, HomeLink("Space", "Find what fills the phone and card",
            R.drawable.ic_space_24, SpaceActivity::class.java), ID_SPACE)
        addItem(LinkViewHolder.CREATOR, HomeLink("App cache", "Clear it for all apps, now or automatically",
            R.drawable.ic_cache_24, CacheActivity::class.java), ID_CACHE)
        addItem(LinkViewHolder.CREATOR, HomeLink("Running apps", "See and close them, or give one app the whole phone",
            R.drawable.ic_memory_24, RunningActivity::class.java), ID_RUNNING)
        addItem(LinkViewHolder.CREATOR, HomeLink("Freeze apps", "Stop apps completely until you open them",
            R.drawable.ic_freeze_24, FreezeActivity::class.java), ID_FREEZE)
        addItem(LinkViewHolder.CREATOR, HomeLink("Uninstall apps", "Even ones that came with the phone, and put those back",
            R.drawable.ic_remove_24, RemoveActivity::class.java), ID_REMOVE)
        addItem(LinkViewHolder.CREATOR, HomeLink("Apps that are gone", "When an app shows Update instead of Install",
            R.drawable.ic_remove_24, moe.shizuku.manager.traces.TracesActivity::class.java), ID_TRACES)
        addItem(LinkViewHolder.CREATOR, HomeLink("Patch apps", "Screenshots, offline game tools, or your own modules",
            R.drawable.ic_patch_24, PatchActivity::class.java), ID_PATCH)
        addItem(LinkViewHolder.CREATOR, HomeLink("Hide developer mode", "From apps you choose, like banking apps",
            R.drawable.ic_hide_24, DevHideActivity::class.java), ID_HIDE)
        addItem(LinkViewHolder.CREATOR, HomeLink("Game boost", "Smoother play in games you choose, measured",
            R.drawable.ic_boost_24, BoostActivity::class.java), ID_BOOST)
        if (moe.shizuku.manager.fit.Fit.supported) addItem(LinkViewHolder.CREATOR, HomeLink("Room for the buttons", "For apps that slip under back, home and recents",
            R.drawable.ic_fit_24, moe.shizuku.manager.fit.FitActivity::class.java), ID_FIT)
        addItem(LinkViewHolder.CREATOR, HomeLink("Reliability", "Keep the service running and bring it back after a reboot",
            R.drawable.ic_shield_24, ReliabilityActivity::class.java), ID_RELIABILITY)

        if (adbPermission) {
            addItem(ManageAppsViewHolder.CREATOR, status to grantedCount, ID_APPS)
            addItem(TerminalViewHolder.CREATOR, status, ID_TERMINAL)
        }

        if (running && !adbPermission) {
            addItem(AdbPermissionLimitedViewHolder.CREATOR, status, ID_ADB_PERMISSION_LIMITED)
        }

        if (isPrimaryUser) {
            val rootRestart = running && status.uid == 0

            if (EnvironmentUtils.isRooted()) addItem(StartRootViewHolder.CREATOR, rootRestart, ID_START_ROOT)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ||
                EnvironmentUtils.isTelevision() ||
                EnvironmentUtils.getAdbTcpPort() > 0
            ) addItem(StartWirelessAdbViewHolder.creator(scope), null, ID_START_WADB)

            addItem(StartAdbViewHolder.CREATOR, null, ID_START_ADB)
        }
        addItem(AutomationViewHolder.CREATOR, null, ID_AUTOMATION)

        addItem(StealthViewHolder.CREATOR, null, ID_STEALTH)

        addItem(LearnMoreViewHolder.CREATOR, null, ID_LEARN_MORE)
        notifyDataSetChanged()
    }
}
