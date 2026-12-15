package kr.jti.sajinjari

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

private val Teal = Color(0xFF0F6E6A)
private val TealSoft = Color(0xFFE2EFEE)
private val Warn = Color(0xFF9D3B2F)

enum class Step { PERMISSION, SCAN, KEEP, RULES, PREVIEW, TRASH, DONE, HISTORY }

enum class Period(val label: String) {
    ALL("전체"), M1("최근 1개월"), M3("최근 3개월"),
    THIS_YEAR("올해"), LAST_YEAR("작년"), CUSTOM("직접 고르기")
}

/** 기간을 [시작, 끝) 시각으로. null 은 제한 없음. */
private fun periodRange(p: Period, cs: Long?, ce: Long?): Pair<Long?, Long?> {
    val year = Calendar.getInstance().get(Calendar.YEAR)
    fun startOfYear(y: Int) = Calendar.getInstance().apply { clear(); set(y, 0, 1) }.timeInMillis
    fun monthsAgo(m: Int) = Calendar.getInstance().apply { add(Calendar.MONTH, -m) }.timeInMillis
    return when (p) {
        Period.ALL -> null to null
        Period.M1 -> monthsAgo(1) to null
        Period.M3 -> monthsAgo(3) to null
        Period.THIS_YEAR -> startOfYear(year) to null
        Period.LAST_YEAR -> startOfYear(year - 1) to startOfYear(year)
        Period.CUSTOM -> cs to ce
    }
}

/** 날짜 선택기가 주는 UTC 자정 값을 이 폰 시간대의 그날 0시로. */
private fun utcDayToLocal(ms: Long, plusDays: Int = 0): Long {
    val u = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = ms }
    return Calendar.getInstance().apply {
        clear()
        set(u.get(Calendar.YEAR), u.get(Calendar.MONTH), u.get(Calendar.DAY_OF_MONTH))
        add(Calendar.DAY_OF_MONTH, plusDays)
    }.timeInMillis
}

/** 화면에 돌아올 때마다 올라가는 숫자. 설정에서 권한을 바꾸고 돌아온 것을 알아채는 데 쓴다. */
private val resumeTick = mutableIntStateOf(0)

/** 시스템 허용 창의 결과를 코루틴에서 기다리기 위한 자리. */
private class Waiter { var d: CompletableDeferred<Boolean>? = null }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLog.install(this)
        BuildInfo.VERSION = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        }.getOrDefault("")
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Teal)) {
                App()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }
}

private fun canManageMedia(ctx: Context): Boolean =
    Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(ctx)

private fun isAlive(u: Uri, alive: Map<Long, String>): Boolean {
    val id = runCatching { android.content.ContentUris.parseId(u) }.getOrNull() ?: return false
    return alive.containsKey(id)
}

/** 안드로이드 13부터 사진 권한 이름이 바뀌었다. 11·12 에서는 예전 권한을 요청해야 한다. */
private val READ_PERM =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
    else Manifest.permission.READ_EXTERNAL_STORAGE

private fun hasReadPermission(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, READ_PERM) ==
            PackageManager.PERMISSION_GRANTED

