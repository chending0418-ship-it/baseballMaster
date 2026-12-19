package cc.baseballmaster.scorekeeper

import android.net.TrafficStats
import android.os.Debug
import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cc.baseballmaster.core.ScoringProbeChecks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScoringProbeDeviceTest {
    @Test fun nativeAndSharedAgreeOffline() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val database = context.getDatabasePath("baseballmaster.db")
        assertFalse("Run only on an empty test emulator", database.exists())
        val data = instrumentation.context.assets.open("pilot.json").bufferedReader().use { it.readText() }
        val before = Debug.getPss()
        val tx = TrafficStats.getUidTxBytes(Process.myUid())
        ScoringProbeChecks.run(data) { Log.i("BMScoringProbe", it) }
        val afterTx = TrafficStats.getUidTxBytes(Process.myUid())
        assertFalse("Probe must not create a Room database", database.exists())
        if (tx >= 0) assertEquals("Unexpected network writes from app UID", tx, afterTx)
        Log.i("BMScoringProbe", "pss_kb_before=$before pss_kb_after=${Debug.getPss()} " +
            "room_db=false uid_tx_before=$tx uid_tx_after=$afterTx")
    }
}
