package com.stockflow.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.stockflow.app.data.QuotaSettings
import com.stockflow.app.data.local.CategoryEntity
import com.stockflow.app.data.local.DiscrepancyEntity
import com.stockflow.app.data.local.ProductStock
import com.stockflow.app.data.local.StockMovementEntity
import com.stockflow.app.data.sync.SyncPhase
import com.stockflow.app.data.sync.SyncStatus
import com.stockflow.app.domain.MovementKind
import com.stockflow.app.domain.MovementType
import com.stockflow.app.domain.StockMode
import com.stockflow.app.domain.StockRules
import com.stockflow.app.domain.SyncState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TR = Locale.forLanguageTag("tr-TR")
private val Card = RoundedCornerShape(10.dp)

@Composable
fun StockFlowApp(vm: StockViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val syncStatus by vm.syncStatus.collectAsStateWithLifecycle()
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val snackbar = remember { SnackbarHostState() }
    var showProductForm by rememberSaveable { mutableStateOf(false) }
    var showCategoryForm by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(message, showProductForm, showCategoryForm) {
        if (message != null && !showProductForm && !showCategoryForm) {
            snackbar.showSnackbar(message!!)
            vm.clearMessage()
        }
    }

    NightTheme {
        Scaffold(
            containerColor = Night.Ground,
            snackbarHost = { SnackbarHost(snackbar) { Snackbar(it, containerColor = Night.Raised, contentColor = Night.Text) } },
            bottomBar = {
                if (route != "product/{productId}") {
                    BottomTabs(route, state.discrepancies.map { it.productId }.distinct().size) { target ->
                        nav.navigate(target) { popUpTo("products"); launchSingleTop = true }
                    }
                }
            },
        ) { padding ->
            NavHost(navController = nav, startDestination = "products", modifier = Modifier.padding(padding)) {
                composable("products") {
                    ProductsScreen(state, syncStatus, onSync = vm::syncNow, onAdd = {
                        vm.clearMessage(); editId = null; showProductForm = true
                    }, onOpen = { nav.navigate("product/$it") })
                }
                composable("discrepancies") {
                    DiscrepanciesScreen(state, busy, onCount = vm::count)
                }
                composable("categories") {
                    CategoriesScreen(state, onAdd = { vm.clearMessage(); showCategoryForm = true })
                }
                composable("product/{productId}") { entry ->
                    val productId = entry.arguments?.getString("productId").orEmpty()
                    val product = state.products.firstOrNull { it.id == productId }
                    if (product == null) {
                        Text(if (state.loading) "Yükleniyor…" else "Ürün bulunamadı.", Modifier.padding(24.dp))
                    } else {
                        ProductScreen(product, state.movements.filter { it.productId == productId }, busy,
                            onBack = { nav.popBackStack() },
                            onEdit = { vm.clearMessage(); editId = productId; showProductForm = true },
                            onMovement = { type, kind, quantity, note, onSuccess ->
                                vm.recordMovement(productId, type, kind, quantity, note, onSuccess)
                            })
                    }
                }
            }
        }
        if (showProductForm) {
            val product = state.products.firstOrNull { it.id == editId }
            ProductForm(product, state.categories, busy, message,
                onDismiss = { if (!busy) { showProductForm = false; vm.clearMessage() } },
                onSave = { name, categoryId, settings ->
                    vm.saveProduct(editId, name, categoryId, settings) { showProductForm = false; vm.clearMessage() }
                })
        }
        if (showCategoryForm) {
            var name by rememberSaveable { mutableStateOf("") }
            AlertDialog(
                containerColor = Night.Panel,
                onDismissRequest = { if (!busy) { showCategoryForm = false; vm.clearMessage() } },
                title = { Text("Yeni kategori", style = MaterialTheme.typography.headlineSmall) },
                text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Field(name, { name = it }, "Kategori adı", !busy)
                    ErrorText(message)
                } },
                confirmButton = { PrimaryButton(if (busy) "Kaydediliyor…" else "Kaydet", !busy) {
                    vm.createCategory(name) { showCategoryForm = false; vm.clearMessage() }
                } },
                dismissButton = { TextButton(enabled = !busy, onClick = { showCategoryForm = false; vm.clearMessage() }) {
                    Text("Vazgeç", color = Night.Muted)
                } },
            )
        }
    }
}

// ---------- Products ----------

