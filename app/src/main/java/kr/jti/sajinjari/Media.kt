package kr.jti.sajinjari

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 갤러리에서 읽어온 사진 한 장. */
data class Photo(
    val id: Long,
    val uri: Uri,
    val name: String,
    val bucket: String,
    val taken: Long,
    val size: Long,
    val isScreenshot: Boolean,
    val isFavorite: Boolean,
    val inAlbum: Boolean,
    var lat: Double? = null,
    var lon: Double? = null,
    var hash: Long = 0L
)

/** 장소·날짜로 묶인 한 덩어리. */
data class Group(
    val key: String,
    var name: String,
    var detail: String = "",
    val photos: MutableList<Photo> = mutableListOf(),
    var selected: Boolean = true,
    val excluded: MutableSet<Long> = mutableSetOf()
) {
    fun live(): List<Photo> = photos.filter { it.id !in excluded }
    fun count(): Int = live().size
    fun bytes(): Long = live().sumOf { it.size }
}

enum class KeepMode { ALL, FAVORITE_ONLY, NONE }
enum class SplitBy { PLACE_AND_DATE, PLACE, DATE }
enum class DateUnit { DAY, TRIP, MONTH }

object Media {

    private val CAMERA_BUCKETS = setOf("Camera", "DCIM", "100ANDRO", "OpenCamera")
    private val NOT_ALBUM = setOf("Camera", "DCIM", "100ANDRO", "OpenCamera",
        "Screenshots", "Download", "Downloads", "Restored")

