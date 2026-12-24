package io.github.tonieeie.sparedroid.routeprobe

import org.junit.Assert.*
import org.junit.Test

class CountsTest {
    private val c=Counts()
    private fun event(key:String="secret-event", group:Any?=false, owner:String?="secret-a",
                      peer:String?="secret-b",route:String="secret-c", ranked:String?=route,
                      creator:Boolean=true, replies:Int=1) =
        c.record(key,group,creator,owner,peer,route,ranked,null,null,replies,false,false)
    @Test fun unknown() {
        for (g in listOf(null,0,"false",true)) event(group=g)
        assertEquals(3,c.count("unknown"))
        assertEquals(0,c.count("shortcut_complete"))
    }
    @Test fun missingProof() {
        event(owner=null);event(peer=null);event(peer="secret-a");event(creator=false)
        event(ranked="different")
        assertEquals(0,c.count("shortcut_complete"))
        assertEquals(1,c.count("shortcut_conflict"))
    }
    @Test fun updateDoesNotAddFreshCandidate() {
        event();event();event("second",replies=2)
        assertEquals(1,c.count("shortcut_reply_candidate"))
        assertEquals(1,c.count("update"))
        assertEquals(1,c.count("ambiguous_reply"))
    }
    @Test fun conflictSurvivesReturn() {
        event();event(peer="other");event()
        assertEquals(2,c.count("shortcut_route_conflict"))
        event(route="other")
        assertEquals(1,c.count("shortcut_pair_conflict"))
        assertFalse(c.summary().contains("secret"))
    }
    @Test fun separateNamespaces() {
        c.record("a",false,true,"u","p",null,null,"ch","loc",0,true,true)
        assertEquals(1,c.count("channel_complete"))
        assertEquals(1,c.count("locus_complete"))
        assertEquals(0,c.count("shortcut_complete"))
        assertEquals(0,c.count("channel_reply_candidate"))
    }
}
