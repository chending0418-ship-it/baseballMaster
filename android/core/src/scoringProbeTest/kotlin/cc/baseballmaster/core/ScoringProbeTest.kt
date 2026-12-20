package cc.baseballmaster.core

import java.io.File
import org.junit.Test

class ScoringProbeTest {
    @Test fun nativeAndSharedAgree() {
        val input = File(requireNotNull(System.getProperty("scoringProbe.fixture"))).readText()
        ScoringProbeChecks.run(input) { println(it) }
    }
}
