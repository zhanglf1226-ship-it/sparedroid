package io.github.tonieeie.sparedroid

import io.github.tonieeie.sparedroid.OwnerWalk.Page.*
import io.github.tonieeie.sparedroid.OwnerWalk.Action.*
import org.junit.Assert.*
import org.junit.Test

class OwnerWalkTest {
    private val trial = OwnerWalk(0)
    private fun read(t: Long): OwnerIdentity.Observation {
        val reader = OwnerIdentity.Observation.Reader(3)
        reader.sample(3, "Fake_01", t)
        reader.sample(3, "Fake_01", t+300)
        return checkNotNull(reader.sample(3, "Fake_01", t+600))
    }
    private fun enter(t: Long) {
        assertEquals(MENU, trial.observe(CHAT, 1, t))
        assertEquals(CONTACT, trial.observe(INFO, 2, t+100))
        assertEquals(CHECK, trial.observe(PROFILE, 3, t+200))
    }
    private fun lap(t: Long) {
        enter(t)
        assertEquals(BACK, trial.verified(read(t+300), t+1000) { it == "Fake_01" })
        assertEquals(BACK, trial.observe(INFO, 2, t+1100))
    }
    @Test fun twoIndependentVisits() {
        lap(0); lap(2000)
        assertEquals(FINISHED, trial.observe(CHAT, 1, 4000))
        assertEquals(STOP, trial.observe(CHAT, 1, 4001))
    }
    @Test fun changedChat() {
        lap(0)
        assertEquals(STOP, trial.observe(CHAT, 4, 2000))
        assertEquals(STOP, trial.observe(CHAT, 1, 2001))
    }
    @Test fun changedSecondContact() {
        lap(0); enter(2000)
        assertEquals(STOP, trial.verified(read(2400), 3100) { false })
    }
    @Test fun staleProfile() {
        lap(0); enter(2000)
        assertEquals(STOP, trial.verified(read(300), 3200) { true })
    }
    @Test fun missingOrInterrupted() {
        enter(0)
        assertEquals(STOP, trial.verified(null, 1500) { true })
        assertEquals(STOP, trial.observe(INFO, 2, 1600))
        assertEquals(STOP, OwnerWalk(0).observe(INFO, 2, 1000))
        assertEquals(STOP, OwnerWalk(0).observe(CHAT, 1, 45001))
    }
}
