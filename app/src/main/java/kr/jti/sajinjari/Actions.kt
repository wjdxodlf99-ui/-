package kr.jti.sajinjari

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 한 장을 옮긴 기록. 되돌릴 때 from 경로로 돌려놓는다. 휴지통 기록은 from 이 비어 있다. */
data class MoveRecord(val uri: Uri, val from: String)

class MoveResult(val moved: List<MoveRecord>, val firstError: String?)

/**
 * 갤러리를 실제로 건드리는 동작.
 * 안드로이드 11 이상에서는 다른 앱이 만든 사진을 옮기거나 버리려면
 * 시스템이 띄우는 확인 창을 사용자가 눌러야 한다. 그래서 전부 두 단계다.
 * 1) IntentSender 를 받아 화면에 띄운다  2) 사용자가 허용하면 실제로 적용한다.
 */
object Actions {

    const val ALBUM_ROOT = "Pictures/사진자리"

    /**
     * 허용 창 한 번에 넣는 최대 장수.
     * 수천 장을 한 번에 넘기면 안드로이드 내부 전달 한도를 넘어 앱이 꺼진다.
     */
    const val BATCH = 300

    private val IMAGES = MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    /**
     * 원래 폴더로 되돌려 놓을 수 있는 곳에 있는 사진만 옮긴다.
     * Android/media/(카톡·왓츠앱 전용 폴더)나 비표준 최상위 폴더는
     * 한 번 빼내면 다시 넣을 수 없어서 건드리지 않는다.
     */
    fun canUndoFrom(path: String?): Boolean =
        path != null && (path.startsWith("DCIM/") || path.startsWith("Pictures/"))

    /** 사진들을 옮길 권한을 요청하는 창. */
    fun writeRequest(ctx: Context, uris: List<Uri>): IntentSender =
        MediaStore.createWriteRequest(ctx.contentResolver, uris).intentSender

    /** 휴지통으로 보낼 권한을 요청하는 창. 되돌릴 때는 trash=false. */
    fun trashRequest(ctx: Context, uris: List<Uri>, trash: Boolean = true): IntentSender =
        MediaStore.createTrashRequest(ctx.contentResolver, uris, trash).intentSender

    /** 지금 있는 폴더(RELATIVE_PATH)를 읽는다. 사라진 사진은 결과에 없다. */
    suspend fun currentPaths(
        ctx: Context, uris: List<Uri>, includeTrashed: Boolean = false
    ): Map<Long, String> = withContext(Dispatchers.IO) {
        val out = HashMap<Long, String>()
        uris.mapNotNull { runCatching { ContentUris.parseId(it) }.getOrNull() }
            .chunked(500)
            .forEach { ids ->
                val args = Bundle().apply {
                    putString(
                        ContentResolver.QUERY_ARG_SQL_SELECTION,
                        "${MediaStore.MediaColumns._ID} IN (${ids.joinToString(",")})"
                    )
                    if (includeTrashed) {
                        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                    }
                }
                try {
                    ctx.contentResolver.query(
                        IMAGES,
                        arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH),
                        args, null
                    )?.use { c ->
                        while (c.moveToNext()) out[c.getLong(0)] = c.getString(1) ?: ""
                    }
                } catch (_: Exception) {
                }
            }
        out
    }

    /**
     * 허용을 받은 뒤 실제로 폴더를 옮긴다. 옮기기 전 폴더를 같이 돌려준다(되돌리기용).
     * RELATIVE_PATH 를 바꾸면 갤러리에서 새 앨범으로 보인다. 원본 파일은 그대로 이동만 된다.
     */
    suspend fun applyMove(
        ctx: Context,
        plan: List<Pair<Uri, String>>,
        progress: (Int, Int) -> Unit
    ): MoveResult = withContext(Dispatchers.IO) {
        val before = currentPaths(ctx, plan.map { it.first })
        val moved = ArrayList<MoveRecord>()
        var err: String? = null
        for ((i, pair) in plan.withIndex()) {
            val (uri, album) = pair
            val from = before[ContentUris.parseId(uri)]
            val to = "$ALBUM_ROOT/${safe(album)}/"
            if (from == null) {
                if (err == null) err = "사진을 찾을 수 없습니다"
            } else if (from != to) {
                try {
                    val v = ContentValues().apply {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, to)
                    }
                    if (ctx.contentResolver.update(uri, v, null, null) > 0) {
                        moved.add(MoveRecord(uri, from))
                    } else if (err == null) {
                        err = "갤러리가 변경을 받아들이지 않았습니다"
                    }
                } catch (e: Exception) {
                    if (err == null) err = e.toString()
                }
            }
            if (i % 20 == 0) withContext(Dispatchers.Main) { progress(i, plan.size) }
        }
        withContext(Dispatchers.Main) { progress(plan.size, plan.size) }
        MoveResult(moved, err)
    }

    /** 옮긴 사진을 원래 폴더로 돌려놓는다. 돌려놓은 사진 목록을 돌려준다. */
    suspend fun restore(
        ctx: Context,
        items: List<MoveRecord>,
        progress: (Int, Int) -> Unit
    ): Set<Uri> = withContext(Dispatchers.IO) {
        val done = HashSet<Uri>()
        for ((i, r) in items.withIndex()) {
            if (r.from.isNotEmpty()) {
                try {
                    val v = ContentValues().apply {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, r.from)
                    }
                    if (ctx.contentResolver.update(r.uri, v, null, null) > 0) done.add(r.uri)
                } catch (_: Exception) {
                }
            }
            if (i % 20 == 0) withContext(Dispatchers.Main) { progress(i, items.size) }
        }
        withContext(Dispatchers.Main) { progress(items.size, items.size) }
        done
    }

    /** 폴더 이름에 쓸 수 없는 글자를 걷어낸다. */
    private fun safe(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim()
        return if (cleaned.isEmpty()) "기타" else cleaned.take(50)
    }
}
