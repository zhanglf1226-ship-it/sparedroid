package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test
import io.github.tonieeie.sparedroid.OwnerIdentity.Field
import io.github.tonieeie.sparedroid.OwnerIdentity.Observation
import io.github.tonieeie.sparedroid.OwnerIdentity.Confirmation
import io.github.tonieeie.sparedroid.OwnerIdentity.Route
import io.github.tonieeie.sparedroid.OwnerIdentity.Recheck

class OwnerIdentityTest {
    private val owner = "Test_01"
    private fun read(start: Long = 100, id: String = owner): Observation {
        val reader = Observation.Reader(2)
        assertNull(reader.sample(2, id, start))
        assertNull(reader.sample(2, id, start + 350))
        return checkNotNull(reader.sample(2, id, start + 700))
    }

    @Test fun onlySameWechatSurfaceCanRepeat() {
        val profile = "com.tencent.mm.plugin.profile.ui.ContactInfoUI"
        fun same(page: String, window: Int = 5, wx: Boolean = true) =
            OwnerIdentity.sameSurface(5, profile, window, page, wx)
        assertTrue(same(profile))
        assertTrue(same("android.widget.FrameLayout"))
        assertFalse(same("android.widget.FrameLayout", 6))
        assertFalse(same(profile, -1))
        assertFalse(same(profile, wx = false))
        assertFalse(same("com.tencent.mm.ui.chatting.ChattingUI"))
        assertFalse(same("android.app.Dialog"))
        assertFalse(same(""))
    }

    @Test fun nativeRows() {
        val label = Field("微信号", 1, 20, 50)
        val id = Field(owner, 25, 40, 50)
        fun parse(vararg f: Field) = OwnerIdentity.extract(f.toList())
        assertEquals(owner, parse(label, id))
        assertEquals(owner, parse(Field("ID：$owner", 1, 50, 50)))
        assertNull(parse(id))
        assertNull(parse(label, label, id))
        assertNull(parse(label, id, Field("ID: bad value", 1, 40, 100)))
        assertNull(parse(label, id, id))
        assertNull(parse(label, Field(owner, 25, 40, 100)))
        assertNull(parse(Field("名字", 1, 20, 50), id))
        assertNull(parse(Field("ID:Test_０1", 1, 40, 50)))
    }

    @Test fun failedReadCannotRecover() {
        for ((window, id, time) in listOf(Triple(1, owner, 500L), Triple(2, null, 500L),
            Triple(2, "test_01", 500L), Triple(2, owner, 101L), Triple(2, owner, 2000L))) {
            val reader = Observation.Reader(2)
            reader.sample(2, owner, 100)
            assertNull(reader.sample(window, id, time))
            assertTrue(reader.rejected)
            repeat(3) { assertNull(reader.sample(2, owner, 900L + it * 350)) }
        }
    }

    @Test fun oneLocalConfirmation() {
        val seen = read()
        val saved = mutableListOf<String>()
        val decision = Confirmation(seen)
        assertTrue(decision.decide(seen, 900, true, { true }) { saved.add(it) })
        assertFalse(decision.decide(seen, 901, true, { true }) { saved.add(it) })
        assertEquals(listOf(owner), saved)
    }

    @Test fun noReplacementOrBackgroundConfirmation() {
        val seen = read()
        fun reject(current: Observation? = seen, now: Long = 900, focus: Boolean = true, empty: Boolean = true) {
            val attempt = Confirmation(seen)
            assertFalse(attempt.decide(current, now, focus, { empty }) { fail() })
            assertFalse(attempt.decide(seen, 1000, true, { true }) { fail() })
        }
        reject(null); reject(read()); reject(read(id = "Other_01"))
        reject(now = 799); reject(now = 30801); reject(focus = false); reject(empty = false)
    }

    private fun route(account: String = "A", task: String = "T", op: String = "O",
                      chat: String = "C", direct: Boolean? = true, unique: Boolean = true,
                      epoch: Long = 1) = Route(account, task, op, chat, direct, unique, epoch)
    private fun checkRound() = Recheck { it == owner }.apply { assertTrue(begin(route(), read(), 900)) }

    @Test fun newSessionRequiresFreshEvidence() {
        repeat(2) {
            val round = checkRound()
            assertTrue(round.consistent(route(), read(1000), 1800))
            assertFalse(round.consistent(route(), read(2000), 2800))
        }
        assertFalse(Recheck { true }.consistent(route(), read(1000), 1800))
        assertFalse(Recheck { false }.begin(route(), read(), 900))
        assertFalse(checkRound().consistent(route(), read(1000, "test_01"), 1800))
    }

    @Test fun missingOrChangedRoute() {
        for (different in listOf(route("B"), route(task = "U"), route(op = "P"), route(chat = "D"),
            route(epoch = 2), route(direct = null), route(direct = false), route(unique = false), route(""))) {
            val round = checkRound()
            assertFalse(round.consistent(different, read(1000), 1800))
            assertFalse(round.consistent(route(), read(1000), 1800))
        }
    }

    @Test fun staleOrInterrupted() {
        assertFalse(checkRound().consistent(route(), read(), 900))
        assertFalse(checkRound().consistent(route(), read(1000), 4000))
        assertFalse(checkRound().consistent(route(), read(32000), 32800))
        assertFalse(checkRound().apply { invalidate() }.consistent(route(), read(1000), 1800))
        assertFalse(Recheck { true }.begin(route(direct = null), read(), 900))
    }
}
