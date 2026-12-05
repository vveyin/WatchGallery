package com.watchgallery.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一个**图集**：给用户把照片归到一个篮子里的名字 + 成员表。
 *
 * 与「文件夹」的本质区别：图集完全不动文件系统 —— 照片还在原来的目录、原来的路径，
 * 图集只是记下「哪些 uri 属于我」。所以：
 *  - 一张照片可以同时在多个图集里；
 *  - 建图集、删图集、改名都不会删除或移动任何照片；
 *  - 照片被删掉后，成员记录自然失效（读取时过滤掉找不到的 uri）。
 *
 * [uris] 用 uri 字符串而不是 id：content uri 内嵌 MediaStore id 且跨卷稳定，
 * 导入图是固定的 file uri，重启/重扫都不会变。
 */
data class MediaCollection(
    val id: String,
    val name: String,
    val uris: Set<String> = emptySet(),
    val hidden: Boolean = false,
    /** 创建时间（毫秒），列表按它倒序：新建的总在最上面 */
    val createdAt: Long = 0L,
    /** 磁贴形式下占的列数（最宽到网格当前列数，最多 6） */
    val spanCols: Int = 1,
    /** 磁贴形式下占的行数（高度不设实际限制） */
    val spanRows: Int = 1,
    /** 磁贴所在网格的列（-1 = 还没定位，交给网格自动找空位） */
    val col: Int = -1,
    /** 磁贴所在网格的行（-1 = 还没定位） */
    val row: Int = -1
)

/** 图集列表页的一条：图集本身 + 实际还能找到的成员（用于封面和张数） */
data class CollectionEntry(
    val id: String,
    val name: String,
    val count: Int,
    /** 封面：取成员里时间最新的一张；成员全被删了就是 null */
    val cover: Photo?,
    val createdAt: Long,
    /** 磁贴拼贴用的成员图（时间倒序，最多 9 张） */
    val covers: List<Photo> = emptyList(),
    /** 磁贴占的列 / 行数（默认 1×1） */
    val spanCols: Int = 1,
    val spanRows: Int = 1,
    /** 磁贴左上角所在格子（-1 = 自动找空位，允许四周留空） */
    val col: Int = -1,
    val row: Int = -1
)

/** 磁贴网格最多 6 列；单个图集最宽可占满当前列数。 */
const val MAX_TILE_COLS = 6

/** 图集高度上限：只是防脏数据的保险，正常拖动远到不了。 */
const val MAX_TILE_ROWS = 20

/**
 * 图集的持久化：一张 SharedPreferences 里的 JSON 字符串。
 *
 * 图集数量是「人手动建的」量级（几十个、成员几千条以内），
 * 单条 JSON 足够快，不值得为它上数据库。
 */
class CollectionStore(context: Context) {

    private val prefs = context.getSharedPreferences("watch_gallery", Context.MODE_PRIVATE)

    fun load(): List<MediaCollection> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val name = o.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val uris = HashSet<String>()
                o.optJSONArray("uris")?.let { us ->
                    for (j in 0 until us.length()) {
                        val u = us.optString(j)
                        if (u.isNotBlank()) uris.add(u)
                    }
                }
                MediaCollection(
                    id = id,
                    name = name,
                    uris = uris,
                    hidden = o.optBoolean("hidden", false),
                    createdAt = o.optLong("createdAt", 0L),
                    spanCols = o.optInt("spanCols", 1).coerceIn(1, MAX_TILE_COLS),
                    spanRows = o.optInt("spanRows", 1).coerceIn(1, MAX_TILE_ROWS),
                    col = o.optInt("col", -1),
                    row = o.optInt("row", -1)
                )
            }
        }.getOrDefault(emptyList())
    }

    fun save(list: List<MediaCollection>) {
        val arr = JSONArray()
        list.forEach { c ->
            val o = JSONObject()
            o.put("id", c.id)
            o.put("name", c.name)
            o.put("hidden", c.hidden)
            o.put("createdAt", c.createdAt)
            o.put("spanCols", c.spanCols)
            o.put("spanRows", c.spanRows)
            o.put("col", c.col)
            o.put("row", c.row)
            o.put("uris", JSONArray().apply { c.uris.forEach { put(it) } })
            arr.put(o)
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "collections_json"
    }
}
