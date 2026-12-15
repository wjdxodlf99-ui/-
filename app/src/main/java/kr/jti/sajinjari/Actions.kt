package kr.jti.sajinjari

import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 갤러리를 실제로 건드리는 동작.
 * 안드로이드 11 이상에서는 다른 앱이 만든 사진을 옮기거나 버리려면
 * 시스템이 띄우는 확인 창을 사용자가 눌러야 한다. 그래서 전부 두 단계다.
 * 1) IntentSender 를 받아 화면에 띄운다  2) 사용자가 허용하면 실제로 적용한다.
 */
object Actions {

    const val ALBUM_ROOT = "Pictures/사진자리"

    /** 사진들을 옮길 권한을 요청하는 창. */
    fun writeRequest(ctx: Context, uris: List<Uri>): IntentSender =
        MediaStore.createWriteRequest(ctx.contentResolver, uris).intentSender

    /** 휴지통으로 보낼 권한을 요청하는 창. 되돌릴 때는 trash=false. */
    fun trashRequest(ctx: Context, uris: List<Uri>, trash: Boolean = true): IntentSender =
        MediaStore.createTrashRequest(ctx.contentResolver, uris, trash).intentSender

    /**
     * 허용을 받은 뒤 실제로 폴더를 옮긴다.
     * RELATIVE_PATH 를 바꾸면 갤러리에서 새 앨범으로 보인다. 원본 파일은 그대로 이동만 된다.
     */
    suspend fun applyMove(
        ctx: Context,
        plan: List<Pair<Uri, String>>,
        progress: (Int, Int) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        var done = 0
        plan.forEachIndexed { i, (uri, album) ->
            try {
                val v = ContentValues().apply {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "$ALBUM_ROOT/${safe(album)}/")
                }
                ctx.contentResolver.update(uri, v, null, null)
                done++
            } catch (_: Exception) {
            }
            if (i % 20 == 0) progress(i, plan.size)
        }
        progress(plan.size, plan.size)
        done
    }

    /** 폴더 이름에 쓸 수 없는 글자를 걷어낸다. */
    private fun safe(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim()
        return if (cleaned.isEmpty()) "기타" else cleaned.take(50)
    }
}