@Composable
private fun App() {
    val ctx = LocalContextSafe()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var step by remember { mutableStateOf(Step.PERMISSION) }
    var returnStep by remember { mutableStateOf(Step.PERMISSION) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var crash by remember { mutableStateOf(CrashLog.read(ctx)) }

    var photos by remember { mutableStateOf<List<Photo>>(emptyList()) }
    var groups by remember { mutableStateOf<List<Group>>(emptyList()) }
    var bins by remember { mutableStateOf<List<Group>>(emptyList()) }
    var history by remember { mutableStateOf<List<HistoryEntry>>(emptyList()) }

    var keep by remember { mutableStateOf(KeepMode.ALL) }
    var by by remember { mutableStateOf(SplitBy.PLACE_AND_DATE) }
    var radius by remember { mutableIntStateOf(300) }
    var unit by remember { mutableStateOf(DateUnit.TRIP) }
    var protectFav by remember { mutableStateOf(true) }

    val sel = remember { mutableStateMapOf<String, Boolean>() }
    val ex = remember { mutableStateMapOf<Long, Boolean>() }
    var sheetFor by remember { mutableStateOf<Group?>(null) }

    var period by remember { mutableStateOf(Period.ALL) }
    var customStart by remember { mutableStateOf<Long?>(null) }
    var customEnd by remember { mutableStateOf<Long?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    var reused by remember { mutableIntStateOf(0) }
    val names = remember { mutableStateMapOf<String, String>() }
    var mergeFrom by remember { mutableStateOf<Group?>(null) }

    var madeAlbums by remember { mutableStateOf<List<String>>(emptyList()) }
    var movedCount by remember { mutableIntStateOf(0) }
    var moveFailed by remember { mutableIntStateOf(0) }
    var trashedCount by remember { mutableIntStateOf(0) }

    val tick = resumeTick.intValue
    val manage = remember(tick) { canManageMedia(ctx) }

    fun groupCount(g: Group) = g.photos.count { ex[it.id] != true }
    fun groupBytes(g: Group) = g.photos.filter { ex[it.id] != true }.sumOf { it.size }
    fun isOn(g: Group) = sel[g.key] ?: g.selected
    fun nameOf(g: Group): String = names[g.key]?.trim()?.takeIf { it.isNotEmpty() } ?: g.name

    val waiter = remember { Waiter() }
    val consent = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        waiter.d?.complete(result.resultCode == android.app.Activity.RESULT_OK)
        waiter.d = null
    }

    /** 허용 창을 띄우고 사용자가 누를 때까지 기다린다. */
    suspend fun ask(sender: IntentSender): Boolean {
        val d = CompletableDeferred<Boolean>()
        waiter.d = d
        consent.launch(IntentSenderRequest.Builder(sender).build())
        return d.await()
    }

    val perms = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted[READ_PERM] == true) step = Step.SCAN
        else message = "사진 접근을 허용해야 정리할 수 있습니다."
    }

    fun onProgress(p: Float, t: String) {
        scope.launch { progress = p; progressText = t }
    }

    fun startScan() {
        busy = true
        progress = 0f
        val (from, to) = periodRange(period, customStart, customEnd)
        scope.launch {
            val list = Media.scan(ctx, from, to, ::onProgress)
            val locPerm = ContextCompat.checkSelfPermission(
                ctx, Manifest.permission.ACCESS_MEDIA_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val cache = ScanCache.load(ctx)
            val needLoc = ArrayList<Photo>()
            val needHash = ArrayList<Photo>()
            val locOk = HashMap<Long, Boolean>()
            for (p in list) {
                val c = cache[p.id]?.takeIf { it.mod == p.modified && it.size == p.size }
                if (c != null && (c.locOk || !locPerm)) {
                    p.lat = c.lat; p.lon = c.lon; locOk[p.id] = c.locOk
                } else {
                    needLoc += p; locOk[p.id] = locPerm
                }
                if (c != null && c.hash != 0L) p.hash = c.hash else needHash += p
            }
            reused = list.size - needHash.size
            Media.readLocations(ctx, needLoc, ::onProgress)
            Media.readHashes(ctx, needHash, ::onProgress)
            // 전체를 훑었을 때만 지워진 사진 기록을 비운다. 기간만 훑었으면 기존 기록에 덧붙인다.
            if (from == null && to == null) cache.clear()
            for (p in list) {
                cache[p.id] = ScanCache.Entry(
                    p.modified, p.size, p.lat, p.lon, locOk[p.id] ?: false, p.hash
                )
            }
            ScanCache.save(ctx, cache)
            photos = list
            busy = false
            step = Step.KEEP
        }
    }

    fun merge(from: Group, into: Group) {
        val total = into.photos.size + from.photos.size
        groups = groups.filter { it.key != from.key }.map {
            if (it.key == into.key) it.copy(
                photos = (it.photos + from.photos).sortedBy { p -> p.taken }.toMutableList(),
                detail = "합친 묶음 · ${total}장"
            ) else it
        }
        message = "'${nameOf(from)}'을(를) '${nameOf(into)}'에 합쳤습니다."
        mergeFrom = null
        sheetFor = null
    }

    fun buildPreview() {
        busy = true
        progressText = "묶는 중"
        progress = 0f
        scope.launch {
            groups = Media.buildGroups(ctx, photos, keep, by, radius, unit, ::onProgress)
            sel.clear(); ex.clear(); names.clear()
            busy = false
            step = Step.PREVIEW
        }
    }

    fun buildBins() {
        busy = true
        progressText = "후보 고르는 중"
        scope.launch {
            bins = Media.trashCandidates(photos, protectFav)
            busy = false
            step = Step.TRASH
        }
    }

    /** 앨범으로 옮기기. 300장씩 나눠서 허용 받고 옮긴다. */
    fun runMove(fullPlan: List<Pair<Uri, String>>, albums: Int) {
        busy = true
        progress = 0f
        scope.launch {
            val opId = System.currentTimeMillis()
            val label = "앨범 ${albums}개로 옮김"
            val done = ArrayList<MoveRecord>()
            var err: String? = null
            var denied = false
            // 되돌릴 수 없는 폴더(다른 앱 전용 폴더 등)에 있는 사진은 처음부터 건드리지 않는다.
            progressText = "옮길 수 있는 사진 확인 중"
            val paths = Actions.currentPaths(ctx, fullPlan.map { it.first })
            val plan = fullPlan.filter { (u, _) ->
                val id = runCatching { android.content.ContentUris.parseId(u) }.getOrNull()
                id != null && Actions.canUndoFrom(paths[id])
            }
            val skipped = fullPlan.size - plan.size
            val chunks = plan.chunked(Actions.BATCH)
            for ((ci, chunk) in chunks.withIndex()) {
                progressText = "허용 요청 ${ci + 1} / ${chunks.size}"
                val ok = try {
                    ask(Actions.writeRequest(ctx, chunk.map { it.first }))
                } catch (e: Exception) {
                    err = err ?: e.toString(); false
                }
                if (!ok) { if (err == null) denied = true; break }
                val base = ci * Actions.BATCH
                val r = Actions.applyMove(ctx, chunk) { d, _ ->
                    progress = (base + d).toFloat() / plan.size
                    progressText = "옮기는 중 ${base + d} / ${plan.size}"
                }
                done += r.moved
                History.append(ctx, opId, OpType.MOVE, label, r.moved)
                if (err == null) err = r.firstError
            }
            movedCount = done.size
            moveFailed = (plan.size - done.size).coerceAtLeast(0)
            val nameByUri = plan.toMap()
            madeAlbums = done.groupingBy { nameByUri[it.uri] ?: "" }.eachCount()
                .filterKeys { it.isNotEmpty() }
                .entries.sortedByDescending { it.value }
                .map { "${it.key} (${it.value}장)" }
            busy = false
            val skipNote = if (skipped > 0) " ${skipped}장은 다른 앱 전용 폴더에 있어서 그대로 뒀습니다." else ""
            when {
                done.isEmpty() && denied -> message = "허용하지 않아 옮기지 않았습니다.$skipNote"
                done.isEmpty() && plan.isEmpty() -> message = "옮길 수 있는 사진이 없습니다.$skipNote"
                done.isEmpty() -> message = "옮기지 못했습니다. 이유: ${err ?: "알 수 없음"}$skipNote"
                else -> {
                    if (moveFailed > 0 || skipped > 0) {
                        message = "${done.size}장 옮겼습니다." +
                                (if (moveFailed > 0) " ${moveFailed}장은 못 옮겼습니다." +
                                        (err?.let { " 이유: $it" } ?: "") else "") + skipNote
                    }
                    step = Step.TRASH
                }
            }
        }
    }

    /** 휴지통으로 보내기. 300장씩 나눠서 허용 받는다. */
    fun runTrash(uris: List<Uri>) {
        busy = true
        scope.launch {
            val opId = System.currentTimeMillis()
            val done = ArrayList<MoveRecord>()
            var err: String? = null
            var denied = false
            val chunks = uris.chunked(Actions.BATCH)
            for ((ci, chunk) in chunks.withIndex()) {
                progress = ci.toFloat() / chunks.size
                progressText = "허용 요청 ${ci + 1} / ${chunks.size}"
                val ok = try {
                    ask(Actions.trashRequest(ctx, chunk))
                } catch (e: Exception) {
                    err = err ?: e.toString(); false
                }
                if (!ok) { if (err == null) denied = true; break }
                val recs = chunk.map { MoveRecord(it, "") }
                done += recs
                History.append(ctx, opId, OpType.TRASH, "휴지통으로 보냄", recs)
            }
            trashedCount = done.size
            busy = false
            when {
                done.isEmpty() && denied -> message = "허용하지 않아 휴지통으로 보내지 않았습니다."
                done.isEmpty() -> message = "휴지통으로 보내지 못했습니다. 이유: ${err ?: "알 수 없음"}"
                else -> step = Step.DONE
            }
        }
    }

    /** 기록 하나를 되돌린다. 옮긴 건 원래 폴더로, 휴지통은 꺼낸다. */
    fun runUndo(e: HistoryEntry) {
        busy = true
        scope.launch {
            progressText = "사진 확인 중"
            val alive = Actions.currentPaths(
                ctx, e.items.map { it.uri }, includeTrashed = e.type == OpType.TRASH
            )
            val items = e.items.filter { isAlive(it.uri, alive) }
            val gone = e.items.size - items.size
            val restored = HashSet<Uri>()
            var err: String? = null
            var denied = false
            val chunks = items.chunked(Actions.BATCH)
            for ((ci, chunk) in chunks.withIndex()) {
                progressText = "허용 요청 ${ci + 1} / ${chunks.size}"
                val uris = chunk.map { it.uri }
                val ok = try {
                    ask(
                        if (e.type == OpType.MOVE) Actions.writeRequest(ctx, uris)
                        else Actions.trashRequest(ctx, uris, trash = false)
                    )
                } catch (x: Exception) {
                    err = err ?: x.toString(); false
                }
                if (!ok) { if (err == null) denied = true; break }
                if (e.type == OpType.MOVE) {
                    val base = ci * Actions.BATCH
                    restored += Actions.restore(ctx, chunk) { d, _ ->
                        progress = (base + d).toFloat() / items.size
                        progressText = "되돌리는 중 ${base + d} / ${items.size}"
                    }
                } else {
                    restored += uris
                }
            }
            // 이미 지워진 사진은 되돌릴 수 없으니 기록에서도 정리한다.
            val drop: Set<Uri> = restored + e.items.map { it.uri }.filter { !isAlive(it, alive) }
            History.removeItems(ctx, e.id, drop)
            history = History.load(ctx)
            busy = false
            message = buildString {
                append("${restored.size}장 되돌렸습니다.")
                if (gone > 0) append(" ${gone}장은 이미 지워져서 되돌릴 수 없습니다.")
                if (denied) append(" 허용하지 않아 중간에 멈췄습니다.")
                else if (err != null && restored.size < items.size) append(" 이유: $err")
            }
        }
    }

    fun goBack() {
        step = when (step) {
            Step.KEEP -> Step.SCAN
            Step.RULES -> Step.KEEP
            Step.PREVIEW -> Step.RULES
            Step.TRASH -> Step.PREVIEW
            Step.HISTORY -> returnStep
            else -> step
        }
    }

    BackHandler(enabled = busy) {
        message = "작업이 끝날 때까지 기다려 주세요. 지금 나가면 중간에 멈춥니다."
    }
    BackHandler(enabled = !busy && step in setOf(
        Step.KEEP, Step.RULES, Step.PREVIEW, Step.TRASH, Step.HISTORY
    )) { goBack() }

    fun openHistory() {
        if (step != Step.HISTORY) returnStep = step
        history = History.load(ctx)
        step = Step.HISTORY
    }

    Scaffold(
        topBar = {
            Column(Modifier.windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).clip(RoundedCornerShape(50)).background(Teal))
                    Spacer(Modifier.width(8.dp))
                    Text("사진자리", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp,
                        modifier = Modifier.weight(1f))
                    if (step != Step.HISTORY) {
                        TextButton(onClick = { openHistory() }, enabled = !busy) {
                            Text("기록·되돌리기", fontSize = 13.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        },
        bottomBar = {
            BottomBar(
                step = step, busy = busy,
                hint = when {
                    busy -> progressText
                    step == Step.PREVIEW -> {
                        val on = groups.filter { isOn(it) }
                        "${on.size}개 묶음 · ${on.sumOf { groupCount(it) }}장"
                    }
                    step == Step.TRASH -> {
                        val on = bins.filter { isOn(it) }
                        val n = on.sumOf { groupCount(it) }
                        if (n == 0) "선택된 항목 없음"
                        else "${n}장 · ${human(on.sumOf { groupBytes(it) })} 확보"
                    }
                    else -> ""
                },
                onBack = { goBack() },
                onNext = {
                    when (step) {
                        Step.PERMISSION -> perms.launch(
                            arrayOf(READ_PERM, Manifest.permission.ACCESS_MEDIA_LOCATION)
                        )
                        Step.SCAN -> startScan()
                        Step.KEEP -> step = Step.RULES
                        Step.RULES -> buildPreview()
                        Step.PREVIEW -> {
                            val on = groups.filter { isOn(it) }
                            val plan = on.flatMap { g ->
                                g.photos.filter { ex[it.id] != true }.map { it.uri to nameOf(g) }
                            }
                            if (plan.isEmpty()) buildBins() else runMove(plan, on.size)
                        }
                        Step.TRASH -> {
                            val uris = bins.filter { isOn(it) }
                                .flatMap { g -> g.photos.filter { ex[it.id] != true }.map { it.uri } }
                            if (uris.isEmpty()) step = Step.DONE else runTrash(uris)
                        }
                        Step.DONE -> {
                            step = Step.SCAN; groups = emptyList(); bins = emptyList()
                            movedCount = 0; moveFailed = 0; trashedCount = 0
                            madeAlbums = emptyList()
                        }
                        Step.HISTORY -> step = returnStep
                    }
                }
            )
        }
    ) { pad ->
        Column(
            Modifier.padding(pad).padding(horizontal = 16.dp).fillMaxSize()
        ) {
            if (busy) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Text(progressText, fontSize = 12.sp, color = Color.Gray)
                Spacer(Modifier.height(12.dp))
            }

            crash?.let { log ->
                Card(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFBEAE7))
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text("지난번에 앱이 꺼진 기록이 있습니다",
                            fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text("'복사'를 눌러 대화창에 붙여넣어 보내주시면 원인을 고칠 수 있습니다.",
                            fontSize = 12.sp, color = Color.Gray)
                        Text(log.lines().take(4).joinToString("\n"), fontSize = 10.sp,
                            maxLines = 4, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp))
                        Row {
                            TextButton(onClick = {
                                clipboard.setText(AnnotatedString(log))
                                message = "꺼진 기록을 복사했습니다."
                            }) { Text("복사") }
                            TextButton(onClick = { CrashLog.clear(ctx); crash = null }) { Text("지우기") }
                        }
                    }
                }
            }

            message?.let {
                Card(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(it, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { message = null }) { Text("닫기") }
                    }
                }
            }

            if (!manage && Build.VERSION.SDK_INT >= 31 &&
                (step == Step.PREVIEW || step == Step.TRASH || step == Step.HISTORY)
            ) {
                ManageMediaTip {
                    runCatching {
                        ctx.startActivity(
                            Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA,
                                Uri.parse("package:${ctx.packageName}"))
                        )
                    }.onFailure { message = "설정 화면을 열지 못했습니다." }
                }
            }

            when (step) {
                Step.PERMISSION -> Intro()
                Step.SCAN -> ScanScreen(
                    photos = photos, busy = busy, reused = reused, period = period,
                    customLabel = if (customStart != null && customEnd != null)
                        "${Media.ymd(customStart!!)} – ${Media.ymd(customEnd!! - 1)}" else null,
                    onPeriod = { p ->
                        if (p == Period.CUSTOM) showPicker = true
                        else { period = p; photos = emptyList() }
                    }
                )
                Step.KEEP -> KeepScreen(photos, keep) { keep = it }
                Step.RULES -> RulesScreen(by, radius, unit,
                    { by = it }, { radius = it }, { unit = it })
                Step.PREVIEW -> GroupList(
                    groups, ::nameOf, ::isOn, ::groupCount, null,
                    onToggle = { g -> sel[g.key] = !isOn(g) },
                    onOpen = { sheetFor = it }
                )
                Step.TRASH -> Column {
                    Text("지울 만해 보이는 사진", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "앱이 삭제하지 않습니다. 시스템 휴지통으로 보내기만 하고, 30일 안에 되돌릴 수 있습니다.",
                        fontSize = 13.sp, color = Color.Gray
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = protectFav, onCheckedChange = { on ->
                            protectFav = on
                            scope.launch { bins = Media.trashCandidates(photos, on) }
                        })
                        Spacer(Modifier.width(10.dp))
                        Text("즐겨찾기·앨범 사진은 빼기", fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    GroupList(
                        bins, { it.name }, ::isOn, ::groupCount, ::groupBytes,
                        onToggle = { g -> sel[g.key] = !isOn(g) },
                        onOpen = { sheetFor = it }
                    )
                }
                Step.DONE -> DoneScreen(
                    albums = madeAlbums,
                    moved = movedCount,
                    failed = moveFailed,
                    trashed = trashedCount
                )
                Step.HISTORY -> HistoryScreen(
                    history = history,
                    canRead = hasReadPermission(ctx),
                    busy = busy,
                    onUndo = { runUndo(it) }
                )
            }
        }
    }

    sheetFor?.let { g ->
        val editable = step == Step.PREVIEW
        PhotoSheet(
            group = g,
            title = if (editable) nameOf(g) else g.name,
            nameValue = names[g.key] ?: g.name,
            onRename = if (editable) ({ v -> names[g.key] = v }) else null,
            onMerge = if (editable && groups.size > 1) ({ mergeFrom = g }) else null,
            isExcluded = { id -> ex[id] == true },
            onToggle = { id -> ex[id] = !(ex[id] ?: false) },
            onAll = { g.photos.forEach { ex[it.id] = false } },
            onNone = { g.photos.forEach { ex[it.id] = true } },
            onClose = { sheetFor = null }
        )
    }

    mergeFrom?.let { from ->
        val base = from.photos.minOfOrNull { it.taken } ?: 0L
        val others = groups.filter { it.key != from.key }
            .sortedBy { g -> abs((g.photos.minOfOrNull { it.taken } ?: 0L) - base) }
        AlertDialog(
            onDismissRequest = { mergeFrom = null },
            confirmButton = { TextButton(onClick = { mergeFrom = null }) { Text("취소") } },
            title = { Text("'${nameOf(from)}'을(를) 어디에 합칠까요?", fontSize = 17.sp) },
            text = {
                Column {
                    Text("날짜가 가까운 묶음부터 보여줍니다.", fontSize = 12.sp, color = Color.Gray)
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(others, key = { it.key }) { g ->
                            Column(
                                Modifier.fillMaxWidth().clickable { merge(from, g) }
                                    .padding(vertical = 10.dp)
                            ) {
                                Text(nameOf(g), fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${g.photos.size}장 · ${g.detail}", fontSize = 12.sp,
                                    color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        )
    }

    if (showPicker) {
        RangePickerDialog(
            onDismiss = { showPicker = false },
            onPick = { s0, e0 ->
                customStart = utcDayToLocal(s0)
                customEnd = utcDayToLocal(e0, plusDays = 1)
                period = Period.CUSTOM
                photos = emptyList()
                showPicker = false
            }
        )
    }

    LaunchedEffect(step) {
        if (step == Step.TRASH && bins.isEmpty() && photos.isNotEmpty()) {
            bins = Media.trashCandidates(photos, protectFav)
        }
    }
}

@Composable
private fun ManageMediaTip(onOpen: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(bottom = 10.dp),
        colors = CardDefaults.cardColors(containerColor = TealSoft)
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("사진이 많으면 허용 창이 300장마다 뜹니다",
                fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text("설정에서 '미디어 관리' 권한을 켜면 허용 창 없이 바로 진행됩니다. 꺼도 앱은 그대로 쓸 수 있습니다.",
                fontSize = 12.sp, color = Color.Gray)
            TextButton(onClick = onOpen) { Text("미디어 관리 권한 켜기") }
        }
    }
}

@Composable
private fun HistoryScreen(
    history: List<HistoryEntry>,
    canRead: Boolean,
    busy: Boolean,
    onUndo: (HistoryEntry) -> Unit
) {
    val fmt = remember { SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA) }
    Column {
        Text("정리 기록", fontWeight = FontWeight.ExtraBold, fontSize = 22.sp)
        Spacer(Modifier.height(6.dp))
        Text(
            "옮긴 사진은 원래 폴더로, 휴지통으로 보낸 사진은 원래 자리로 되돌립니다. " +
                    "휴지통은 30일이 지나면 갤러리가 비워서 되돌릴 수 없습니다.",
            fontSize = 13.sp, color = Color.Gray
        )
        Spacer(Modifier.height(12.dp))
        if (!canRead) {
            Text("먼저 처음 화면에서 '권한 허용하고 시작'을 눌러주세요.",
                fontSize = 13.5f.sp, color = Warn)
        } else if (history.isEmpty()) {
            Text("되돌릴 기록이 없습니다.", fontSize = 13.5f.sp, color = Color.Gray)
        } else {
        LazyColumn(Modifier.fillMaxSize()) {
            items(history, key = { it.id }) { e ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("${e.label} · ${e.items.size}장",
                            fontWeight = FontWeight.SemiBold, fontSize = 14.5f.sp)
                        Text(fmt.format(Date(e.id)), fontSize = 12.sp, color = Color.Gray)
                    }
                    OutlinedButton(onClick = { onUndo(e) }, enabled = !busy) {
                        Text("되돌리기")
                    }
                }
                HorizontalDivider()
            }
        }
        }
    }
}