    /** MediaStore 전체 훑기. progress 는 0..1. */
    suspend fun scan(ctx: Context, progress: (Float, String) -> Unit): List<Photo> =
        withContext(Dispatchers.IO) {
            val out = ArrayList<Photo>(4096)
            val cols = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.IS_FAVORITE
            )
            val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            ctx.contentResolver.query(
                uri, cols, null, null,
                "${MediaStore.Images.Media.DATE_TAKEN} DESC"
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val iBucket = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val iTaken = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                val iMod = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
                val iSize = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val iFav = c.getColumnIndexOrThrow(MediaStore.Images.Media.IS_FAVORITE)
                val total = c.count.coerceAtLeast(1)
                var n = 0
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val name = c.getString(iName) ?: ""
                    val bucket = c.getString(iBucket) ?: ""
                    var taken = c.getLong(iTaken)
                    if (taken <= 0L) taken = c.getLong(iMod) * 1000L
                    val shot = bucket.equals("Screenshots", true) ||
                            name.startsWith("Screenshot", true) ||
                            name.startsWith("SmartSelect", true)
                    out.add(
                        Photo(
                            id = id,
                            uri = ContentUris.withAppendedId(uri, id),
                            name = name,
                            bucket = bucket,
                            taken = taken,
                            size = c.getLong(iSize),
                            isScreenshot = shot,
                            isFavorite = c.getInt(iFav) == 1,
                            inAlbum = !shot && bucket.isNotEmpty() && bucket !in NOT_ALBUM
                        )
                    )
                    n++
                    if (n % 200 == 0) progress(n.toFloat() / total * 0.35f, "사진 목록 읽는 중 $n")
                }
            }
            out
        }

    /** EXIF 에서 위치를 읽는다. ACCESS_MEDIA_LOCATION 권한이 있어야 원본 좌표가 나온다. */
    suspend fun readLocations(
        ctx: Context, photos: List<Photo>, progress: (Float, String) -> Unit
    ) = withContext(Dispatchers.IO) {
        val total = photos.size.coerceAtLeast(1)
        photos.forEachIndexed { i, p ->
            if (!p.isScreenshot) {
                try {
                    val orig = MediaStore.setRequireOriginal(p.uri)
                    ctx.contentResolver.openInputStream(orig)?.use { ins ->
                        val ll = ExifInterface(ins).latLong
                        if (ll != null) { p.lat = ll[0]; p.lon = ll[1] }
                    }
                } catch (_: Exception) {
                }
            }
            if (i % 50 == 0) progress(0.35f + i.toFloat() / total * 0.35f, "위치 읽는 중 $i / $total")
        }
    }

    /** 32x32 축소본으로 dHash 를 만든다. 중복 찾기에만 쓴다. */
    suspend fun readHashes(
        ctx: Context, photos: List<Photo>, progress: (Float, String) -> Unit
    ) = withContext(Dispatchers.IO) {
        val total = photos.size.coerceAtLeast(1)
        photos.forEachIndexed { i, p ->
            p.hash = try {
                val bmp = ctx.contentResolver.loadThumbnail(p.uri, Size(64, 64), null)
                dHash(bmp)
            } catch (_: Exception) {
                0L
            }
            if (i % 50 == 0) progress(0.70f + i.toFloat() / total * 0.30f, "비슷한 사진 찾는 중 $i / $total")
        }
    }

    private fun dHash(src: Bitmap): Long {
        val s = Bitmap.createScaledBitmap(src, 9, 8, true)
        var h = 0L
        var bit = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                val a = lum(s.getPixel(x, y))
                val b = lum(s.getPixel(x + 1, y))
                if (a > b) h = h or (1L shl bit)
                bit++
            }
        }
        return h
    }

    private fun lum(c: Int): Int {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    // ---------- 장소·날짜 묶기 ----------

    fun haversine(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(bLat - aLat)
        val dLon = Math.toRadians(bLon - aLon)
        val h = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(aLat)) * cos(Math.toRadians(bLat)) *
                sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }

    private class Cluster(var lat: Double, var lon: Double) {
        val items = ArrayList<Photo>()
        fun add(p: Photo) {
            val n = items.size
            lat = (lat * n + p.lat!!) / (n + 1)
            lon = (lon * n + p.lon!!) / (n + 1)
            items.add(p)
        }
    }

    /** 정리 대상 사진을 묶음 목록으로 만든다. */
    suspend fun buildGroups(
        ctx: Context,
        photos: List<Photo>,
        keep: KeepMode,
        by: SplitBy,
        radiusM: Int,
        unit: DateUnit
    ): List<Group> = withContext(Dispatchers.IO) {
        val target = photos.filter { p ->
            if (p.isScreenshot) false
            else when (keep) {
                KeepMode.ALL -> !p.inAlbum && !p.isFavorite
                KeepMode.FAVORITE_ONLY -> !p.isFavorite
                KeepMode.NONE -> true
            }
        }
        if (target.isEmpty()) return@withContext emptyList()

        val out = ArrayList<Group>()

        if (by == SplitBy.DATE) {
            out += splitByDate(target, unit, "날짜", "d")
            return@withContext out.sortedByDescending { it.photos.size }
        }

        val withGps = target.filter { it.lat != null && it.lon != null }
        val noGps = target.filter { it.lat == null || it.lon == null }

        val clusters = ArrayList<Cluster>()
        for (p in withGps) {
            val found = clusters.firstOrNull {
                haversine(it.lat, it.lon, p.lat!!, p.lon!!) <= radiusM
            }
            if (found != null) found.add(p)
            else clusters.add(Cluster(p.lat!!, p.lon!!).also { it.add(p) })
        }
        clusters.sortByDescending { it.items.size }

        clusters.forEachIndexed { idx, cl ->
            val placeName = Geo.name(ctx, cl.lat, cl.lon) ?: "장소 ${idx + 1}"
            if (by == SplitBy.PLACE) {
                out += Group(
                    key = "p$idx",
                    name = placeName,
                    detail = "${radiusM}m 안 · ${range(cl.items)}",
                    photos = cl.items.toMutableList()
                )
            } else {
                val parts = splitByDate(cl.items, unit, placeName, "c$idx")
                if (parts.size == 1) {
                    parts[0].detail = "${radiusM}m 안 · ${range(cl.items)}"
                }
                out += parts
            }
        }

        if (noGps.isNotEmpty()) {
            val parts = splitByDate(noGps, unit, "위치 정보 없음", "nogps")
            parts.forEach { it.detail = "날짜로만 묶음 · " + it.detail }
            out += parts
        }
        out
    }

    private fun splitByDate(
        photos: List<Photo>, unit: DateUnit, base: String, keyPrefix: String
    ): List<Group> {
        val sorted = photos.sortedBy { it.taken }
        val chunks = ArrayList<MutableList<Photo>>()
        var cur = ArrayList<Photo>()
        for (p in sorted) {
            if (cur.isEmpty()) { cur.add(p); continue }
            val last = cur.last()
            val same = when (unit) {
                DateUnit.DAY -> sameDay(last.taken, p.taken)
                DateUnit.MONTH -> sameMonth(last.taken, p.taken)
                DateUnit.TRIP -> abs(p.taken - last.taken) <= 2L * 24 * 3600 * 1000
            }
            if (same) cur.add(p) else { chunks.add(cur); cur = ArrayList(); cur.add(p) }
        }
        if (cur.isNotEmpty()) chunks.add(cur)

        return chunks.mapIndexed { i, list ->
            Group(
                key = "$keyPrefix-$i",
                name = if (chunks.size == 1) base else "$base ${label(list.first().taken, unit)}",
                detail = range(list),
                photos = list.toMutableList()
            )
        }.sortedByDescending { it.photos.size }
    }

    private fun cal(ms: Long): Calendar = Calendar.getInstance().apply { timeInMillis = ms }

    private fun sameDay(a: Long, b: Long): Boolean {
        val x = cal(a); val y = cal(b)
        return x.get(Calendar.YEAR) == y.get(Calendar.YEAR) &&
                x.get(Calendar.DAY_OF_YEAR) == y.get(Calendar.DAY_OF_YEAR)
    }

    private fun sameMonth(a: Long, b: Long): Boolean {
        val x = cal(a); val y = cal(b)
        return x.get(Calendar.YEAR) == y.get(Calendar.YEAR) &&
                x.get(Calendar.MONTH) == y.get(Calendar.MONTH)
    }

    private fun label(ms: Long, unit: DateUnit): String {
        val c = cal(ms)
        val y = c.get(Calendar.YEAR)
        val m = c.get(Calendar.MONTH) + 1
        val d = c.get(Calendar.DAY_OF_MONTH)
        return if (unit == DateUnit.MONTH) "$y.$m" else "$y.$m.$d"
    }

    fun ymd(ms: Long): String {
        val c = cal(ms)
        return "${c.get(Calendar.YEAR)}.${c.get(Calendar.MONTH) + 1}.${c.get(Calendar.DAY_OF_MONTH)}"
    }

    private fun range(list: List<Photo>): String {
        if (list.isEmpty()) return ""
        val a = list.minOf { it.taken }
        val b = list.maxOf { it.taken }
        return if (sameDay(a, b)) ymd(a) else "${ymd(a)} – ${ymd(b)}"
    }

    // ---------- 휴지통 후보 ----------

    /** 서로 거의 같은 사진 묶음. 각 묶음에서 용량이 가장 큰 1장은 남긴다. */
    fun duplicateSets(photos: List<Photo>, maxDistance: Int = 6): List<List<Photo>> {
        val usable = photos.filter { it.hash != 0L }.sortedBy { it.taken }
        val parent = IntArray(usable.size) { it }
        fun find(a: Int): Int { var x = a; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        fun union(a: Int, b: Int) { val ra = find(a); val rb = find(b); if (ra != rb) parent[rb] = ra }

        for (i in usable.indices) {
            for (j in i + 1 until usable.size) {
                if (usable[j].taken - usable[i].taken > 7L * 24 * 3600 * 1000) break
                val d = java.lang.Long.bitCount(usable[i].hash xor usable[j].hash)
                if (d <= maxDistance) union(i, j)
            }
        }
        val buckets = HashMap<Int, MutableList<Photo>>()
        usable.indices.forEach { buckets.getOrPut(find(it)) { mutableListOf() }.add(usable[it]) }
        return buckets.values.filter { it.size > 1 }
            .map { set -> set.sortedByDescending { it.size } }
            .sortedByDescending { it.size }
    }

    suspend fun trashCandidates(
        photos: List<Photo>, protectFavorites: Boolean
    ): List<Group> = withContext(Dispatchers.IO) {
        val pool = photos.filter { !protectFavorites || (!it.isFavorite && !it.inAlbum) }
        val out = ArrayList<Group>()

        val shots = pool.filter { it.isScreenshot }
        if (shots.isNotEmpty()) out.add(
            Group("shots", "스크린샷", "대화 캡처, 영수증, 지도 캡처", shots.toMutableList())
        )

        val sets = duplicateSets(pool.filter { !it.isScreenshot })
        val dups = sets.flatMap { it.drop(1) }
        if (dups.isNotEmpty()) out.add(
            Group("dups", "중복·거의 같은 사진",
                "${sets.size}묶음 · 묶음마다 가장 큰 1장은 남깁니다", dups.toMutableList())
        )

        val tiny = pool.filter { !it.isScreenshot && it.size in 1..60_000 }
        if (tiny.isNotEmpty()) out.add(
            Group("tiny", "아주 작은 파일", "썸네일이거나 잘못 저장된 사진", tiny.toMutableList())
                .also { it.selected = false }
        )
        out
    }
}
