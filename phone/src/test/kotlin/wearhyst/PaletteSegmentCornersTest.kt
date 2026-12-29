// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class PaletteSegmentCornersTest {
    @Test fun singletonKeepsBothOuterCorners() {
        assertEquals(PaletteSegmentCorners(22.dp,22.dp),paletteSegmentCorners(0,1))
    }

    @Test fun groupKeepsOnlyExposedCornersRoundAcrossSizes() {
        for(count in 2..16) {
            for(index in 0 until count) {
                val corners=paletteSegmentCorners(index,count)
                assertEquals(if(index==0)22.dp else 4.dp,corners.top)
                assertEquals(if(index==count-1)22.dp else 4.dp,corners.bottom)
                if(index+1<count)assertEquals(corners.bottom,paletteSegmentCorners(index+1,count).top)
            }
        }
    }

    @Test fun removalRestoresOnlyNewlyExposedEdges() {
        assertEquals(PaletteSegmentCorners(4.dp,22.dp),paletteSegmentCorners(2,3))
        assertEquals(PaletteSegmentCorners(4.dp,22.dp),paletteSegmentCorners(1,2))
        assertEquals(PaletteSegmentCorners(22.dp,22.dp),paletteSegmentCorners(0,1))
    }

    @Test(expected=IllegalArgumentException::class)
    fun rejectsNonexistentRow() {
        paletteSegmentCorners(2,2)
    }
}
