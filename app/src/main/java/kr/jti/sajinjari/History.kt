package kr.jti.sajinjari

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class OpType { MOVE, TRASH }

/** 되돌릴 수 있는 작업 하나. 휴지통 작업은 items 의 from 이 비어 있다. */
data class HistoryEntry(
    val id: Long,
    val type: OpType,
    val label: String,
    val items: List<MoveRecord>
)

/** 작업 기록. 앱 안쪽 저장소에 JSON 으로 남겨서 앱을 껐다 켜도 되돌릴 수 있다. */
object History {
    private const val FILE = "history.json"
    private const val MAX = 30
    private val lock = Any()

    fun load(ctx: Context): List<HistoryEntry> = synchronized(lock) {
        val f = File(ctx.filesDir, FILE)
        if (!f.exists()) emptyList()
        else try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val its = o.getJSONArray("items")
                HistoryEntry(
                    id = o.getLong("id"),
                    type = OpType.valueOf(o.getString("type")),
                    label = o.optString("label"),
                    items = (0 until its.length()).map { j ->
                        val x = its.getJSONObject(j)
                        MoveRecord(Uri.parse(x.getString("u")), x.optString("f"))
                    }
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun save(ctx: Context, list: List<HistoryEntry>) {
        val arr = JSONArray()
        list.forEach { e ->
            val its = JSONArray()
            e.items.forEach { r ->
                its.put(JSONObject().put("u", r.uri.toString()).put("f", r.from))
            }
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("type", e.type.name)
                    .put("label", e.label)
                    .put("items", its)
            )
        }
        File(ctx.filesDir, FILE).writeText(arr.toString())
    }

    fun add(ctx: Context, type: OpType, label: String, items: List<MoveRecord>) {
        if (items.isEmpty()) return
        synchronized(lock) {
            val list = load(ctx).toMutableList()
            list.add(0, HistoryEntry(System.currentTimeMillis(), type, label, items))
            save(ctx, list.take(MAX))
        }
    }

    /** 같은 작업(id)에 사진을 덧붙인다. 묶음마다 바로 저장해서 도중에 꺼져도 기록이 남는다. */
    fun append(ctx: Context, id: Long, type: OpType, label: String, items: List<MoveRecord>) {
        if (items.isEmpty()) return
        synchronized(lock) {
            val list = load(ctx).toMutableList()
            val i = list.indexOfFirst { it.id == id }
            if (i >= 0) list[i] = list[i].copy(items = list[i].items + items)
            else list.add(0, HistoryEntry(id, type, label, items))
            save(ctx, list.take(MAX))
        }
    }

    /** 되돌린 사진은 기록에서 뺀다. 다 되돌린 작업은 기록에서 사라진다. */
    fun removeItems(ctx: Context, id: Long, done: Set<Uri>) {
        synchronized(lock) {
            val list = load(ctx).mapNotNull { e ->
                if (e.id != id) e
                else {
                    val left = e.items.filter { it.uri !in done }
                    if (left.isEmpty()) null else e.copy(items = left)
                }
            }
            save(ctx, list)
        }
    }
}