@Composable
private fun ProductsScreen(
    state: StockUiState,
    syncStatus: SyncStatus,
    onSync: () -> Unit,
    onAdd: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val pending = state.products.sumOf { it.pendingCount }
    LazyColumn(contentPadding = PaddingValues(16.dp, 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text("STOCKFLOW", style = MaterialTheme.typography.labelSmall, color = Night.Faint)
                    Text("Ürünler", style = MaterialTheme.typography.headlineMedium)
                }
                SyncDot(syncStatus.phase, pending)
            }
        }
        item { SyncBanner(syncStatus, pending, onSync) }
        item { ErrorText(state.readError) }
        if (state.loading) item { CircularProgressIndicator(color = Night.Signal) }
        if (!state.loading && state.products.isEmpty() && state.readError == null) {
            item { Text("İlk ürününü ekle. Ardından stok girişi yaparak başlayabilirsin.", color = Night.Muted) }
        }
        items(state.products, key = { it.id }) { product -> ProductCard(product) { onOpen(product.id) } }
        item {
            PrimaryButton("+ Ürün ekle", !state.loading && state.readError == null,
                Modifier.fillMaxWidth().padding(top = 6.dp), onAdd)
        }
    }
}

@Composable
private fun ProductCard(product: ProductStock, onClick: () -> Unit) {
    val q = QuotaView(product)
    Column(
        Modifier.fillMaxWidth().clip(Card).background(Night.Panel).clickable(onClick = onClick).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(product.name, style = MaterialTheme.typography.titleMedium)
                Text(product.categoryName ?: "Kategorisiz", style = MaterialTheme.typography.bodySmall, color = Night.Faint)
            }
            Text(grouped(q.shown), style = numberStyle(30, if (q.alarm) Night.Alarm else Night.Text))
        }
        StockBar(q)
        Text(q.line, style = MaterialTheme.typography.labelMedium, color = if (q.alarm) Night.Alarm else Night.Muted)
    }
}

/** Orange = left in MY quota, grey = stock nobody holds. Other devices' quotas stay dark. */
@Composable
private fun StockBar(q: QuotaView) {
    Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Night.Raised)) {
        if (q.mineFraction > 0f) Box(Modifier.weight(q.mineFraction).fillMaxHeight().background(Night.Signal))
        if (q.freeFraction > 0f) Box(Modifier.weight(q.freeFraction).fillMaxHeight().background(Night.Free))
        val rest = 1f - q.mineFraction - q.freeFraction
        if (rest > 0.001f) Spacer(Modifier.weight(rest))
    }
}

/** Everything the screens say about one product's quota, worked out in one place. */
private class QuotaView(p: ProductStock, now: Long = System.currentTimeMillis()) {
    val shown = p.serverStock ?: p.stock
    val left = (p.quota - p.quotaUsed).coerceAtLeast(0)
    private val leaseLeft = p.quotaExpiresAt?.let { it - now }
    // The threshold only holds for the hours the manager set. Past that, nothing is promised.
    private val stale = p.refreshedAt != null && now - p.refreshedAt > p.offlineHours * StockRules.HOUR_MS
    val reserve = p.serverStock?.let { (it * p.reservePct + 99) / 100 } ?: 0
    val alarm = p.openDiscrepancies > 0
    private val quotaMode = p.mode == StockMode.QUOTA
    val mineFraction = if (quotaMode && shown > 0) (left.toFloat() / shown).coerceIn(0f, 1f) else 0f
    val freeFraction = when {
        shown <= 0 -> 0f
        quotaMode -> (reserve.toFloat() / shown).coerceIn(0f, 1f - mineFraction)
        else -> 1f
    }
    val line = when {
        alarm -> "SAYIM GEREKLİ · ${p.openDiscrepancies} uyuşmazlık"
        p.mode == null -> if (p.serverStock == null) "Sunucuya henüz gönderilmedi" else "Kota bilgisi ilk eşitlemede gelir"
        quotaMode && (leaseLeft == null || leaseLeft <= 0) -> "KOTA SÜRESİ DOLDU · satış için eşitle"
        quotaMode -> "KOTA  bana $left · rezerv $reserve · ${duration(leaseLeft!!)}"
        stale -> "SERBEST · ${p.offlineHours} sa geçti, garanti yok"
        else -> "SERBEST  eşik ${grouped(p.threshold ?: 0)}"
    }
}

// ---------- Product detail ----------