@Composable
private fun LocalContextSafe(): Context = androidx.compose.ui.platform.LocalContext.current

// ---------- 화면들 ----------

@Composable
private fun Intro() {
    Column {
        Text("갤러리 사진을 장소와 날짜로 묶습니다",
            fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, lineHeight = 30.sp)
        Spacer(Modifier.height(12.dp))
        Text(
            "사진을 읽으려면 권한이 필요합니다. 위치 권한은 사진에 저장된 촬영 장소를 " +
                    "읽는 데만 쓰이고, 지금 어디 있는지는 보지 않습니다.",
            fontSize = 14.sp, color = Color.Gray
        )
        Spacer(Modifier.height(16.dp))
        listOf(
            "앨범이나 즐겨찾기로 정리해 둔 사진은 먼저 물어봅니다",
            "옮기기 전에 어떤 사진인지 격자로 보여줍니다",
            "삭제는 하지 않습니다. 휴지통으로 모으기만 합니다"
        ).forEach {
            Row(Modifier.padding(vertical = 5.dp)) {
                Text("·  ", color = Teal, fontWeight = FontWeight.Bold)
                Text(it, fontSize = 13.5f.sp)
            }
        }
    }
}

@Composable
private fun ScanScreen(
    photos: List<Photo>,
    busy: Boolean,
    reused: Int,
    period: Period,
    customLabel: String?,
    onPeriod: (Period) -> Unit
) {
    Column {
        Text(
            if (photos.isEmpty()) "갤러리를 훑어봅니다" else "${photos.size}장을 찾았습니다",
            fontWeight = FontWeight.ExtraBold, fontSize = 22.sp
        )
        Spacer(Modifier.height(14.dp))
        Text("정리할 기간", fontSize = 12.5f.sp,
            fontWeight = FontWeight.SemiBold, color = Color.Gray)
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Period.entries.forEach { p ->
                FilterChip(
                    selected = period == p,
                    onClick = { if (!busy) onPeriod(p) },
                    label = { Text(if (p == Period.CUSTOM && customLabel != null) customLabel else p.label) }
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        if (photos.isEmpty()) {
            Text("처음에는 오래 걸립니다. 한 번 읽은 사진은 기억해 두어서 다음부터는 새 사진만 읽습니다. " +
                    "처음 써보실 때는 '최근 1개월'처럼 짧은 기간으로 시험해 보세요.",
                fontSize = 13.5f.sp, color = Color.Gray)
        } else {
            val gps = photos.count { it.lat != null }
            StatRow("위치 정보가 있는 사진", "${gps}장")
            StatRow("스크린샷", "${photos.count { it.isScreenshot }}장")
            StatRow("앨범에 들어 있음", "${photos.count { it.inAlbum }}장")
            StatRow("즐겨찾기", "${photos.count { it.isFavorite }}장")
            StatRow("전체 용량", human(photos.sumOf { it.size }))
            if (reused > 0) StatRow("기억해 둔 정보로 건너뜀", "${reused}장")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RangePickerDialog(onDismiss: () -> Unit, onPick: (Long, Long) -> Unit) {
    val st = rememberDateRangePickerState()
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = st.selectedStartDateMillis != null,
                onClick = {
                    val s0 = st.selectedStartDateMillis ?: return@TextButton
                    onPick(s0, st.selectedEndDateMillis ?: s0)
                }
            ) { Text("확인") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } }
    ) {
        DateRangePicker(state = st, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 13.5f.sp, color = Color.Gray)
        Text(value, fontSize = 13.5f.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun KeepScreen(photos: List<Photo>, keep: KeepMode, onPick: (KeepMode) -> Unit) {
    val already = photos.count { it.inAlbum || it.isFavorite }
    Column {
        Text("이미 정리해 둔 사진은 어떻게 할까요?",
            fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, lineHeight = 30.sp)
        Spacer(Modifier.height(8.dp))
        Text("앨범에 넣어두었거나 즐겨찾기로 표시한 사진이 ${already}장 있습니다.",
            fontSize = 13.5f.sp, color = Color.Gray)
        Spacer(Modifier.height(14.dp))
        Choice("그대로 두기", "앨범과 즐겨찾기 사진은 건드리지 않습니다.",
            keep == KeepMode.ALL) { onPick(KeepMode.ALL) }
        Choice("즐겨찾기만 지키기", "앨범에 든 사진도 다시 나눕니다.",
            keep == KeepMode.FAVORITE_ONLY) { onPick(KeepMode.FAVORITE_ONLY) }
        Choice("처음부터 전부 다시", "모든 사진을 새 기준으로 나눕니다.",
            keep == KeepMode.NONE) { onPick(KeepMode.NONE) }
    }
}

@Composable
private fun RulesScreen(
    by: SplitBy, radius: Int, unit: DateUnit,
    onBy: (SplitBy) -> Unit, onRadius: (Int) -> Unit, onUnit: (DateUnit) -> Unit
) {
    Column {
        Text("무엇을 기준으로 나눌까요?",
            fontWeight = FontWeight.ExtraBold, fontSize = 22.sp)
        Spacer(Modifier.height(14.dp))
        Choice("장소 + 날짜", "같은 장소에서 같은 시기에 찍은 사진끼리 묶입니다.",
            by == SplitBy.PLACE_AND_DATE) { onBy(SplitBy.PLACE_AND_DATE) }
        Choice("장소만", "한 장소의 사진이 몇 년치든 한 묶음이 됩니다.",
            by == SplitBy.PLACE) { onBy(SplitBy.PLACE) }
        Choice("날짜만", "위치 정보가 없는 사진이 많을 때 씁니다.",
            by == SplitBy.DATE) { onBy(SplitBy.DATE) }

        if (by != SplitBy.DATE) {
            Spacer(Modifier.height(16.dp))
            Text("같은 장소로 볼 범위", fontSize = 12.5f.sp,
                fontWeight = FontWeight.SemiBold, color = Color.Gray)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(100, 300, 500, 1000).forEach { r ->
                    FilterChip(selected = radius == r, onClick = { onRadius(r) },
                        label = { Text(if (r >= 1000) "1km" else "${r}m") })
                }
            }
        }
        if (by != SplitBy.PLACE) {
            Spacer(Modifier.height(16.dp))
            Text("날짜 묶는 단위", fontSize = 12.5f.sp,
                fontWeight = FontWeight.SemiBold, color = Color.Gray)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(unit == DateUnit.DAY, { onUnit(DateUnit.DAY) }, { Text("하루") })
                FilterChip(unit == DateUnit.TRIP, { onUnit(DateUnit.TRIP) }, { Text("이어진 날") })
                FilterChip(unit == DateUnit.MONTH, { onUnit(DateUnit.MONTH) }, { Text("한 달") })
            }
        }
    }
}

@Composable
private fun Choice(title: String, desc: String, on: Boolean, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(bottom = 9.dp).clickable { onClick() },
        colors = CardDefaults.cardColors(
            containerColor = if (on) TealSoft else MaterialTheme.colorScheme.surface
        )
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = on, onClick = onClick)
            Spacer(Modifier.width(6.dp))
            Column {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.5f.sp)
                Text(desc, fontSize = 12.5f.sp, color = Color.Gray)
            }
        }
    }
}

