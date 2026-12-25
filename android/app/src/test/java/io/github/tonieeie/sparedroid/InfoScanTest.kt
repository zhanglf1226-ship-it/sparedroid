package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class InfoScanTest {
    @Test fun onlyOneFreshInspection() {
        val scan = InfoScan()
        assertTrue(scan.retry(true,true,true))
        assertFalse(scan.retry(true,true,true))
        assertFalse(InfoScan().retry(false,true,true))
        assertFalse(InfoScan().retry(true,false,true))
        assertFalse(InfoScan().retry(true,true,false))
    }

    @Test fun distinctFailures() {
        val s = InfoScan()
        assertNull(s.fault(900,42,true,true))
        assertTrue(s.fault(1,0,false,true)!!.startsWith("T1"))
        assertTrue(s.fault(1,0,true,false)!!.startsWith("T2"))
        assertTrue(s.fault(901,0,true,true)!!.startsWith("T3"))
        assertTrue(s.fault(1,43,true,true)!!.startsWith("T4"))
    }
}