@Composable
private fun ProductScreen(
    product: ProductStock,
    movements: List<StockMovementEntity>,
    busy: Boolean,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onMovement: (MovementType, MovementKind, String, String, () -> Unit) -> Unit,
) {
    val q = QuotaView(product)
    val quotaMode = product.mode == StockMode.QUOTA
    var type by rememberSaveable(product.id) { mutableStateOf(MovementType.OUT) }
    var kind by rememberSaveable(product.id) { mutableStateOf(MovementKind.STANDARD) }
    var quantity by rememberSaveable(product.id) { mutableStateOf("") }
    var note by rememberSaveable(product.id) { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.imePadding()) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("‹ Geri", color = Night.Muted) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onEdit, enabled = !busy) { Text("Düzenle · ayarlar", color = Night.Signal) }
            }
        }
        item {
            Column {
                Text(product.name, style = MaterialTheme.typography.headlineMedium)
                Text(product.categoryName ?: "Kategorisiz", color = Night.Faint)
            }
        }
        item {
            Column(Modifier.fillMaxWidth().clip(Card).background(Night.Panel).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row {
                    Figure("SUNUCU", product.serverStock?.let(::grouped) ?: "—", Modifier.weight(1f), big = true)
                    // This phone's own ledger: what it recorded itself. Other devices and counts change only the server number.
                    Figure("CİHAZ DEFTERİ", grouped(product.stock), Modifier.weight(1f), big = true)
                }
                StockBar(q)
                Row {
                    Figure("KOTAM", if (quotaMode) "${q.left}/${product.quota}" else "—", Modifier.weight(1f), color = Night.Signal)
                    Figure("REZERV", if (quotaMode) grouped(q.reserve) else "—", Modifier.weight(1f))
                    Figure("EŞİK", product.threshold?.let(::grouped) ?: "—", Modifier.weight(1f))
                }
                Text(q.line, style = MaterialTheme.typography.labelMedium, color = if (q.alarm) Night.Alarm else Night.Muted)
                if (product.pendingCount > 0) {
                    Text("${product.pendingCount} hareket sunucuya gönderilmeyi bekliyor.",
                        style = MaterialTheme.typography.bodySmall, color = Night.Signal)
                }
            }
        }
        item { SectionTitle("Yeni hareket") }
        item { Segmented(listOf("Çıkış" to MovementType.OUT, "Giriş" to MovementType.IN), type, !busy) { type = it } }
        if (type == MovementType.OUT) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    KindOption("Satış / söz", "Müşteriye söz verildi. Stok yetmezse sunucu reddedebilir; kotan içindeyse reddedilmez.",
                        kind == MovementKind.STANDARD, !busy) { kind = MovementKind.STANDARD }
                    KindOption("Fiziksel çıkış", "Mal raftan çıktı. Asla reddedilmez; kayıtta eksik varsa sayım istenir.",
                        kind == MovementKind.PHYSICAL, !busy) { kind = MovementKind.PHYSICAL }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(quantity, { quantity = it }, "Adet", !busy, Modifier.weight(1f), number = true)
                Field(note, { note = it }, "Açıklama", !busy, Modifier.weight(2f))
            }
        }
        item {
            PrimaryButton(if (busy) "Kaydediliyor…" else "Kaydet", !busy, Modifier.fillMaxWidth()) {
                val k = if (type == MovementType.IN) MovementKind.STANDARD else kind
                onMovement(type, k, quantity, note) { quantity = ""; note = "" }
            }
        }
        item { SectionTitle("Geçmiş") }
        if (movements.isEmpty()) item { Text("Henüz hareket yok.", color = Night.Muted) }
        items(movements, key = { it.id }) { MovementRow(it) }
    }
}

