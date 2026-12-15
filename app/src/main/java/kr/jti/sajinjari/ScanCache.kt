package kr.jti.sajinjari

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * 한 번 읽은 사진의 위치와 중복 지문을 기억해 둔다.
 * 다음에 훑을 때는 새로 생겼거나 바뀐 사진만 읽어서 훨씬 빨리 끝난다.
 * 사진 번호(id)·수정 시각·크기가 그대로일 때만 기억해 둔 값을 쓴다.
 */
object ScanCache {
    private const val FILE = "scan_cache.bin"
    private const val VERSION = 1

    class Entry(
        val mod: Long,
        val size: Long,
        val lat: Double?,
        val lon: Double?,
        /** 위치 권한이 있을 때 읽은 값인지. 없을 때 읽었으면 나중에 다시 읽는다. */
        val locOk: Boolean,
        val hash: Long
    )

    fun load(ctx: Context): HashMap<Long, Entry> {
        val f = File(ctx.filesDir, FILE)
        val out = HashMap<Long, Entry>()
        if (!f.exists()) return out
        try {
            DataInputStream(BufferedInputStream(FileInputStream(f))).use { inp ->
                if (inp.readInt() == VERSION) {
                    val n = inp.readInt()
                    repeat(n) {
                        val id = inp.readLong()
                        val mod = inp.readLong()
                        val size = inp.readLong()
                        val hasLoc = inp.readBoolean()
                        val lat = inp.readDouble()
                        val lon = inp.readDouble()
                        val locOk = inp.readBoolean()
                        val hash = inp.readLong()
                        out[id] = Entry(
                            mod, size,
                            if (hasLoc) lat else null, if (hasLoc) lon else null,
                            locOk, hash
                        )
                    }
                }
            }
        } catch (_: Exception) {
            out.clear()
        }
        return out
    }

    fun save(ctx: Context, map: Map<Long, Entry>) {
        try {
            val tmp = File(ctx.filesDir, "$FILE.tmp")
            DataOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use { o ->
                o.writeInt(VERSION)
                o.writeInt(map.size)
                for ((id, e) in map) {
                    o.writeLong(id)
                    o.writeLong(e.mod)
                    o.writeLong(e.size)
                    o.writeBoolean(e.lat != null && e.lon != null)
                    o.writeDouble(e.lat ?: 0.0)
                    o.writeDouble(e.lon ?: 0.0)
                    o.writeBoolean(e.locOk)
                    o.writeLong(e.hash)
                }
            }
            tmp.renameTo(File(ctx.filesDir, FILE))
        } catch (_: Exception) {
        }
    }
}