@Composable
private fun GroupList(
    groups: List<Group>,
    nameOf: (Group) -> String,
    isOn: (Group) -> Boolean,
    count: (Group) -> Int,
    bytes: ((Group) -> Long)?,
    onToggle: (Group) -> Unit,
    onOpen: (Group) -> Unit
) {
    if (groups.isEmpty()) {
        Text("해당하는 사진이 없습니다.", fontSize = 13.5f.sp, color = Color.Gray)
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(groups, key = { it.key }) { g ->
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(g) }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = isOn(g), onCheckedChange = { onToggle(g) })
                Column(Modifier.weight(1f).alpha(if (isOn(g)) 1f else 0.5f)) {
                    Text(nameOf(g), fontWeight = FontWeight.SemiBold, fontSize = 14.5f.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(g.detail, fontSize = 12.sp, color = Color.Gray,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(5.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        g.photos.take(4).forEach { p ->
                            AsyncImage(
                                model = p.uri, contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(30.dp).clip(RoundedCornerShape(4.dp))
                            )
                        }
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${count(g)}장", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    bytes?.let {
                        Text(human(it(g)), fontSize = 11.5f.sp, color = Color.Gray)
                    }
                }
                Text("  ›", color = Color.Gray)
            }
            HorizontalDivider()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhotoSheet(
    group: Group,
    title: String,
    nameValue: String,
    onRename: ((String) -> Unit)?,
    onMerge: (() -> Unit)?,
    isExcluded: (Long) -> Boolean,
    onToggle: (Long) -> Unit,
    onAll: () -> Unit,
    onNone: () -> Unit,
    onClose: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.fillMaxWidth().heightIn(max = 620.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${group.photos.count { !isExcluded(it.id) }}장 선택 · 전체 ${group.photos.size}장",
                        fontSize = 12.sp, color = Color.Gray
                    )
                }
                TextButton(onClick = onAll) { Text("전체 선택") }
                TextButton(onClick = onNone) { Text("전체 해제") }
            }
            if (onRename != null) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = nameValue,
                        onValueChange = onRename,
                        singleLine = true,
                        label = { Text("앨범 이름") },
                        modifier = Modifier.weight(1f)
                    )
                    if (onMerge != null) {
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = onMerge) { Text("합치기") }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(76.dp),
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(group.photos, key = { it.id }) { p ->
                    val off = isExcluded(p.id)
                    Box(
                        Modifier.aspectRatio(1f).clip(RoundedCornerShape(6.dp))
                            .clickable { onToggle(p.id) }
                    ) {
                        AsyncImage(
                            model = p.uri, contentDescription = p.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().alpha(if (off) 0.3f else 1f)
                        )
                        Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                            Checkbox(checked = !off, onCheckedChange = { onToggle(p.id) },
                                modifier = Modifier.size(20.dp))
                        }
                        Text(
                            Media.ymd(p.taken),
                            color = Color.White, fontSize = 9.sp,
                            modifier = Modifier.align(Alignment.BottomStart)
                                .background(Color(0x66000000)).padding(horizontal = 3.dp)
                        )
                    }
                }
            }
            Button(
                onClick = onClose,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Teal)
            ) { Text("확인") }
        }
    }
}

