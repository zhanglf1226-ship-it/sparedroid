package io.github.tonieeie.sparedroid

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import java.util.UUID

/**
 * 落盘的发件箱。手机看到的每件事先写进这里，再由 [Uploader] 慢慢送给服务器；
 * 服务器确认收到才删。网络断一晚上、App 被杀重启，消息都不会丢。
 *
 * 每条事件带 event_id（UUID），服务器按它去重 —— 上传成功但回包丢了的那批会被重发，
 * 服务器必须能吃下重复。
 */
class EventQueue private constructor(ctx: Context) :
    SQLiteOpenHelper(ctx.applicationContext, "outbox.db", null, 1) {

    private val blobDir = java.io.File(ctx.applicationContext.filesDir, "outbox_blobs").apply { mkdirs() }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE outbox (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "type TEXT NOT NULL," +
                "body TEXT NOT NULL," +
                "created_at INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun enqueue(type: String, payload: JSONObject, deviceId: String) {
        val now = System.currentTimeMillis()
        val eventId = UUID.randomUUID().toString()
        val body = JSONObject().apply {
            put("event_id", eventId)
            put("type", type)
            put("device_id", deviceId)
            put("created_at", now)
            put("payload", payload)
        }
        val raw = body.toString()
        val stored = if (raw.length > BLOB_THRESHOLD_CHARS) {
            val file = java.io.File(blobDir, "$eventId.json")
            file.writeText(raw, Charsets.UTF_8)
            "@blob:$eventId"
        } else raw
        synchronized(this) {
            writableDatabase.insert("outbox", null, ContentValues().apply {
                put("type", type)
                put("body", stored)
                put("created_at", now)
            })
            trim()
        }
        Uploader.wake()
    }

    /** 最早的一批，按入队顺序。大体积事件（如 PDF 附件）单独成批上传避免内存峰值。 */
    fun peek(limit: Int): List<Pair<Long, JSONObject>> = synchronized(this) {
        readableDatabase.rawQuery(
            "SELECT id, body FROM outbox ORDER BY id LIMIT ?", arrayOf(limit.toString())
        ).use { c ->
            val out = mutableListOf<Pair<Long, JSONObject>>()
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val stored = c.getString(1)
                if (stored.startsWith("@blob:")) {
                    if (out.isNotEmpty()) break
                    val eventId = stored.removePrefix("@blob:")
                    val file = java.io.File(blobDir, "$eventId.json")
                    if (file.isFile) {
                        out.add(id to JSONObject(file.readText(Charsets.UTF_8)))
                    }
                    break
                } else {
                    out.add(id to JSONObject(stored))
                }
            }
            out
        }
    }

    fun delete(ids: List<Long>) {
        if (ids.isEmpty()) return
        synchronized(this) {
            val idList = ids.joinToString(",")
            readableDatabase.rawQuery(
                "SELECT body FROM outbox WHERE id IN ($idList)", null
            ).use { c ->
                while (c.moveToNext()) {
                    val s = c.getString(0)
                    if (s.startsWith("@blob:")) {
                        java.io.File(blobDir, "${s.removePrefix("@blob:")}.json").delete()
                    }
                }
            }
            writableDatabase.execSQL("DELETE FROM outbox WHERE id IN ($idList)")
        }
    }

    fun count(): Int = synchronized(this) {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM outbox", null).use { c ->
            c.moveToFirst(); c.getInt(0)
        }
    }

    /**
     * 防止断网太久把手机存储撑爆。先丢侦察用的界面导出（体积大、可再生），
     * 真实消息尽量留着。
     */
    private fun trim() {
        val n = count()
        if (n <= MAX_ROWS) return
        val db = writableDatabase
        db.execSQL(
            "DELETE FROM outbox WHERE id IN (SELECT id FROM outbox WHERE type = 'ui_dump' " +
                "ORDER BY id LIMIT ${n - MAX_ROWS})"
        )
        val left = count()
        if (left > MAX_ROWS) {
            db.execSQL(
                "DELETE FROM outbox WHERE id IN (SELECT id FROM outbox ORDER BY id LIMIT ${left - MAX_ROWS})"
            )
            Status.error("发件箱超过 $MAX_ROWS 条，已丢弃最早的消息 —— 服务器长时间不可达")
        }
    }

    companion object {
        private const val MAX_ROWS = 20000
        private const val BLOB_THRESHOLD_CHARS = 900_000

        @Volatile private var instance: EventQueue? = null
        fun get(ctx: Context): EventQueue =
            instance ?: synchronized(this) { instance ?: EventQueue(ctx).also { instance = it } }
    }
}
