package moe.shizuku.manager.sd

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.app.Application
import android.content.pm.PackageManager
import android.provider.Settings
import android.text.format.Formatter
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.Shizuku

enum class Step { WAITING, MOVING, DONE, FAILED }
data class MoveItem(val pkg: String, val label: String, val step: Step = Step.WAITING, val error: String? = null, val percent: Int = 0)
data class Batch(val toCard: Boolean, val items: List<MoveItem>) {
    val finished get() = items.none { it.step == Step.WAITING || it.step == Step.MOVING }
    val done get() = items.count { it.step == Step.DONE }
    val failed get() = items.count { it.step == Step.FAILED }

    /** 0..1 across the whole queue, counting the app being moved by its own percentage. */
    val progress get() = items.sumOf {
        when (it.step) { Step.WAITING -> 0; Step.MOVING -> it.percent; else -> 100 }
    } / (100f * items.size)
}

data class UiState(
    val snapshot: Snapshot? = null,
    val running: Boolean = false,
    val root: Boolean = false,
    val canSwitchForce: Boolean = false,
    val selected: Set<String> = emptySet(),
    val batch: Batch? = null,
    val message: String? = null,
) {
    /** The service is up and the phone accepts this card, so moves can run from here. */
    val canMove get() = running && snapshot?.cardAccepted == true
}

class SdViewModel(private val app: Application) : AndroidViewModel(app) {
    private val device = Device(app)
    private var refreshJob: Job? = null
    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    private val listener: (ShizukuStateMachine.State) -> Unit = { refresh() }

    init {
        ShizukuStateMachine.addListener(listener)
        // The queue outlives this screen; pick it up again if one is running
        viewModelScope.launch {
            liveBatch.collect { b ->
                val justFinished = b?.finished == true && _state.value.batch?.finished == false
                _state.update { it.copy(batch = b) }
                if (justFinished) refresh()
            }
        }
    }

    override fun onCleared() = ShizukuStateMachine.removeListener(listener)

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch { load() }
    }

    private suspend fun load() = withContext(Dispatchers.IO) {
        val running = Shizuku.pingBinder()
        val snap = device.snapshot(running)
        val movable = snap.apps.filter { it.verdict == Verdict.READY || it.verdict == Verdict.ON_SD }.mapTo(HashSet()) { it.pkg }
        _state.update {
            it.copy(
                snapshot = snap, running = running,
                root = running && runCatching { Shizuku.getUid() == 0 }.getOrDefault(false),
                canSwitchForce = app.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED,
                selected = it.selected intersect movable,
            )
        }
    }

    fun setForceAllow(on: Boolean) {
        viewModelScope.launch {
            runCatching { Settings.Global.putInt(app.contentResolver, Device.FORCE_ALLOW, if (on) 1 else 0) }
                .onFailure { say("Couldn't change the setting: ${it.message}") }
            load()
        }
    }

    fun toggle(pkg: String) = _state.update {
        it.copy(selected = if (pkg in it.selected) it.selected - pkg else it.selected + pkg)
    }

    fun select(packages: Collection<String>) = _state.update { it.copy(selected = packages.toSet()) }

    fun move(toCard: Boolean) {
        val s = _state.value
        if (!s.canMove || liveBatch.value?.finished == false) return
        val from = if (toCard) Verdict.READY else Verdict.ON_SD
        val picked = s.snapshot!!.apps.filter { it.pkg in s.selected && it.verdict == from }
        if (picked.isEmpty()) return
        liveBatch.value = Batch(toCard, picked.map { a -> MoveItem(a.pkg, a.label) })
        _state.update { it.copy(selected = emptySet()) }
        moveScope.launch {
            for (a in picked) {
                mark(a.pkg, Step.MOVING)
                val error = spaceError(a, toCard) ?: moveOne(a.pkg, toCard)
                mark(a.pkg, if (error == null) Step.DONE else Step.FAILED, error)
            }
        }
    }

    private suspend fun moveOne(pkg: String, toCard: Boolean): String? = try {
        device.platform.Session().move(pkg, toCard) { percent -> update(pkg) { it.copy(percent = percent) } }
            // Don't take the status code's word for it: check where the app actually is
            ?: if (device.isOnCard(pkg) == toCard) null else "The phone reported success but the app didn't move"
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        if (!Shizuku.pingBinder()) "The Tribrid service stopped" else e.message ?: e.javaClass.simpleName
    }

    /** The phone reports a full card only as a generic error, so catch the obvious case first. */
    private fun spaceError(a: AppEntry, toCard: Boolean): String? {
        val free = (if (toCard) device.space(device.card()?.path) else device.phoneSpace())?.free ?: return null
        if (a.apkBytes <= free) return null
        return "Needs at least ${Formatter.formatShortFileSize(app, a.apkBytes)}, only ${Formatter.formatShortFileSize(app, free)} free"
    }

    private fun mark(pkg: String, step: Step, error: String? = null) =
        update(pkg) { it.copy(step = step, error = error) }

    private fun update(pkg: String, change: (MoveItem) -> MoveItem) {
        liveBatch.update { b -> b?.copy(items = b.items.map { if (it.pkg == pkg) change(it) else it }) }
        liveBatch.value?.let { MoveNotification.show(app, it) }
    }

    fun diagnostics(onReady: (String) -> Unit) {
        viewModelScope.launch {
            onReady(withContext(Dispatchers.IO) { device.diagnostics(Shizuku.pingBinder()) })
        }
    }

    fun dismissBatch() {
        if (liveBatch.value?.finished != true) return
        MoveNotification.cancel(app)
        liveBatch.value = null
    }
    fun say(text: String) = _state.update { it.copy(message = text) }
    fun messageShown() = _state.update { it.copy(message = null) }

    companion object {
        // A batch must not be abandoned halfway when the screen goes away
        private val moveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val liveBatch = MutableStateFlow<Batch?>(null)
    }
}
