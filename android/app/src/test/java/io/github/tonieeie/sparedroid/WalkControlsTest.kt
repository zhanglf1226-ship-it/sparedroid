package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class WalkControlsTest {
    @Test fun splitCardNeedsACommonCellAndAlignment() {
        assertTrue(splitPhoto(true,true,true,false,0,10))
        assertFalse(splitPhoto(false,true,true,false,0,10))
        assertFalse(splitPhoto(true,false,true,false,0,10))
        assertFalse(splitPhoto(true,true,false,false,0,10))
        assertFalse(splitPhoto(true,true,true,true,0,10))
        assertFalse(splitPhoto(true,true,true,false,220,10))
        assertFalse(splitPhoto(true,true,true,false,0,-45))
        assertFalse(splitPhoto(true,true,true,false,0,180))
    }
    @Test fun stableComposerAlternatives() {
        assertTrue(WalkControls.composer(1,0,0,0))
        assertTrue(WalkControls.composer(0,1,1,1))
        for (mask in 0..6)
            assertFalse(WalkControls.composer(0,mask and 1,(mask shr 1) and 1,mask shr 2))
        assertFalse(WalkControls.composer(2,1,1,1))
        assertFalse(WalkControls.composer(0,1,2,1))
    }

    @Test fun cardRequiresSingleContactContextAndNoAction() {
        assertTrue(WalkControls.singleCard(true,true,0,0,1,1,1,0))
        assertTrue(WalkControls.singleCard(true,true,0,1,1,1,1,0))
        assertFalse(WalkControls.singleCard(false,true,0,1,1,1,1,0))
        assertFalse(WalkControls.singleCard(true,false,0,1,1,1,1,0))
        assertFalse(WalkControls.singleCard(true,true,1,1,1,1,1,0))
        assertFalse(WalkControls.singleCard(true,true,0,2,1,1,1,0))
        assertFalse(WalkControls.singleCard(true,true,0,0,2,1,1,0))
        assertFalse(WalkControls.singleCard(true,true,0,0,1,0,1,0))
        assertFalse(WalkControls.singleCard(true,true,0,0,1,1,0,0))
        assertFalse(WalkControls.singleCard(true,true,0,0,1,1,1,1))
    }
}
