package kr.jti.sajinjari

import android.Manifest
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

private val Teal = Color(0xFF0F6E6A)
private val TealSoft = Color(0xFFE2EFEE)
private val Warn = Color(0xFF9D3B2F)

enum class Step { PERMISSION, SCAN, KEEP, RULES, PREVIEW, TRASH, DONE }
private enum class Pending { NONE, MOVE, TRASH }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Teal)) {
                App()
            }
        }
    }
}

@Composable
private fun App() {
    val ctx = LocalContextSafe()
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf(Step.PERMISSION) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }

    var photos by remember { mutableStateOf<List<Photo>>(emptyList()) }
    var groups by remember { mutableStateOf<List<Group>>(emptyList()) }
    var bins by remember { mutableStateOf<List<Group>>(emptyList()) }

    var keep by remember { mutableStateOf(KeepMode.ALL) }
    var by by remember { mutableStateOf(SplitBy.PLACE_AND_DATE) }
    var radius by remember { mutableIntStateOf(300) }
    var unit by remember { mutableStateOf(DateUnit.TRIP) }
    var protectFav by remember { mutableStateOf(true) }

    val sel = remember { mutableStateMapOf<String, Boolean>() }
    val ex = remember { mutableStateMapOf<Long, Boolean>() }
    var sheetFor by remember { mutableStateOf<Group?>(null) }

    var movedCount by remember { mutableIntStateOf(0) }
    var trashedCount by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf(Pending.NONE) }
    var movePlan by remember { mutableStateOf<List<Pair<Uri, String>>>(emptyList()) }
    var trashPlan by remember { mutableStateOf<List<Uri>>(emptyList()) }

    fun groupCount(g: Group) = g.photos.count { ex[it.id] != true }
    fun groupBytes(g: Group) = g.photos.filter { ex[it.id] != true }.sumOf { it.size }
    fun isOn(g: Group) = sel[g.key] ?: g.selected

    val consent = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val ok = result.resultCode == android.app.Activity.RESULT_OK
        when (pending) {
            Pending.MOVE -> {
                if (ok) {
                    busy = true
                    scope.launch {
                        movedCount = Actions.applyMove(ctx, movePlan) { d, t ->
                            progress = if (t == 0) 1f else d.toFloat() / t
                            progressText = "옮기는 중 $d / $t"
                        }
                        busy = false
                        step = Step.TRASH
                    }
                } else message = "권한을 허용하지 않아 옮기지 않았습니다."
            }
            Pending.TRASH -> {
                if (ok) {
                    trashedCount = trashPlan.size
                    step = Step.DONE
                } else message = "권한을 허용하지 않아 휴지통으로 보내지 않았습니다."
            }
            Pending.NONE -> {}
        }
        pending = Pending.NONE
    }

    val perms = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted[Manifest.permission.READ_MEDIA_IMAGES] == true) step = Step.SCAN
        else message = "사진 접근을 허용해야 정리할 수 있습니다."
    }

    fun startScan() {
        busy = true
        scope.launch {
            photos = Media.scan(ctx) { p, t -> progress = p; progressText = t }
            Media.readLocations(ctx, photos) { p, t -> progress = p; progressText = t }
            Media.readHashes(ctx, photos) { p, t -> progress = p; progressText = t }
            busy = false
            step = Step.KEEP
        }
    }

    fun buildPreview() {
        busy = true
        progressText = "묶는 중"
        scope.launch {
            groups = Media.buildGroups(ctx, photos, keep, by, radius, unit)
            sel.clear(); ex.clear()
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

    Scaffold(
        topBar = {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).clip(RoundedCornerShape(50)).background(Teal))
                    Spacer(Modifier.width(8.dp))
                    Text("사진자리", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                }
                Spacer(Modifier.height(12.dp))
            }
        },
        bottomBar = {
            BottomBar(
                step = step, busy = busy,
                hint = when (step) {
                    Step.PREVIEW -> {
                        val on = groups.filter { isOn(it) }
                        "${on.size}개 묶음 · ${on.sumOf { groupCount(it) }}장"
                    }
                    Step.TRASH -> {
                        val on = bins.filter { isOn(it) }
                        val n = on.sumOf { groupCount(it) }
                        if (n == 0) "선택된 항목 없음"
                        else "${n}장 · ${human(on.sumOf { groupBytes(it) })} 확보"
                    }
                    else -> progressText.takeIf { busy } ?: ""
                },
                onBack = {
                    step = when (step) {
                        Step.KEEP -> Step.SCAN
                        Step.RULES -> Step.KEEP
                        Step.PREVIEW -> Step.RULES
                        Step.TRASH -> Step.PREVIEW
                        else -> step
                    }
                },
                onNext = {
                    when (step) {
                        Step.PERMISSION -> perms.launch(
                            arrayOf(
                                Manifest.permission.READ_MEDIA_IMAGES,
                                Manifest.permission.ACCESS_MEDIA_LOCATION
                            )
                        )
                        Step.SCAN -> startScan()
                        Step.KEEP -> step = Step.RULES
                        Step.RULES -> buildPreview()
                        Step.PREVIEW -> {
                            val plan = groups.filter { isOn(it) }.flatMap { g ->
                                g.photos.filter { ex[it.id] != true }.map { it.uri to g.name }
                            }
                            if (plan.isEmpty()) { buildBins() } else {
                                movePlan = plan
                                pending = Pending.MOVE
                                runCatching {
                                    consent.launch(
                                        IntentSenderRequest.Builder(
                                            Actions.writeRequest(ctx, plan.map { it.first })
                                        ).build()
                                    )
                                }.onFailure { message = "권한 창을 열지 못했습니다: ${it.message}" }
                            }
                        }
                        Step.TRASH -> {
                            val uris = bins.filter { isOn(it) }
                                .flatMap { g -> g.photos.filter { ex[it.id] != true }.map { it.uri } }
                            if (uris.isEmpty()) step = Step.DONE
                            else {
                                trashPlan = uris
                                pending = Pending.TRASH
                                runCatching {
                                    consent.launch(
                                        IntentSenderRequest.Builder(
                                            Actions.trashRequest(ctx, uris)
                                        ).build()
                                    )
                                }.onFailure { message = "권한 창을 열지 못했습니다: ${it.message}" }
                            }
                        }
                        Step.DONE -> {
                            step = Step.SCAN; groups = emptyList(); bins = emptyList()
                        }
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

            message?.let {
                Card(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(it, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { message = null }) { Text("닫기") }
                    }
                }
            }

            when (step) {
                Step.PERMISSION -> Intro()
                Step.SCAN -> ScanScreen(photos, busy)
                Step.KEEP -> KeepScreen(photos, keep) { keep = it }
                Step.RULES -> RulesScreen(by, radius, unit,
                    { by = it }, { radius = it }, { unit = it })
                Step.PREVIEW -> GroupList(
                    groups, ::isOn, ::groupCount, null,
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
                        bins, ::isOn, ::groupCount, ::groupBytes,
                        onToggle = { g -> sel[g.key] = !isOn(g) },
                        onOpen = { sheetFor = it }
                    )
                }
                Step.DONE -> DoneScreen(
                    albums = groups.count { isOn(it) },
                    moved = movedCount,
                    trashed = trashedCount
                )
            }
        }
    }

    sheetFor?.let { g ->
        PhotoSheet(
            group = g,
            isExcluded = { id -> ex[id] == true },
            onToggle = { id -> ex[id] = !(ex[id] ?: false) },
            onAll = { g.photos.forEach { ex[it.id] = false } },
            onNone = { g.photos.forEach { ex[it.id] = true } },
            onClose = { sheetFor = null }
        )
    }

    LaunchedEffect(step) {
        if (step == Step.TRASH && bins.isEmpty() && photos.isNotEmpty()) {
            bins = Media.trashCandidates(photos, protectFav)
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
private fun ScanScreen(photos: List<Photo>, busy: Boolean) {
    Column {
        Text(
            if (photos.isEmpty()) "갤러리를 훑어봅니다" else "${photos.size}장을 찾았습니다",
            fontWeight = FontWeight.ExtraBold, fontSize = 22.sp
        )
        Spacer(Modifier.height(10.dp))
        if (photos.isEmpty()) {
            Text("사진 수에 따라 몇 분 걸립니다. 위치와 비슷한 사진까지 함께 읽습니다.",
                fontSize = 13.5f.sp, color = Color.Gray)
        } else {
            val gps = photos.count { it.lat != null }
            StatRow("위치 정보가 있는 사진", "${gps}장")
            StatRow("스크린샷", "${photos.count { it.isScreenshot }}장")
            StatRow("앨범에 들어 있음", "${photos.count { it.inAlbum }}장")
            StatRow("즐겨찾기", "${photos.count { it.isFavorite }}장")
            StatRow("전체 용량", human(photos.sumOf { it.size }))
        }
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
                    Text(g.name, fontWeight = FontWeight.SemiBold, fontSize = 14.5f.sp,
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
                    Text(group.name, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "${group.photos.count { !isExcluded(it.id) }}장 선택 · 전체 ${group.photos.size}장",
                        fontSize = 12.sp, color = Color.Gray
                    )
                }
                TextButton(onClick = onAll) { Text("전체 선택") }
                TextButton(onClick = onNone) { Text("전체 해제") }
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
private fun DoneScreen(albums: Int, moved: Int, trashed: Int) {
    Column {
        Text("정리했습니다", fontWeight = FontWeight.ExtraBold, fontSize = 22.sp)
        Spacer(Modifier.height(12.dp))
        StatRow("새로 만든 앨범", "${albums}개")
        StatRow("옮긴 사진", "${moved}장")
        StatRow("휴지통으로 보냄", "${trashed}장")
        Spacer(Modifier.height(14.dp))
        Text(
            "앨범은 갤러리의 ${Actions.ALBUM_ROOT} 아래에 있습니다. " +
                    "휴지통은 갤러리 앱의 휴지통에서 확인하고 직접 비우시면 됩니다.",
            fontSize = 13.sp, color = Color.Gray
        )
    }
}

@Composable
private fun BottomBar(
    step: Step, busy: Boolean, hint: String,
    onBack: () -> Unit, onNext: () -> Unit
) {
    Surface(shadowElevation = 8.dp) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (hint.isNotEmpty()) {
                Text(hint, fontSize = 12.sp, color = Color.Gray,
                    modifier = Modifier.align(Alignment.CenterHorizontally))
                Spacer(Modifier.height(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (step != Step.PERMISSION && step != Step.SCAN && step != Step.DONE) {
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