@Composable
private fun MovementRow(m: StockMovementEntity) {
    val (status, color) = when (m.syncState) {
        SyncState.PENDING -> "BEKLİYOR" to Night.Signal
        SyncState.SYNCED -> "ONAYLANDI" to Night.Ok
        SyncState.REJECTED -> "REDDEDİLDİ" to Night.Alarm
        SyncState.DISCREPANCY -> "UYUŞMAZLIK" to Night.Alarm
    }
    val kindText = when (m.kind) {
        MovementKind.STANDARD -> if (m.type == MovementType.IN) "Giriş" else "Satış / söz"
        MovementKind.PHYSICAL -> "Fiziksel çıkış"
        MovementKind.COUNT -> "Sayım düzeltmesi"
    }
    Row(Modifier.fillMaxWidth().clip(Card).background(Night.Panel).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("${if (m.type == MovementType.IN) "+" else "−"}${grouped(m.quantity)}",
            style = numberStyle(22, if (m.type == MovementType.IN) Night.Ok else Night.Text),
            modifier = Modifier.width(92.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(kindText, style = MaterialTheme.typography.titleSmall)
            if (m.note.isNotBlank() && m.kind != MovementKind.COUNT) Text(m.note, style = MaterialTheme.typography.bodySmall, color = Night.Muted)
            Text(formatDate(m.createdAt), style = MaterialTheme.typography.labelMedium, color = Night.Faint)
            Text(status, style = MaterialTheme.typography.labelMedium, color = color)
            m.rejectionReason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = color) }
        }
    }
}

// ---------- Discrepancies ----------

@Composable
private fun DiscrepanciesScreen(state: StockUiState, busy: Boolean, onCount: (String, String, () -> Unit) -> Unit) {
    // One count per product closes all of its discrepancies.
    val byProduct = state.discrepancies.groupBy { it.productId }.entries.toList()
    LazyColumn(contentPadding = PaddingValues(16.dp, 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column {
                Text("SAYIM", style = MaterialTheme.typography.labelSmall, color = Night.Faint)
                Text("Uyuşmazlıklar", style = MaterialTheme.typography.headlineMedium)
            }
        }
        item {
            Text("Fiziksel çıkış kayıttaki stoktan fazlaysa burada açılır. Rafı say, bulduğun adedi gir: " +
                "sunucu stoğu bu sayıya eşitler ve farkı \"Sayım düzeltmesi\" olarak kaydeder. İnternet gerekir.",
                style = MaterialTheme.typography.bodyMedium, color = Night.Muted)
        }
        if (byProduct.isEmpty()) item {
            Text("Açık uyuşmazlık yok.", Modifier.fillMaxWidth().clip(Card).background(Night.Panel).padding(16.dp),
                color = Night.Ok)
        }
        items(byProduct, key = { it.key }) { (productId, list) ->
            DiscrepancyCard(state.products.firstOrNull { it.id == productId }, list, busy) { counted, done ->
                onCount(productId, counted, done)
            }
        }
    }
}

@Composable
private fun DiscrepancyCard(
    product: ProductStock?, list: List<DiscrepancyEntity>, busy: Boolean,
    onCount: (String, () -> Unit) -> Unit,
) {
    var counted by rememberSaveable(list.first().productId) { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().clip(Card).background(Night.Panel).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(product?.name ?: "Ürün", style = MaterialTheme.typography.titleMedium)
                Text("Kayıtta ${grouped(product?.serverStock ?: 0)} adet görünüyor",
                    style = MaterialTheme.typography.bodySmall, color = Night.Faint)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("−${grouped(list.sumOf { it.shortage })}", style = numberStyle(26, Night.Alarm))
                Text("EKSİK", style = MaterialTheme.typography.labelSmall, color = Night.Alarm)
            }
        }
        list.forEach {
            Text("${formatDate(it.createdAt)} · ${it.shortage} adet kayıtta yoktu",
                style = MaterialTheme.typography.labelMedium, color = Night.Muted)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(counted, { counted = it }, "Raftaki adet", !busy, Modifier.weight(1f), number = true)
            PrimaryButton(if (busy) "…" else "Sayımı kaydet", !busy) { onCount(counted) { counted = "" } }
        }
    }
}

// ---------- Categories ----------

