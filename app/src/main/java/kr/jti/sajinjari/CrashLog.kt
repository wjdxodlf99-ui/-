package kr.jti.sajinjari

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 앱이 꺼질 때 원인을 파일로 남긴다. 다음 실행 때 화면 위쪽에 보여주고 복사할 수 있다.
 * 컴퓨터 없이도 꺼진 이유를 보내줄 수 있게 하려는 것.
 */
object CrashLog {
    private const val FILE = "last_crash.txt"
    @Volatile private var installed = false

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
                File(app.filesDir, FILE).writeText(
                    "사진자리 ${BuildInfo.VERSION} · $time\n" + Log.getStackTraceString(e)
                )
            } catch (_: Throwable) {
            }
            prev?.uncaughtException(t, e)
        }
    }

    fun read(ctx: Context): String? =
        File(ctx.filesDir, FILE).takeIf { it.exists() }?.readText()

    fun clear(ctx: Context) {
        File(ctx.filesDir, FILE).delete()
    }
}

object BuildInfo {
    var VERSION = ""
}
