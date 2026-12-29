// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst
import org.junit.Assert.*
import org.junit.Test

class ResumeQueueTest {
    @Test fun acknowledgedPrefixCannotBeEnqueuedAgain(){
        assertEquals(setOf("b","c"),remainingResumeIds(listOf("a","b","c"),1))
        assertEquals(setOf("c"),remainingResumeIds(listOf("a","b","c"),2))
        assertTrue(remainingResumeIds(listOf("a","b","c"),3).isEmpty())
    }
    @Test fun watchRouteGenerationAndCatalogueAreAllBound(){
        val scope=ResumeScope(2,"watch",true,9)
        assertEquals(scope,scope.copy())
        assertNotEquals(scope,scope.copy(generation=3))
        assertNotEquals(scope,scope.copy(watchId="other"))
        assertNotEquals(scope,scope.copy(wireless=false))
        assertNotEquals(scope,scope.copy(revision=10))
    }
    @Test fun pausedBuildCannotBeResumedUnderDifferentMode() {
        val ordinary = ResumeScope(2, "watch", true, 9, BuildMode())
        val smooth = ordinary.copy(mode = BuildMode(smoothMotion = true))
        val economy = ordinary.copy(mode = BuildMode(economyBuild = true))
        val bothSaved = economy.copy(mode = BuildMode(smoothMotion = true, economyBuild = true))
        assertNotEquals(ordinary, economy)
        assertNotEquals(smooth, bothSaved)
        assertNotEquals(economy, bothSaved)
        assertEquals(economy, economy.copy())
        assertTrue(smooth.mode.effectiveSmoothMotion)
        assertFalse(economy.mode.effectiveSmoothMotion)
        assertFalse(bothSaved.mode.effectiveSmoothMotion)
        assertTrue(bothSaved.mode.copy(economyBuild = false).effectiveSmoothMotion)
    }

    @Test fun cachedBytesMustRemainExactlyBoundAndSizeLimited(){
        val sha="a".repeat(64)
        assertTrue(resumeFileMatches(42,sha,sha))
        assertFalse(resumeFileMatches(0,sha,sha))
        assertFalse(resumeFileMatches((64L shl 20)+1,sha,sha))
        assertFalse(resumeFileMatches(42,sha,"b".repeat(64)))
        assertFalse(resumeFileMatches(42,"bad","bad"))
    }

    @Test fun noDispatchCanResumeWithoutSendingAgainFirst(){
        assertEquals(ResumeDecision.SEND,resumeDecision(false,false,"new",null))
    }
    @Test fun lostAdbAckUsesExactBytes(){
        assertEquals(ResumeDecision.CONFIRMED,resumeDecision(true,true,"new","new","old"))
        assertEquals(ResumeDecision.SEND,resumeDecision(true,true,"new","old","old"))
        assertEquals(ResumeDecision.SEND,resumeDecision(true,true,"new",null,null))
        assertEquals(ResumeDecision.MANUAL,resumeDecision(true,true,"new","other","old"))
    }
    @Test fun pushCannotInferCustomizedBytesFromVersionOrPackage(){
        assertEquals(ResumeDecision.MANUAL,resumeDecision(true,false,"new","new"))
        assertEquals(ResumeDecision.MANUAL,resumeDecision(true,false,"new",null))
    }
}