@Composable
private fun CategoriesScreen(state: StockUiState, onAdd: () -> Unit) {
    LazyColumn(contentPadding = PaddingValues(16.dp, 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column {
                Text("GRUPLAR", style = MaterialTheme.typography.labelSmall, color = Night.Faint)
                Text("Kategoriler", style = MaterialTheme.typography.headlineMedium)
            }
        }
        item { ErrorText(state.readError) }
        if (!state.loading && state.categories.isEmpty()) item { Text("Henüz kategori eklenmedi.", color = Night.Muted) }
        items(state.categories, key = { it.id }) { category ->
            Row(Modifier.fillMaxWidth().clip(Card).background(Night.Panel).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(category.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text("${state.products.count { it.categoryId == category.id }} ürün",
                    style = MaterialTheme.typography.labelMedium, color = Night.Muted)
            }
        }
        item { PrimaryButton("+ Kategori ekle", !state.loading && state.readError == null, Modifier.fillMaxWidth(), onAdd) }
    }
}

// ---------- Product form with quota settings ----------

@Composable
private fun ProductForm(
    product: ProductStock?, categories: List<CategoryEntity>, busy: Boolean,
    error: String?, onDismiss: () -> Unit, onSave: (String, String?, QuotaSettings) -> Unit,
) {
    var name by rememberSaveable(product?.id) { mutableStateOf(product?.name.orEmpty()) }
    var categoryId by rememberSaveable(product?.id) { mutableStateOf(product?.categoryId) }
    var hours by rememberSaveable(product?.id) { mutableStateOf((product?.offlineHours ?: 2).toString()) }
    var perHour by rememberSaveable(product?.id) { mutableStateOf((product?.maxOutPerHour ?: 10).toString()) }
    var reserve by rememberSaveable(product?.id) { mutableStateOf((product?.reservePct ?: 20).toString()) }
    AlertDialog(
        containerColor = Night.Panel,
        onDismissRequest = onDismiss,
        title = { Text(if (product == null) "Yeni ürün" else "Ürünü düzenle", style = MaterialTheme.typography.headlineSmall) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Field(name, { name = it }, "Ürün adı", !busy)
            Text("KATEGORİ", style = MaterialTheme.typography.labelSmall, color = Night.Faint)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Kategorisiz", categoryId == null, !busy) { categoryId = null }
                categories.forEach { c -> Chip(c.name, categoryId == c.id, !busy) { categoryId = c.id } }
            }
            Text("KOTA AYARLARI", style = MaterialTheme.typography.labelSmall, color = Night.Faint)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(hours, { hours = it }, "Saat", !busy, Modifier.weight(1f), number = true)
                Field(perHour, { perHour = it }, "Çıkış/sa", !busy, Modifier.weight(1f), number = true)
                Field(reserve, { reserve = it }, "Rezerv %", !busy, Modifier.weight(1f), number = true)
            }
            Text("Eşik = cihaz sayısı × çıkış/saat × çevrimdışı saat. Stok eşiğin altına düşünce her cihaz eşit " +
                "bir kota alır; rezerv kimseye dağıtılmaz.", style = MaterialTheme.typography.bodySmall, color = Night.Muted)
            if (product == null) Text("Başlangıç stoğu 0. Kaydettikten sonra giriş yap.",
                style = MaterialTheme.typography.bodySmall, color = Night.Muted)
            ErrorText(error)
        } },
        confirmButton = { PrimaryButton(if (busy) "Kaydediliyor…" else "Kaydet", !busy) {
            onSave(name, categoryId, QuotaSettings(hours.trim().toIntOrNull() ?: -1,
                perHour.trim().toIntOrNull() ?: -1, reserve.trim().toIntOrNull() ?: -1))
        } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Vazgeç", color = Night.Muted) } },
    )
}

// ---------- Sync ----------

@Composable
private fun SyncDot(phase: SyncPhase, pending: Long) {
    val (text, color) = when (phase) {
        SyncPhase.OFFLINE -> "Bağlantı yok · $pending" to Night.Signal
        SyncPhase.ERROR -> "Sorun var" to Night.Alarm
        SyncPhase.RUNNING -> "Eşitleniyor" to Night.Signal
        SyncPhase.QUEUED -> "Sırada · $pending" to Night.Signal
        SyncPhase.DONE -> if (pending > 0) "Bekleyen · $pending" to Night.Signal else "Eşit" to Night.Ok
        SyncPhase.IDLE -> "Bekleyen · $pending" to Night.Muted
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
private fun SyncBanner(status: SyncStatus, pending: Long, onSync: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(Card).background(Night.Panel).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(status.message, style = MaterialTheme.typography.bodyMedium, color = Night.Text)
        Text(
            (status.lastSuccessAt?.let { "Son eşitleme ${formatDate(it)}. " } ?: "") +
                "Kayıtlar önce bu cihaza yazılır; internet gelince gönderilir. Kotan içindeki satışlar reddedilmez.",
            style = MaterialTheme.typography.bodySmall, color = Night.Muted,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$pending bekleyen hareket", style = MaterialTheme.typography.labelMedium, color = Night.Faint,
                modifier = Modifier.weight(1f))
            OutlinedButton(onClick = onSync, enabled = status.phase != SyncPhase.RUNNING,
                border = BorderStroke(1.dp, Night.Line), shape = Card) {
                Text("Şimdi eşitle", color = Night.Text)
            }
        }
    }
}

