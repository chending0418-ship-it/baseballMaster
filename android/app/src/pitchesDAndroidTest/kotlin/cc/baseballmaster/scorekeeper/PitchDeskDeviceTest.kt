package cc.baseballmaster.scorekeeper

import android.Manifest
import android.content.pm.PackageManager
import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ActivityTestRule
import androidx.test.uiautomator.*
import cc.baseballmaster.core.*
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PitchDeskDeviceTest {
    @get:Rule val activity = ActivityTestRule(PitchDeskActivity::class.java, false, false)
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val device = UiDevice.getInstance(inst)
    private lateinit var model: PitchDeskModel
    private val cases by lazy {
        inst.context.assets.open("cases.json").bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonArray.map(JsonElement::jsonObject)
        }
    }

    private fun verifyContract() {
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val name = case.getValue("name").jsonPrimitive.content
            val expected = case.getValue("expected").jsonObject
            val result = PitchReplay.evaluate(case.getValue("request").jsonObject)
            val actual = JsonObject(expected.keys.associateWith(result::getValue))
            assertEquals(name, expected, actual)
            Log.i("BMPitch", "BM_PITCH $name $actual")
        }
    }

    private fun shot(name: String) {
        inst.waitForIdleSync()
        device.waitForIdle(400)
        Thread.sleep(350)
        check(device.takeScreenshot(File(context.cacheDir, "android-$name.png")))
        device.dumpWindowHierarchy(File(context.cacheDir, "android-$name.xml"))
    }

    private fun node(tag: String) = device.wait(Until.findObject(By.res(tag)), 4500)
        ?: NativeUi.find(device, By.res(tag))

    private fun tap(tag: String) {
        UiTreeCache.refresh()
        val button = node(tag)
        assertTrue("Control disabled: $tag", button.isEnabled)
        button.click()
        device.waitForIdle(350)
        UiTreeCache.refresh()
    }

    private fun text(value: String) = assertTrue("Visible: $value", device.wait(Until.hasObject(By.text(value)), 6000))

    private fun waitFor(test: (DeskUi) -> Boolean): DeskUi {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            val ui = model.ui
            if (!ui.busy && ui.error != null) error(ui.error!!)
            if (!ui.busy && ui.desk != null && test(ui)) return ui
            Thread.sleep(50)
        }
        error("Unexpected desk state: ${model.ui.lesson} ${model.ui.panel} ${model.ui.desk?.frame}")
    }

    private fun expect(name: String) {
        val item = cases.single { it.getValue("name").jsonPrimitive.content == name }
        val expected = item.getValue("expected").jsonObject
        waitFor { ui ->
            val actual = Json.encodeToJsonElement(ui.desk!!.frame).jsonObject
            !ui.deciding && expected.all { (key, value) -> actual[key] == value }
        }
    }

    private fun switch(lesson: PitchLesson) {
        tap("desk-menu")
        requireNotNull(device.wait(Until.findObject(By.text(lesson.title)), 5000)).click()
        waitFor { it.lesson == lesson }
    }

    @Test fun plateAppearanceCorrectionTimingAndWalkoff() {
        check(InstrumentationRegistry.getArguments().getString("isolatedPitchAvd") == "yes")
        check(context.packageName == "cc.baseballmaster.scorekeeper.preview.pitchesd")
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.HARDWARE.startsWith("ranchu"))
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.INTERNET))
        val db = context.getDatabasePath("baseballmaster.db")
        assertFalse(db.exists())
        val sent = TrafficStats.getUidTxBytes(Process.myUid())
        verifyContract()
        try {
            activity.launchActivity(null)
            inst.runOnMainSync { model = ViewModelProvider(activity.activity)[PitchDeskModel::class.java] }
            expect("loaded")
            text("满垒")
            text("3 坏球")
            text("1 : 2")
            shot("ready")

            tap("desk-pitch-ball")
            text("第四坏球")
            text("普通保送")
            text("暴投")
            text("捕逸")
            shot("decision")
            tap("desk-cancel")
            expect("loaded")
            check(!model.ui.desk!!.canUndo)

            tap("desk-pitch-ball")
            tap("desk-choice-fourthBallWP")
            expect("wild")
            text("3 : 2")
            text("本段已记 1 球")
            shot("wild")
            val original = model.ui.desk!!.steps.single()

            tap("desk-correct")
            text("改判第四坏球")
            text("3 : 2")
            text("本段已记 1 球")
            tap("desk-choice-ball")
            text("将暴投改为普通保送？")
            text("当前比分")
            text("3 : 2")
            text("2 : 2")
            text("改判后 · 满垒 · 仍记 1 球")
            assertEquals(original, model.ui.desk!!.steps.single())
            tap("desk-cancel")
            expect("wild")
            assertEquals(original, model.ui.desk!!.steps.single())
            tap("desk-correct")
            tap("desk-choice-ball")
            tap("desk-reconsider")
            text("改判第四坏球")
            tap("desk-choice-ball")
            text("确认改判")
            shot("review")
            tap("desk-confirm-correction")
            expect("corrected")
            text("2 : 2")
            text("已改判 · 普通保送")
            assertEquals(original.copy(action = "ball"), model.ui.desk!!.steps.single())
            shot("corrected")

            tap("desk-undo")
            expect("wild")
            text("已撤销改判，恢复暴投")
            shot("undo")
            tap("desk-redo")
            expect("corrected")
            tap("desk-pitch-calledStrike")
            expect("next")
            text("本段已记 2 球")
            text("1 好球")
            shot("next")
            tap("desk-undo")
            expect("corrected")
            tap("desk-correct")
            tap("desk-choice-fourthBallPB")
            tap("desk-confirm-correction")
            expect("passed")
            text("3 : 2")

            switch(PitchLesson.timing)
            tap("desk-third")
            tap("desk-tag")
            assertFalse(node("desk-timing-apply").isEnabled)
            tap("desk-after-3")
            tap("desk-before-2")
            node("desk-invalid-order")
            assertFalse(node("desk-timing-apply").isEnabled)
            tap("desk-before-3")
            tap("desk-after-2")
            text("确认计入 1 分并换边")
            shot("timing")
            tap("desk-timing-apply")
            expect("timing")
            text("5 局下")
            text("3 : 2")
            shot("timing-result")
            tap("desk-undo")
            tap("desk-third")
            tap("desk-force")
            expect("force")
            text("2 : 2")
            text("5 局下")

            switch(PitchLesson.walkoff)
            tap("desk-pitch-single")
            expect("walkoff")
            text("3 : 4")
            text("确认终场")
            shot("walkoff")
            tap("desk-confirm")
            expect("final")
            text("海鹰获胜")
            text("重新开启比赛")
            shot("final")
            tap("desk-reopen")
            expect("reopen")
            text("记录下一球")
            shot("reopened")
            tap("desk-pitch-ball")
            expect("resumed")
            text("1 坏球")
            switch(PitchLesson.loaded)
            expect("passed")

            assertFalse(db.exists())
            val after = TrafficStats.getUidTxBytes(Process.myUid())
            if (sent != TrafficStats.UNSUPPORTED.toLong()) assertEquals(sent, after)
            Log.i("BMPitch","BM_DESK cases=${cases.size} cancel=clean correction=sameID undo=wild redo=ordinary next=calledStrike " +
                "timing=one force=zero overtaking=blocked walkoff=3-4 reopened=true resumed=true switched=retained " +
                "internet=denied bytesBefore=$sent bytesAfter=$after database=absent")
        } catch (failure: Throwable) {
            shot("failure")
            throw failure
        }
    }
}
