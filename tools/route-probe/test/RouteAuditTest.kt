package io.github.tonieeie.sparedroid.routeprobe

import org.junit.Assert.*
import org.junit.Test

class RouteAuditTest {
    private val c = Counts()
    private val audit = RouteAudit(c)
    private fun post(event: String = "secret-event", scope: String = "secret-uid",
                     group: Any? = false, self: String? = "secret-self", peer: String? = "secret-peer",
                     shortcut: String? = "secret-route", ranked: String? = shortcut,
                     conversation: Boolean = true, actions: Int = 1, inputs: Int = 1,
                     creator: Boolean = true, semantic: Boolean = true, immutable: Boolean = false,
                     auth: Boolean = false, button: String? = "secret-button") =
        audit.observe(event,scope,group,self,peer,shortcut,ranked,conversation,actions,inputs,
            creator,semantic,immutable,auth,button)

    @Test fun separatedFieldsCannotFormJointObservation() {
        post(peer=null)
        post(event="e2",shortcut="r2",actions=0,button=null)
        assertEquals(1,c.count("text_shape"))
        assertEquals(1,c.count("joint_fields"))
        assertEquals(0,c.count("joint_fresh"))
    }
    @Test fun malformedInputs() {
        post(actions=0); post(actions=2); post(inputs=2); post(inputs=0)
        post(creator=false); post(semantic=false); post(immutable=true)
        post(auth=true); post(button=null)
        assertEquals(0,c.count("text_shape"))
        assertEquals(0,c.count("joint_fresh"))
    }
    @Test fun unknownIsNotPrivate() {
        for (g in listOf(null,0,true,"false")) post(group=g)
        post(self=null); post(peer=null); post(self="secret-peer")
        post(shortcut=null); post(ranked=null); post(ranked="other"); post(conversation=false)
        assertEquals(11,c.count("missing_or_inconsistent_fields"))
        assertEquals(0,c.count("joint_fields"))
    }
    @Test fun updateRemovalAndKeyReuse() {
        post(); post(button="changed"); audit.removed("secret-event")
        audit.removed("secret-event"); post(button="changed")
        assertEquals(1,c.count("action_changed"))
        assertEquals(1,c.count("observed_removal"))
        assertEquals(1,c.count("key_reappeared"))
        assertEquals(1,c.count("joint_fresh"))
        assertEquals(0,c.count("repeat_across_keys"))
    }
    @Test fun suspiciousReuseIsSticky() {
        post(); post(event="e2",peer="peer2",shortcut="route2"); post(event="e3")
        assertEquals(2,c.count("action_bucket_collision"))
        assertEquals(1,c.count("joint_fresh"))
    }
    @Test fun groupTransition() {
        post(); post(group=true); post(event="e2",button="new")
        assertEquals(1,c.count("joint_fresh"))
        assertEquals(2,c.count("shortcut_scope_collision"))
    }
    @Test fun crossAccountAndRouteSwitch() {
        post(); post(event="e2",self="other",button="new")
        post(event="e3",shortcut="other",button="another")
        assertEquals(1,c.count("shortcut_scope_collision"))
        assertEquals(1,c.count("peer_scope_collision"))
        assertEquals(1,c.count("joint_fresh"))
    }
    @Test fun repeatNeedsDistinctKeysAndSameScope() {
        post(); post(); post(event="e2",button="new")
        post(event="e3",scope="other",button="another")
        assertEquals(3,c.count("joint_fresh"))
        assertEquals(1,c.count("repeat_across_keys"))
        assertFalse(c.summary().contains("secret"))
    }
}