@Composable
private fun DoneScreen(albums: List<String>, moved: Int, failed: Int, trashed: Int) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text("정리했습니다", fontWeight = FontWeight.ExtraBold, fontSize = 22.sp)
            Spacer(Modifier.height(12.dp))
            StatRow("새로 만든 앨범", "${albums.size}개")
            StatRow("옮긴 사진", "${moved}장")
            if (failed > 0) StatRow("못 옮긴 사진", "${failed}장")
            StatRow("휴지통으로 보냄", "${trashed}장")
            Spacer(Modifier.height(14.dp))
            Text(
                "갤러리 → 앨범에서 아래 이름으로 찾으세요. 바로 안 보이면 앨범 목록의 " +
                        "'모두 보기'(또는 '기타 앨범')를 눌러보세요. " +
                        "마음에 들지 않으면 위쪽 '기록·되돌리기'에서 원래대로 돌릴 수 있습니다.",
                fontSize = 13.sp, color = Color.Gray
            )
            if (albums.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text("만든 앨범", fontSize = 12.5f.sp,
                    fontWeight = FontWeight.SemiBold, color = Color.Gray)
            }
        }
        items(albums) { a ->
            Text("·  $a", fontSize = 13.5f.sp, modifier = Modifier.padding(vertical = 5.dp))
        }
        item {
            Spacer(Modifier.height(10.dp))
            Text("파일 위치: 내 파일 → 내장 저장공간 → ${Actions.ALBUM_ROOT}",
                fontSize = 11.5f.sp, color = Color.Gray)
        }
    }
}

