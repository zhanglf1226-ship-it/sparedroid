package io.github.tonieeie.sparedroid

/** A failed attempt is terminal. The durable reservation precedes any input. */
internal class Once(private val reserve: () -> Boolean) {
    private var phase = 0
    private var challenge = ""
    private var window = -1

    fun arm(): String {
        if (phase == 1 && challenge.isNotEmpty()) return challenge
        check(phase == 0) { "O1 本轮已使用或未清理" }
        challenge = (10000000 + java.security.SecureRandom().nextInt(90000000)).toString()
        phase = 1
        return challenge
    }

    fun notice(value: CharSequence?): Boolean {
        if (phase != 1 || value?.toString() != challenge) {
            clear()
            return false
        }
        phase = 2
        return true
    }

    fun code(): String {
        check(phase in 2..4)
        return challenge
    }

    fun first(id: Int) {
        check(phase == 2 && id >= 0) { "O2 未收到精确测试码通知" }
        window = id
        phase = 3
    }

    fun stage(id: Int, receipt: Boolean, empty: Boolean) {
        val ready = phase == 3 && window == id && receipt && empty
        phase = -1
        check(ready) { "O3 入站窗口、回执或草稿条件不满足" }
        check(reserve()) { "O4 已存在发送保留" }
        phase = 4
    }

    fun consume(id: Int, text: String?) {
        val ready = phase == 4 && window == id && text == TEXT
        clear()
        check(ready) { "O5 发送前目标或正文变化" }
    }

    fun clear() { phase = -1; challenge = "" }

    companion object { const val TEXT = "核验通过：870" }
}
