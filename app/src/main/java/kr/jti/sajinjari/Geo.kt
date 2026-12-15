package kr.jti.sajinjari

import android.content.Context
import android.location.Geocoder
import java.util.Locale

/**
 * 좌표를 사람이 읽는 지명으로 바꾼다.
 * 인터넷이 없거나 실패하면 null 을 돌려주고, 부르는 쪽에서 "장소 1" 같은 이름을 쓴다.
 * 같은 좌표를 여러 번 묻지 않도록 결과를 기억해 둔다.
 */
object Geo {
    private val cache = HashMap<String, String?>()

    fun name(ctx: Context, lat: Double, lon: Double): String? {
        val key = "%.3f,%.3f".format(lat, lon)
        if (cache.containsKey(key)) return cache[key]
        val got = try {
            @Suppress("DEPRECATION")
            val list = Geocoder(ctx, Locale.KOREA).getFromLocation(lat, lon, 1)
            val a = list?.firstOrNull()
            when {
                a == null -> null
                !a.subLocality.isNullOrBlank() -> a.subLocality
                !a.thoroughfare.isNullOrBlank() -> a.thoroughfare
                !a.locality.isNullOrBlank() -> a.locality
                !a.subAdminArea.isNullOrBlank() -> a.subAdminArea
                !a.adminArea.isNullOrBlank() -> a.adminArea
                else -> null
            }
        } catch (_: Exception) {
            null
        }
        cache[key] = got
        return got
    }
}
