package cc.baseballmaster.scorekeeper

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cc.baseballmaster.core.*
import kotlinx.coroutines.*

internal enum class PitchPanel { PLAY, FOURTH, RESULTS, THIRD, TIMING }

internal data class DeskUi(
    val lesson: PitchLesson = PitchLesson.loaded,
    val desk: PitchDesk? = null,
    val panel: PitchPanel = PitchPanel.PLAY,
    val editing: Boolean = false,
    val proposed: PitchDesk? = null,
    val choices: Map<String, DeskFrame> = emptyMap(),
    val notice: String? = null,
    val error: String? = null,
    val busy: Boolean = false,
) {
    // The scoreboard always uses desk.frame. Only legal action choices use the pre-pitch frame.
    val inputFrame get() = if (editing) requireNotNull(desk?.previous) else requireNotNull(desk?.frame)
    val deciding get() = editing || panel != PitchPanel.PLAY
}

internal val pitchLabels = linkedMapOf(
    "ball" to "坏球", "calledStrike" to "好球 · 未挥棒", "swingingStrike" to "好球 · 挥空", "foul" to "界外球",
    "hitByPitch" to "触身球", "single" to "一垒安打", "double" to "二垒安打", "triple" to "三垒安打",
    "homeRun" to "本垒打", "groundOut" to "滚地出局", "flyOut" to "飞球出局",
    "fourthBallWP" to "暴投", "fourthBallPB" to "捕逸", "timingTag" to "触杀出局",
    "timingForce" to "封杀出局", "confirm" to "确认局面", "reopen" to "重新开启比赛",
)

internal val PitchDesk.lastLabel: String get() {
    val action = steps.lastOrNull()?.action ?: return ""
    return when {
        action == "ball" && previous?.balls == 3 -> "普通保送"
        action == "confirm" -> when (previous?.pending) {
            "finish" -> "确认终场"
            "extra" -> "进入延长赛"
            else -> "结束半局"
        }
        else -> pitchLabels[action].orEmpty()
    }
}

/** No repository or network client. The current rehearsal survives rotation, never a process restart. */
internal class PitchDeskModel : ViewModel() {
    var ui by mutableStateOf(DeskUi())
        private set
    private val desks = mutableMapOf<PitchLesson, PitchDesk>()

    init { changeLesson(PitchLesson.loaded) }

    fun changeLesson(lesson: PitchLesson, reset: Boolean = false) {
        run(DeskUi(lesson = lesson)) {
            val next = if (reset) PitchDesk.start(lesson) else desks[lesson] ?: PitchDesk.start(lesson)
            DeskUi(lesson, next)
        }
    }

    private fun run(base: DeskUi, action: () -> DeskUi) {
        if (ui.busy) return
        ui = base.copy(error = null, busy = true)
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.Default) { action() }
                result.desk?.let { desks[it.lesson] = it }
                ui = result
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                ui = base.copy(busy = false, error = if (error is IllegalArgumentException)
                    error.message ?: "请核对垒况后重试。" else "本次记录未生效，请重试。")
            }
        }
    }

    fun cancel() {
        if (!ui.busy) ui = DeskUi(ui.lesson, ui.desk)
    }

    fun panel(panel: PitchPanel) {
        if (ui.busy) return
        ui = ui.copy(panel = panel, notice = null, error = null)
    }

    fun correct() {
        val active = ui.desk ?: return
        if (!active.canCorrect || ui.busy) return
        val action = active.steps.last().action
        ui = ui.copy(editing = true, notice = null, error = null)
        when {
            action in listOf("timingTag", "timingForce") -> panel(PitchPanel.THIRD)
            action in listOf("ball","fourthBallWP","fourthBallPB") && ui.inputFrame.fourthBall -> fourthBall()
            else -> panel(PitchPanel.PLAY)
        }
    }

    private fun fourthBall() {
        val current = ui
        val active = current.desk ?: return
        // Rehearse each legal alternative from precisely the same pre-pitch state.
        run(current) {
            val previews = linkedMapOf<String, DeskFrame>()
            for (action in listOf("ball", "fourthBallWP", "fourthBallPB")) {
                if (current.editing && action == active.steps.last().action) previews[action] = active.frame
                else try {
                    previews[action] = active.record(action, correct = current.editing).frame
                } catch (_: IllegalArgumentException) {
                    // An unsupported optional fate must not prevent a legal ordinary walk.
                }
            }
            require("ball" in previews) { "暂时无法确认第四坏球，请核对当前打席。" }
            current.copy(panel = PitchPanel.FOURTH, choices = previews, error = null)
        }
    }

    fun pitch(action: String) {
        if (action == "ball" && ui.inputFrame.fourthBall) fourthBall() else submit(action)
    }

    fun submit(action: String, before: List<Int>? = null) {
        val current = ui
        val active = current.desk ?: return
        run(current) {
            val updated = active.record(action, before, current.editing)
            if (current.editing) current.copy(proposed = updated, error = null)
            else DeskUi(current.lesson, updated)
        }
    }

    fun reconsider() {
        if (!ui.busy) ui = ui.copy(proposed = null)
    }

    fun confirmCorrection() {
        val next = ui.proposed ?: return
        if (ui.busy || !ui.editing) return
        desks[ui.lesson] = next
        ui = DeskUi(ui.lesson, next)
    }

    fun undo() {
        val current = ui
        val active = current.desk ?: return
        run(current) {
            val restored = active.undo()
            val label = if (active.corrected) "已撤销改判，恢复${restored.lastLabel}" else "已撤回${active.lastLabel}"
            DeskUi(current.lesson, restored, notice = label)
        }
    }

    fun redo() {
        val current = ui
        val active = current.desk ?: return
        run(current) {
            val restored = active.redo()
            DeskUi(current.lesson, restored, notice = "已重做${restored.lastLabel}")
        }
    }
}