// ---------- Building blocks ----------

@Composable
private fun BottomTabs(route: String?, openDiscrepancies: Int, onGo: (String) -> Unit) {
    val tabs = listOf(
        "products" to "Ürünler",
        "discrepancies" to if (openDiscrepancies > 0) "Uyuşmazlık · $openDiscrepancies" else "Uyuşmazlık",
        "categories" to "Kategoriler",
    )
    Row(Modifier.fillMaxWidth().background(Night.Panel).navigationBarsPadding().height(60.dp)) {
        tabs.forEach { (target, label) ->
            val selected = route == target
            val alarm = target == "discrepancies" && openDiscrepancies > 0
            Box(
                Modifier.weight(1f).fillMaxHeight().selectable(selected, role = Role.Tab, onClick = { onGo(target) }),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = MaterialTheme.typography.titleSmall,
                    color = when { selected -> Night.Signal; alarm -> Night.Alarm; else -> Night.Muted })
                if (selected) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth(0.5f).height(3.dp).background(Night.Signal))
            }
        }
    }
}

@Composable
private fun Segmented(
    options: List<Pair<String, MovementType>>, selected: MovementType, enabled: Boolean,
    onPick: (MovementType) -> Unit,
) {
    Row(Modifier.fillMaxWidth().clip(Card).background(Night.Panel).padding(4.dp)) {
        options.forEach { (label, value) ->
            val on = value == selected
            Box(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(8.dp))
                .background(if (on) Night.Signal else Color.Transparent)
                .selectable(on, enabled, Role.RadioButton) { onPick(value) },
                contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) Night.Ground else Night.Muted)
            }
        }
    }
}

@Composable
private fun KindOption(title: String, body: String, selected: Boolean, enabled: Boolean, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(Card)
            .border(1.dp, if (selected) Night.Signal else Night.Line, Card)
            .selectable(selected, enabled, Role.RadioButton, onClick = onPick).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.padding(top = 3.dp).size(16.dp).border(2.dp, if (selected) Night.Signal else Night.Line, CircleShape)
            .padding(4.dp).clip(CircleShape).background(if (selected) Night.Signal else Color.Transparent))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (selected) Night.Text else Night.Muted)
            Text(body, style = MaterialTheme.typography.bodySmall, color = Night.Muted)
        }
    }
}

@Composable
private fun Figure(label: String, value: String, modifier: Modifier = Modifier, big: Boolean = false, color: Color = Night.Text) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Night.Faint)
        Text(value, style = numberStyle(if (big) 34 else 20, color))
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, enabled = enabled, label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Night.Signal, selectedLabelColor = Night.Ground))
}

@Composable
private fun Field(
    value: String, onChange: (String) -> Unit, label: String, enabled: Boolean,
    modifier: Modifier = Modifier, number: Boolean = false,
) {
    OutlinedTextField(value = value, onValueChange = onChange, enabled = enabled, singleLine = true,
        label = { Text(label) }, modifier = modifier, shape = Card,
        textStyle = if (number) numberStyle(18) else MaterialTheme.typography.bodyLarge.copy(color = Night.Text),
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Night.Signal, unfocusedBorderColor = Night.Line,
            focusedLabelColor = Night.Signal, cursorColor = Night.Signal))
}

@Composable
private fun PrimaryButton(text: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 52.dp), shape = Card,
        colors = ButtonDefaults.buttonColors(containerColor = Night.Signal, contentColor = Night.Ground)) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text.uppercase(TR), style = MaterialTheme.typography.labelSmall, color = Night.Faint,
        modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun ErrorText(message: String?) {
    if (message != null) Text(message, color = Night.Alarm, style = MaterialTheme.typography.bodyMedium)
}

private fun grouped(n: Long): String = String.format(TR, "%,d", n)

private fun duration(ms: Long): String {
    val minutes = ms / 60_000
    return if (minutes >= 60) "${minutes / 60} sa ${minutes % 60} dk" else "$minutes dk"
}

private fun formatDate(timestamp: Long): String = DateTimeFormatter
    .ofPattern("dd MMM · HH:mm", TR)
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(timestamp))