@Composable
private fun BottomBar(
    step: Step, busy: Boolean, hint: String,
    onBack: () -> Unit, onNext: () -> Unit
) {
    Surface(shadowElevation = 8.dp) {
        Column(
            Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            if (hint.isNotEmpty()) {
                Text(hint, fontSize = 12.sp, color = Color.Gray,
                    modifier = Modifier.align(Alignment.CenterHorizontally))
                Spacer(Modifier.height(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (step != Step.PERMISSION && step != Step.SCAN && step != Step.DONE &&
                    step != Step.HISTORY
                ) {
                    OutlinedButton(onClick = onBack, enabled = !busy) { Text("뒤로") }
                }
                Button(
                    onClick = onNext, enabled = !busy,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (step == Step.TRASH) Warn else Teal
                    )
                ) {
                    Text(
                        when (step) {
                            Step.PERMISSION -> "권한 허용하고 시작"
                            Step.SCAN -> "갤러리 훑어보기"
                            Step.KEEP -> "다음"
                            Step.RULES -> "이렇게 묶어보기"
                            Step.PREVIEW -> "이대로 앨범 만들기"
                            Step.TRASH -> "휴지통으로 보내기"
                            Step.DONE -> "처음으로"
                            Step.HISTORY -> "닫기"
                        }
                    )
                }
            }
        }
    }
}

private fun human(bytes: Long): String {
    val mb = bytes / 1024.0 / 1024.0
    return if (mb >= 1024) String.format("%.1fGB", mb / 1024) else String.format("%.0fMB", mb)
}
