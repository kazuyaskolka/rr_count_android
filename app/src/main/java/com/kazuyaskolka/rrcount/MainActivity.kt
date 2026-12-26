
package com.kazuyaskolka.rrcount

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Bundle
import android.util.Xml
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private data class Product(
    val id: Long,
    val name: String,
    val price: Double,
    val stock: Int,
    val categories: String,
    val active: Boolean = true
)

private data class CartLine(
    val productId: Long,
    val name: String,
    val price: Double,
    val qty: Int
)

private data class Receipt(
    val id: String,
    val date: String,
    val lines: List<CartLine>,
    val total: Double,
    val payment: String,
    val comment: String
)

private class StoreDb(context: Context) :
    SQLiteOpenHelper(context, "rr_count.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE products(" +
                "id INTEGER PRIMARY KEY, " +
                "name TEXT NOT NULL, " +
                "price REAL NOT NULL, " +
                "stock INTEGER NOT NULL, " +
                "categories TEXT, " +
                "active INTEGER NOT NULL DEFAULT 1)"
        )

        db.execSQL(
            "CREATE TABLE receipts(" +
                "id TEXT PRIMARY KEY, " +
                "date TEXT, " +
                "lines TEXT, " +
                "total REAL, " +
                "payment TEXT, " +
                "comment TEXT)"
        )
    }

    override fun onUpgrade(
        db: SQLiteDatabase,
        oldVersion: Int,
        newVersion: Int
    ) {}

    fun products(): List<Product> =
        readableDatabase.rawQuery(
            "SELECT id,name,price,stock,categories,active " +
                "FROM products ORDER BY name COLLATE NOCASE",
            null
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        Product(
                            c.getLong(0),
                            c.getString(1),
                            c.getDouble(2),
                            c.getInt(3),
                            c.getString(4) ?: "",
                            c.getInt(5) == 1
                        )
                    )
                }
            }
        }

    fun receipts(): List<Receipt> =
        readableDatabase.rawQuery(
            "SELECT id,date,lines,total,payment,comment " +
                "FROM receipts ORDER BY date DESC",
            null
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val arr = JSONArray(c.getString(2))

                    val lines = buildList {
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            add(
                                CartLine(
                                    o.getLong("id"),
                                    o.getString("name"),
                                    o.getDouble("price"),
                                    o.getInt("qty")
                                )
                            )
                        }
                    }

                    add(
                        Receipt(
                            c.getString(0),
                            c.getString(1),
                            lines,
                            c.getDouble(3),
                            c.getString(4),
                            c.getString(5) ?: ""
                        )
                    )
                }
            }
        }

    fun upsert(p: Product) {
        val v = ContentValues().apply {
            put("id", p.id)
            put("name", p.name)
            put("price", p.price)
            put("stock", p.stock)
            put("categories", p.categories)
            put("active", if (p.active) 1 else 0)
        }

        writableDatabase.insertWithOnConflict(
            "products",
            null,
            v,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun deleteAllProducts() {
        writableDatabase.delete("products", null, null)
    }

    fun addReceipt(r: Receipt) {
        val db = writableDatabase
        db.beginTransaction()

        try {
            val arr = JSONArray()

            r.lines.forEach {
                arr.put(
                    JSONObject()
                        .put("id", it.productId)
                        .put("name", it.name)
                        .put("price", it.price)
                        .put("qty", it.qty)
                )
            }

            val v = ContentValues().apply {
                put("id", r.id)
                put("date", r.date)
                put("lines", arr.toString())
                put("total", r.total)
                put("payment", r.payment)
                put("comment", r.comment)
            }

            db.insertOrThrow("receipts", null, v)

            r.lines.forEach {
                db.execSQL(
                    "UPDATE products SET stock=MAX(0,stock-?) WHERE id=?",
                    arrayOf(it.qty, it.productId)
                )
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var db: StoreDb

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = StoreDb(this)
        setContent {
            App(db, this)
        }
    }
}

private val bg = Color(0xFF20252A)
private val panel = Color(0xFF2B3239)
private val card = Color(0xFF343D46)
private val blue = Color(0xFF579BE8)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun App(db: StoreDb, context: Context) {
    var products by remember { mutableStateOf(db.products()) }
    var receipts by remember { mutableStateOf(db.receipts()) }

    val cart = remember { mutableStateListOf<CartLine>() }

    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("Все") }
    var tileMode by remember { mutableStateOf(true) }
    var payment by remember { mutableStateOf("Наличные") }
    var comment by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf("Каталог") }
    var notice by remember { mutableStateOf("") }

    var editProduct by remember { mutableStateOf<Product?>(null) }

    var newName by remember { mutableStateOf("") }
    var newPrice by remember { mutableStateOf("") }
    var newStock by remember { mutableStateOf("") }
    var newCats by remember { mutableStateOf("") }
    var formError by remember { mutableStateOf("") }

    fun refresh() {
        products = db.products()
        receipts = db.receipts()
    }

    val importLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                try {
                    val rows = Xlsx.read(context, uri)
                    var added = 0
                    var updated = 0

                    rows.forEach { row ->
                        val name = row["name"]?.trim().orEmpty()
                        if (name.isBlank()) return@forEach

                        val price = row["price"]
                            ?.replace(',', '.')
                            ?.toDoubleOrNull()
                            ?: return@forEach

                        val old = products.firstOrNull {
                            it.name.equals(name, true)
                        }

                        val stock = row["stock"]
                            ?.toDoubleOrNull()
                            ?.toInt() ?: 0

                        val cats = row["categories"] ?: ""

                        val active =
                            (row["active"] ?: "1") !in
                                listOf("0", "false", "FALSE")

                        db.upsert(
                            Product(
                                old?.id
                                    ?: System.currentTimeMillis() + added + updated,
                                name,
                                price,
                                stock,
                                cats,
                                active
                            )
                        )

                        if (old == null) added++ else updated++
                    }

                    refresh()
                    notice = "Импорт: добавлено $added, обновлено $updated"
                } catch (e: Exception) {
                    notice = "Не удалось прочитать Excel: ${e.message}"
                }
            }
        }

    val exportProducts =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            )
        ) { uri ->
            if (uri != null) {
                try {
                    Xlsx.writeProducts(context, uri, products)
                    notice = "Товары экспортированы"
                } catch (e: Exception) {
                    notice = "Ошибка экспорта: ${e.message}"
                }
            }
        }

    val exportReceipts =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            )
        ) { uri ->
            if (uri != null) {
                try {
                    Xlsx.writeReceipts(context, uri, receipts)
                    notice = "Чеки экспортированы"
                } catch (e: Exception) {
                    notice = "Ошибка экспорта: ${e.message}"
                }
            }
        }

    val cats = listOf("Все") +
        products.flatMap {
            it.categories.split(',')
                .map(String::trim)
                .filter(String::isNotBlank)
        }
            .distinct()
            .sortedBy { it.lowercase() }

    val filtered = products
        .filter {
            it.active &&
                (category == "Все" ||
                    category in it.categories.split(',').map(String::trim)) &&
                (query.isBlank() ||
                    it.name.contains(query, true) ||
                    it.categories.contains(query, true))
        }
        .sortedWith(
            compareBy<Product> { it.stock <= 0 }
                .thenBy { it.name.lowercase() }
        )

    val total = cart.sumOf { it.price * it.qty }
    val count = cart.sumOf { it.qty }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = blue,
            background = bg,
            surface = panel,
            onBackground = Color.White,
            onSurface = Color.White
        )
    ) {
        Scaffold(
            containerColor = bg,
            bottomBar = {
                NavigationBar(containerColor = panel) {
                    listOf(
                        "Каталог",
                        "Заказы",
                        "Статистика",
                        "Профиль"
                    ).forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = {
                                Icon(
                                    when (t) {
                                        "Каталог" -> Icons.Default.Storefront
                                        "Заказы" -> Icons.Default.ReceiptLong
                                        "Статистика" -> Icons.Default.BarChart
                                        else -> Icons.Default.Settings
                                    },
                                    null
                                )
                            },
                            label = { Text(t) }
                        )
                    }
                }
            }
        ) { padding ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (tab) {
                    "Каталог" -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                                color = panel,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, Color.Gray)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.Search,
                                        null,
                                        tint = Color.LightGray
                                    )

                                    Spacer(Modifier.width(8.dp))

                                    Box(Modifier.weight(1f)) {
                                        if (query.isEmpty()) {
                                            Text(
                                                "Поиск товаров",
                                                color = Color.LightGray,
                                                fontSize = 14.sp
                                            )
                                        }

                                        BasicTextField(
                                            value = query,
                                            onValueChange = { query = it },
                                            singleLine = true,
                                            textStyle = LocalTextStyle.current.copy(
                                                color = Color.White,
                                                fontSize = 14.sp
                                            ),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }

                            IconButton(
                                onClick = { tileMode = !tileMode }
                            ) {
                                Icon(
                                    if (tileMode) Icons.Default.ViewList
                                    else Icons.Default.GridView,
                                    "Вид каталога"
                                )
                            }

                            IconButton(
                                onClick = {
                                    newName = ""
                                    newPrice = ""
                                    newStock = ""
                                    newCats = ""
                                    formError = ""
                                    editProduct = Product(
                                        0L, "", 0.0, 0, ""
                                    )
                                }
                            ) {
                                Icon(
                                    Icons.Default.AddCircle,
                                    "Добавить товар",
                                    tint = blue
                                )
                            }
                        }

                        Row(
                            Modifier.horizontalScroll(
                                rememberScrollState()
                            ),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            cats.forEach { c ->
                                FilterChip(
                                    selected = category == c,
                                    onClick = { category = c },
                                    label = { Text(c) }
                                )
                            }
                        }

                        LazyColumn(
                            Modifier.weight(0.38f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (tileMode) {
                                items(filtered.chunked(2)) { pair ->
                                    Row(
                                        horizontalArrangement =
                                            Arrangement.spacedBy(6.dp)
                                    ) {
                                        pair.forEach { p ->
                                            ProductCard(
                                                p = p,
                                                cart = cart,
                                                modifier = Modifier.weight(1f),
                                                tile = true,
                                                onAdd = {
                                                    addProduct(
                                                        p,
                                                        cart,
                                                        products
                                                    ) { notice = it }
                                                },
                                                onMinus = {
                                                    decreaseCartItem(p, cart)
                                                },
                                                onEdit = {
                                                    newName = p.name
                                                    newPrice = p.price.toString()
                                                    newStock = p.stock.toString()
                                                    newCats = p.categories
                                                    formError = ""
                                                    editProduct = p
                                                }
                                            )
                                        }

                                        if (pair.size == 1) {
                                            Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            } else {
                                items(filtered) { p ->
                                    ProductCard(
                                        p = p,
                                        cart = cart,
                                        modifier = Modifier.fillMaxWidth(),
                                        tile = false,
                                        onAdd = {
                                            addProduct(
                                                p,
                                                cart,
                                                products
                                            ) { notice = it }
                                        },
                                        onMinus = {
                                            decreaseCartItem(p, cart)
                                        },
                                        onEdit = {
                                            newName = p.name
                                            newPrice = p.price.toString()
                                            newStock = p.stock.toString()
                                            newCats = p.categories
                                            formError = ""
                                            editProduct = p
                                        }
                                    )
                                }
                            }
                        }

                        ReceiptPanel(
                            cart = cart,
                            total = total,
                            count = count,
                            payment = payment,
                            onPayment = { payment = it },
                            comment = comment,
                            onComment = { comment = it },
                            modifier = Modifier.weight(0.62f),
                            onRemove = { idx ->
                                cart.removeAt(idx)
                            },
                            onQty = { idx, delta ->
                                val line = cart[idx]
                                val p = products.firstOrNull {
                                    it.id == line.productId
                                }

                                val current = cart
                                    .filter { it.productId == line.productId }
                                    .sumOf { it.qty }

                                val available =
                                    (p?.stock ?: 0) - current

                                if (delta > 0 && available <= 0) {
                                    notice = "Недостаточно остатка"
                                } else if (line.qty + delta <= 0) {
                                    cart.removeAt(idx)
                                } else {
                                    cart[idx] = line.copy(
                                        qty = line.qty + delta
                                    )
                                }
                            },
                            onFinalize = {
                                if (cart.isEmpty()) {
                                    notice = "Чек пуст"
                                } else {
                                    val now = System.currentTimeMillis()
                                    val id = "CHK-" +
                                        SimpleDateFormat(
                                            "yyMMdd-HHmmss",
                                            Locale.US
                                        ).format(Date(now))

                                    try {
                                        db.addReceipt(
                                            Receipt(
                                                id,
                                                Date(now).toString(),
                                                cart.toList(),
                                                total,
                                                payment,
                                                comment
                                            )
                                        )

                                        cart.clear()
                                        comment = ""
                                        refresh()
                                        notice = "Чек $id записан"
                                    } catch (e: Exception) {
                                        notice =
                                            "Не удалось сохранить чек: ${e.message}"
                                    }
                                }
                            }
                        )
                    }

                    "Заказы" -> {
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(receipts) { r ->
                                ReceiptHistoryCard(r)
                            }
                        }
                    }

                    "Статистика" -> {
                        val revenue = receipts.sumOf { it.total }
                        val sold = receipts.sumOf {
                            r -> r.lines.sumOf { it.qty }
                        }

                        InfoCard(
                            "Продажи",
                            "Чеков: ${receipts.size}\n" +
                                "Продано единиц: $sold\n" +
                                "Общая сумма: ${money(revenue)}"
                        )

                        val stats = receipts
                            .flatMap { it.lines }
                            .groupBy { line ->
                                products.firstOrNull {
                                    it.id == line.productId
                                }?.categories?.ifBlank {
                                    "Без категории"
                                } ?: "Без категории"
                            }
                            .mapValues {
                                it.value.sumOf { line ->
                                    line.qty * line.price
                                }
                            }
                            .toList()
                            .sortedByDescending { it.second }

                        InfoCard(
                            "По категориям",
                            stats.joinToString("\n") {
                                "${it.first}: ${money(it.second)}"
                            }.ifBlank { "Пока нет продаж" }
                        )
                    }

                    else -> {
                        InfoCard(
                            "Данные и Excel",
                            "Данные хранятся локально на устройстве. " +
                                "ZIP с фотографиями не используется."
                        )

                        Button(
                            onClick = {
                                importLauncher.launch(
                                    arrayOf(
                                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                        "application/vnd.ms-excel"
                                    )
                                )
                            },
                            Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.FileOpen, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Импортировать товары из Excel")
                        }

                        Button(
                            onClick = {
                                exportProducts.launch("rr_count_products.xlsx")
                            },
                            Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.FileDownload, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Экспорт товаров и остатков")
                        }

                        Button(
                            onClick = {
                                exportReceipts.launch("rr_count_receipts.xlsx")
                            },
                            Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.ReceiptLong, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Экспорт чеков с составом")
                        }

                        OutlinedButton(
                            onClick = {
                                newName = ""
                                newPrice = ""
                                newStock = ""
                                newCats = ""
                                formError = ""
                                editProduct = Product(
                                    0L, "", 0.0, 0, ""
                                )
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Add, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Добавить товар вручную")
                        }
                    }
                }
            }
        }

        if (notice.isNotBlank()) {
            AlertDialog(
                onDismissRequest = { notice = "" },
                confirmButton = {
                    TextButton(onClick = { notice = "" }) {
                        Text("ОК")
                    }
                },
                title = { Text("RR Count") },
                text = { Text(notice) }
            )
        }

        if (editProduct != null) {
            val editing = editProduct!!

            AlertDialog(
                onDismissRequest = {
                    editProduct = null
                    formError = ""
                },
                title = {
                    Text(
                        if (editing.id == 0L) {
                            "Новый товар"
                        } else {
                            "Редактирование товара"
                        }
                    )
                },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text("Название") },
                            singleLine = true
                        )

                        OutlinedTextField(
                            value = newPrice,
                            onValueChange = { newPrice = it },
                            label = { Text("Цена") },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal
                            ),
                            singleLine = true
                        )

                        OutlinedTextField(
                            value = newStock,
                            onValueChange = { newStock = it },
                            label = { Text("Остаток") },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Number
                            ),
                            singleLine = true
                        )

                        OutlinedTextField(
                            value = newCats,
                            onValueChange = { newCats = it },
                            label = {
                                Text("Категории через запятую")
                            },
                            singleLine = true
                        )

                        if (formError.isNotBlank()) {
                            Text(
                                formError,
                                color = Color(0xFFFF9999),
                                fontSize = 12.sp
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val name = newName.trim()
                            val price = newPrice
                                .replace(',', '.')
                                .toDoubleOrNull()
                            val stock = newStock.toIntOrNull()

                            when {
                                name.isBlank() -> {
                                    formError = "Введи название товара"
                                }

                                price == null || price < 0 -> {
                                    formError = "Проверь цену"
                                }

                                stock == null || stock < 0 -> {
                                    formError =
                                        "Остаток должен быть целым числом от 0"
                                }

                                else -> {
                                    val id =
                                        if (editing.id == 0L) {
                                            System.currentTimeMillis()
                                        } else {
                                            editing.id
                                        }

                                    db.upsert(
                                        Product(
                                            id = id,
                                            name = name,
                                            price = price,
                                            stock = stock,
                                            categories = newCats.trim(),
                                            active = editing.active
                                        )
                                    )

                                    editProduct = null
                                    formError = ""
                                    refresh()

                                    notice =
                                        if (editing.id == 0L) {
                                            "Товар добавлен"
                                        } else {
                                            "Изменения сохранены"
                                        }
                                }
                            }
                        }
                    ) {
                        Text("Сохранить")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            editProduct = null
                            formError = ""
                        }
                    ) {
                        Text("Отмена")
                    }
                }
            )
        }
    }
}

private fun decreaseCartItem(
    p: Product,
    cart: MutableList<CartLine>
) {
    val i = cart.indexOfFirst { it.productId == p.id }

    if (i >= 0) {
        val line = cart[i]

        if (line.qty <= 1) {
            cart.removeAt(i)
        } else {
            cart[i] = line.copy(qty = line.qty - 1)
        }
    }
}

private fun addProduct(
    p: Product,
    cart: MutableList<CartLine>,
    products: List<Product>,
    notice: (String) -> Unit
) {
    val inCart = cart
        .filter { it.productId == p.id }
        .sumOf { it.qty }

    if (inCart >= p.stock) {
        notice("Нет доступного остатка: ${p.name}")
        return
    }

    val i = cart.indexOfFirst { it.productId == p.id }

    if (i >= 0) {
        cart[i] = cart[i].copy(qty = cart[i].qty + 1)
    } else {
        cart.add(
            CartLine(
                p.id,
                p.name,
                p.price,
                1
            )
        )
    }
}

@Composable
private fun ProductCard(
    p: Product,
    cart: List<CartLine>,
    modifier: Modifier,
    tile: Boolean,
    onAdd: () -> Unit,
    onMinus: () -> Unit,
    onEdit: () -> Unit
) {
    val inCart = cart
        .filter { it.productId == p.id }
        .sumOf { it.qty }

    val available = (p.stock - inCart).coerceAtLeast(0)

    Card(
        modifier,
        colors = CardDefaults.cardColors(containerColor = card),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            Modifier.padding(if (tile) 8.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    p.name,
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    fontSize = 14.sp
                )

                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        Icons.Default.Edit,
                        "Редактировать товар",
                        tint = Color.LightGray,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            Text(
                money(p.price),
                color = blue,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )

            Text(
                p.categories.ifBlank { "Без категории" },
                fontSize = 11.sp,
                color = Color.LightGray,
                maxLines = 1
            )

            Text(
                "Остаток: $available",
                fontSize = 12.sp,
                color = if (available > 0) {
                    Color(0xFF8DD6A5)
                } else {
                    Color(0xFFFF9999)
                }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onMinus,
                    enabled = inCart > 0,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        Icons.Default.Remove,
                        "Уменьшить количество"
                    )
                }

                Button(
                    onClick = onAdd,
                    enabled = available > 0,
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp),
                    contentPadding = PaddingValues(
                        horizontal = 4.dp,
                        vertical = 0.dp
                    )
                ) {
                    Text("Добавить", fontSize = 12.sp)
                }

                IconButton(
                    onClick = onAdd,
                    enabled = available > 0,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        Icons.Default.Add,
                        "Увеличить количество"
                    )
                }
            }
        }
    }
}

@Composable
private fun ReceiptPanel(
    cart: List<CartLine>,
    total: Double,
    count: Int,
    payment: String,
    onPayment: (String) -> Unit,
    comment: String,
    onComment: (String) -> Unit,
    modifier: Modifier,
    onRemove: (Int) -> Unit,
    onQty: (Int, Int) -> Unit,
    onFinalize: () -> Unit
) {
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = panel),
        shape = RoundedCornerShape(
            topStart = 16.dp,
            topEnd = 16.dp
        )
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Текущий чек",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )

                Text(
                    "${cart.size} поз. · $count шт.",
                    fontSize = 11.sp,
                    color = Color.LightGray
                )
            }

            if (cart.isEmpty()) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "Добавляй товары из каталога выше",
                        color = Color.LightGray,
                        fontSize = 12.sp
                    )
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(cart.size) { i ->
                        val l = cart[i]

                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    l.name,
                                    maxLines = 1,
                                    fontSize = 12.sp
                                )

                                Text(
                                    "${money(l.price)} × ${l.qty} = " +
                                        money(l.price * l.qty),
                                    fontSize = 11.sp,
                                    color = Color.LightGray
                                )
                            }

                            IconButton(
                                onClick = { onQty(i, -1) },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Remove, null)
                            }

                            Text(
                                "${l.qty}",
                                fontSize = 12.sp
                            )

                            IconButton(
                                onClick = { onQty(i, 1) },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Add, null)
                            }

                            IconButton(
                                onClick = { onRemove(i) },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Close, null)
                            }
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Итого",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )

                Text(
                    money(total),
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = Color(0xFF8DD6A5)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                listOf("Наличные", "Перевод").forEach { t ->
                    val selected = payment == t

                    Button(
                        onClick = { onPayment(t) },
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp),
                        contentPadding = PaddingValues(
                            horizontal = 6.dp,
                            vertical = 0.dp
                        ),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selected) blue else card
                        )
                    ) {
                        Text(
                            t,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            OutlinedTextField(
                value = comment,
                onValueChange = onComment,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                singleLine = true,
                placeholder = {
                    Text(
                        "Комментарий к чеку",
                        fontSize = 11.sp
                    )
                },
                textStyle = LocalTextStyle.current.copy(
                    fontSize = 12.sp
                )
            )

            Button(
                onClick = onFinalize,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp),
                enabled = cart.isNotEmpty(),
                contentPadding = PaddingValues(
                    horizontal = 8.dp,
                    vertical = 0.dp
                )
            ) {
                Text(
                    "Сохранить чек",
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun ReceiptHistoryCard(r: Receipt) {
    Card(
        colors = CardDefaults.cardColors(containerColor = panel),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(r.id, fontWeight = FontWeight.Bold)

            Text(
                r.date,
                fontSize = 11.sp,
                color = Color.LightGray
            )

            r.lines.forEach {
                Text(
                    "${it.name} × ${it.qty} — ${money(it.price * it.qty)}",
                    fontSize = 13.sp
                )
            }

            HorizontalDivider(
                Modifier.padding(vertical = 5.dp)
            )

            Text(
                "${money(r.total)} · ${r.payment}",
                fontWeight = FontWeight.Bold
            )

            if (r.comment.isNotBlank()) {
                Text(
                    "Комментарий: ${r.comment}",
                    fontSize = 12.sp,
                    color = Color.LightGray
                )
            }
        }
    }
}

@Composable
private fun InfoCard(title: String, body: String) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = panel)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                title,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )

            Spacer(Modifier.height(6.dp))

            Text(
                body,
                lineHeight = 22.sp
            )
        }
    }
}

private fun money(v: Double) =
    "%.2f ₽".format(Locale("ru", "RU"), v)

// XLSX reader/writer
private object Xlsx {

    fun read(
        context: Context,
        uri: Uri
    ): List<Map<String, String>> {
        val entries = mutableMapOf<String, ByteArray>()

        context.contentResolver.openInputStream(uri)!!.use { input ->
            ZipInputStream(input).use { z ->
                var e = z.nextEntry

                while (e != null) {
                    entries[e.name] = z.readBytes()
                    e = z.nextEntry
                }
            }
        }

        val shared = entries["xl/sharedStrings.xml"]
            ?.let { parseShared(it) }
            ?: emptyList()

        val sheet = entries["xl/worksheets/sheet1.xml"]
            ?: error("В книге не найден первый лист")

        val rows = mutableListOf<Map<String, String>>()
        val parser = Xml.newPullParser()

        parser.setInput(
            ByteArrayInputStream(sheet),
            "UTF-8"
        )

        var inRow = false
        var cellRef = ""
        var type = ""
        var value = ""
        var inV = false
        var row = linkedMapOf<String, String>()

        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "row" -> {
                            inRow = true
                            row = linkedMapOf()
                        }

                        "c" -> {
                            cellRef =
                                parser.getAttributeValue(null, "r") ?: ""
                            type =
                                parser.getAttributeValue(null, "t") ?: ""
                            value = ""
                        }

                        "v", "t" -> inV = true
                    }
                }

                XmlPullParser.TEXT -> {
                    if (inV) value += parser.text
                }

                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "v", "t" -> inV = false

                        "c" -> {
                            val col = cellRef.takeWhile { it.isLetter() }

                            val raw =
                                if (type == "s") {
                                    shared.getOrNull(
                                        value.toIntOrNull() ?: -1
                                    ).orEmpty()
                                } else {
                                    value
                                }

                            row[col] = raw
                        }

                        "row" -> {
                            if (inRow) rows.add(row)
                            inRow = false
                        }
                    }
                }
            }

            parser.next()
        }

        if (rows.isEmpty()) return emptyList()

        val headers = rows.first()
            .toSortedMap(compareBy { colIndex(it) })
            .values
            .map { it.trim().lowercase() }

        return rows.drop(1).map { r ->
            val vals = r
                .toSortedMap(compareBy { colIndex(it) })
                .values
                .toList()

            headers.mapIndexedNotNull { idx, h ->
                if (h.isBlank()) null
                else h to vals.getOrNull(idx).orEmpty()
            }.toMap()
        }
    }

    private fun colIndex(s: String): Int {
        var n = 0

        s.forEach {
            n = n * 26 + (it.uppercaseChar() - 'A' + 1)
        }

        return n
    }

    private fun parseShared(bytes: ByteArray): List<String> {
        val p = Xml.newPullParser()
        p.setInput(ByteArrayInputStream(bytes), "UTF-8")

        val out = mutableListOf<String>()
        var sb = StringBuilder()
        var inSi = false

        while (p.eventType != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG &&
                p.name == "si"
            ) {
                inSi = true
                sb = StringBuilder()
            } else if (p.eventType == XmlPullParser.TEXT && inSi) {
                sb.append(p.text)
            } else if (p.eventType == XmlPullParser.END_TAG &&
                p.name == "si"
            ) {
                out.add(sb.toString())
                inSi = false
            }

            p.next()
        }

        return out
    }

    fun writeProducts(
        context: Context,
        uri: Uri,
        products: List<Product>
    ) {
        val rows = mutableListOf(
            listOf("name", "price", "stock", "categories", "active")
        )

        products.forEach {
            rows.add(
                listOf(
                    it.name,
                    it.price.toString(),
                    it.stock.toString(),
                    it.categories,
                    if (it.active) "1" else "0"
                )
            )
        }

        write(context, uri, rows, "Товары")
    }

    fun writeReceipts(
        context: Context,
        uri: Uri,
        receipts: List<Receipt>
    ) {
        val rows = mutableListOf(
            listOf(
                "order_id",
                "created_at",
                "product_name",
                "qty",
                "price",
                "line_total",
                "payment",
                "comment",
                "order_total"
            )
        )

        receipts.forEach { r ->
            r.lines.forEach { l ->
                rows.add(
                    listOf(
                        r.id,
                        r.date,
                        l.name,
                        l.qty.toString(),
                        l.price.toString(),
                        (l.qty * l.price).toString(),
                        r.payment,
                        r.comment,
                        r.total.toString()
                    )
                )
            }
        }

        write(context, uri, rows, "Чеки")
    }

    private fun esc(s: String) =
        s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

    private fun write(
        context: Context,
        uri: Uri,
        rows: List<List<String>>,
        sheetName: String
    ) {
        val output = context.contentResolver.openOutputStream(uri)
            ?: error("Не удалось создать файл")

        ZipOutputStream(output).use { z ->

            fun entry(name: String, body: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(body.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }

            entry(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
</Types>"""
            )

            entry(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""
            )

            entry(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
<sheets><sheet name="${esc(sheetName)}" sheetId="1" r:id="rId1"/></sheets>
</workbook>"""
            )

            entry(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
</Relationships>"""
            )

            val body = buildString {
                append(
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                        "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">" +
                        "<sheetData>"
                )

                rows.forEachIndexed { ri, row ->
                    append("<row r=\"${ri + 1}\">")

                    row.forEachIndexed { ci, v ->
                        var n = ci + 1
                        var col = ""

                        while (n > 0) {
                            val rem = (n - 1) % 26
                            col = ('A' + rem) + col
                            n = (n - 1) / 26
                        }

                        append(
                            "<c r=\"$col${ri + 1}\" t=\"inlineStr\">" +
                                "<is><t xml:space=\"preserve\">" +
                                "${esc(v)}</t></is></c>"
                        )
                    }

                    append("</row>")
                }

                append("</sheetData></worksheet>")
            }

            entry("xl/worksheets/sheet1.xml", body)
        }
    }
}
foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private data class Product(
    val id: Long,
    val name: String,
    val price: Double,
    val stock: Int,
    val categories: String,
    val active: Boolean = true
)

private data class CartLine(
    val productId: Long,
    val name: String,
    val price: Double,
    val qty: Int
)

private data class Receipt(
    val id: String,
    val date: String,
    val lines: List<CartLine>,
    val total: Double,
    val payment: String,
    val comment: String
)

private class StoreDb(context: Context) :
    SQLiteOpenHelper(context, "rr_count.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE products(" +
                "id INTEGER PRIMARY KEY, " +
                "name TEXT NOT NULL, " +
                "price REAL NOT NULL, " +
                "stock INTEGER NOT NULL, " +
                "categories TEXT, " +
                "active INTEGER NOT NULL DEFAULT 1)"
        )

        db.execSQL(
            "CREATE TABLE receipts(" +
                "id TEXT PRIMARY KEY, " +
                "date TEXT, " +
                "lines TEXT, " +
                "total REAL, " +
                "payment TEXT, " +
                "comment TEXT)"
        )
    }

    override fun onUpgrade(
        db: SQLiteDatabase,
        oldVersion: Int,
        newVersion: Int
    ) {}

    fun products(): List<Product> =
        readableDatabase.rawQuery(
            "SELECT id,name,price,stock,categories,active " +
                "FROM products ORDER BY name COLLATE NOCASE",
            null
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        Product(
                            c.getLong(0),
                            c.getString(1),
                            c.getDouble(2),
                            c.getInt(3),
                            c.getString(4) ?: "",
                            c.getInt(5) == 1
                        )
                    )
                }
            }
        }

    fun receipts(): List<Receipt> =
        readableDatabase.rawQuery(
            "SELECT id,date,lines,total,payment,comment " +
                "FROM receipts ORDER BY date DESC",
            null
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val arr = JSONArray(c.getString(2))

                    val lines = buildList {
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            add(
                                CartLine(
                                    o.getLong("id"),
                                    o.getString("name"),
                                    o.getDouble("price"),
                                    o.getInt("qty")
                                )
                            )
                        }
                    }

                    add(
                        Receipt(
                            c.getString(0),
                            c.getString(1),
                            lines,
                            c.getDouble(3),
                            c.getString(4),
                            c.getString(5) ?: ""
                        )
                    )
                }
            }
        }

    fun upsert(p: Product) {
        val v = ContentValues().apply {
            put("id", p.id)
            put("name", p.name)
            put("price", p.price)
            put("stock", p.stock)
            put("categories", p.categories)
            put("active", if (p.active) 1 else 0)
        }

        writableDatabase.insertWithOnConflict(
            "products",
            null,
            v,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun deleteAllProducts() {
        writableDatabase.delete("products", null, null)
    }

    fun addReceipt(r: Receipt) {
        val db = writableDatabase
        db.beginTransaction()

        try {
            val arr = JSONArray()

            r.lines.forEach {
                arr.put(
                    JSONObject()
                        .put("id", it.productId)
                        .put("name", it.name)
                        .put("price", it.price)
                        .put("qty", it.qty)
                )
            }

            val v = ContentValues().apply {
                put("id", r.id)
                put("date", r.date)
                put("lines", arr.toString())
                put("total", r.total)
                put("payment", r.payment)
                put("comment", r.comment)
            }

            db.insertOrThrow("receipts", null, v)

            r.lines.forEach {
                db.execSQL(
                    "UPDATE products SET stock=MAX(0,stock-?) WHERE id=?",
                    arrayOf(it.qty, it.productId)
                )
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var db: StoreDb

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = StoreDb(this)
        setContent {
            App(db, this)
        }
    }
}

private val bg = Color(0xFF20252A)
private val panel = Color(0xFF2B3239)
private val card = Color(0xFF343D46)
private val blue = Color(0xFF579BE8)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun App(db: StoreDb, context: Context) {
    var products by remember { mutableStateOf(db.products()) }
    var receipts by remember { mutableStateOf(db.receipts()) }

    val cart = remember { mutableStateListOf<CartLine>() }

    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("Все") }
    var tileMode by remember { mutableStateOf(true) }
    var payment by remember { mutableStateOf("Наличные") }
    var comment by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf("Каталог") }
    var notice by remember { mutableStateOf("") }

    var editProduct by remember { mutableStateOf<Product?>(null) }

    var newName by remember { mutableStateOf("") }
    var newPrice by remember { mutableStateOf("") }
    var newStock by remember { mutableStateOf("") }
    var newCats by remember { mutableStateOf("") }
    var formError by remember { mutableStateOf("") }

    fun refresh() {
        products = db.products()
        receipts = db.receipts()
    }

    val importLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                try {
                    val rows = Xlsx.read(context, uri)
                    var added = 0
                    var updated = 0

                    rows.forEach { row ->
                        val name = row["name"]?.trim().orEmpty()
                        if (name.isBlank()) return@forEach

                        val price = row["price"]
                            ?.replace(',', '.')
                            ?.toDoubleOrNull()
                            ?: return@forEach

                        val old = products.firstOrNull {
                            it.name.equals(name, true)
                        }

                        val stock = row["stock"]
                            ?.toDoubleOrNull()
                            ?.toInt() ?: 0

                        val cats = row["categories"] ?: ""

                        val active =
                            (row["active"] ?: "1") !in
                                listOf("0", "false", "FALSE")

                        db.upsert(
                            Product(
                                old?.id
                                    ?: System.currentTimeMillis() + added + updated,
                                name,
                                price,
                                stock,
                                cats,
                                active
                            )
                        )

                        if (old == null) added++ else updated++
                    }

                    refresh()
                    notice = "Импорт: добавлено $added, обновлено $updated"
                } catch (e: Exception) {
                    notice = "Не удалось прочитать Excel: ${e.message}"
                }
            }
        }

    val exportProducts =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            )
        ) { uri ->
            if (uri != null) {
                try {
                    Xlsx.writeProducts(context, uri, products)
                    notice = "Товары экспортированы"
                } catch (e: Exception) {
                    notice = "Ошибка экспорта: ${e.message}"
                }
            }
        }

    val exportReceipts =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            )
        ) { uri ->
            if (uri != null) {
                try {
                    Xlsx.writeReceipts(context, uri, receipts)
                    notice = "Чеки экспортированы"
                } catch (e: Exception) {
                    notice = "Ошибка экспорта: ${e.message}"
                }
            }
        }

    val cats = listOf("Все") +
        products.flatMap {
            it.categories.split(',')
                .map(String::trim)
                .filter(String::isNotBlank)
        }
            .distinct()
            .sortedBy { it.lowercase() }

    val filtered = products
        .filter {
            it.active &&
                (category == "Все" ||
                    category in it.categories.split(',').map(String::trim)) &&
                (query.isBlank() ||
                    it.name.contains(query, true) ||
                    it.categories.contains(query, true))
        }
        .sortedWith(
            compareBy<Product> { it.stock <= 0 }
                .thenBy { it.name.lowercase() }
        )

    val total = cart.sumOf { it.price * it.qty }
    val count = cart.sumOf { it.qty }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = blue,
            background = bg,
            surface = panel,
            onBackground = Color.White,
            onSurface = Color.White
        )
    ) {
        Scaffold(
            containerColor = bg,
            bottomBar = {
                NavigationBar(containerColor = panel) {
                    listOf(
                        "Каталог",
                        "Заказы",
                        "Статистика",
                        "Профиль"
                    ).forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = {
                                Icon(
                                    when (t) {
                                        "Каталог" -> Icons.Default.Storefront
                                        "Заказы" -> Icons.Default.ReceiptLong
                                        "Статистика" -> Icons.Default.BarChart
                                        else -> Icons.Default.Settings
                                    },
                                    null
                                )
                            },
                            label = { Text(t) }
                        )
                    }
                }
            }
        ) { padding ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (tab) {
                    "Каталог" -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                                color = panel,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, Color.Gray)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.Search,
                                        null,
                                        tint = Color.LightGray
                                    )

                                    Spacer(Modifier.width(8.dp))

                                    Box(Modifier.weight(1f)) {
                                        if (query.isEmpty()) {
                                            Text(
                                                "Поиск товаров",
                                                color = Color.LightGray,
                                                fontSize = 14.sp
                                            )
                                        }

                                        BasicTextField(
                                            value = query,
                                            onValueChange = { query = it },
                                            singleLine = true,
                                            textStyle = LocalTextStyle.current.copy(
                                                color = Color.White,
                                                fontSize = 14.sp
                                            ),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }

                            IconButton(
                                onClick = { tileMode = !tileMode }
                            ) {
                                Icon(
                                    if (tileMode) Icons.Default.ViewList
                                    else Icons.Default.GridView,
                                    "Вид каталога"
                                )
                            }

                            IconButton(
                                onClick = {
                                    newName = ""
                                    newPrice = ""
                                    newStock = ""
                                    newCats = ""
                                    formError = ""
                                    editProduct = Product(
                                        0L, "", 0.0, 0, ""
                                    )
                                }
                            ) {
                                Icon(
                                    Icons.Default.AddCircle,
                                    "Добавить товар",
                                    tint = blue
                                )
                            }
                        }

                        Row(
                            Modifier.horizontalScroll(
                                rememberScrollState()
                            ),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            cats.forEach { c ->
                                FilterChip(
                                    selected = category == c,
                                    onClick = { category = c },
                                    label = { Text(c) }
                                )
                            }
                        }

                        Text(
                            "Товаров: ${filtered.size}",
                            color = Color.LightGray,
                            fontSize = 12.sp
                        )

                        LazyColumn(
                            Modifier.weight(0.44f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (tileMode) {
                                items(filtered.chunked(2)) { pair ->
                                    Row(
                                        horizontalArrangement =
                                            Arrangement.spacedBy(6.dp)
                                    ) {
                                        pair.forEach { p ->
                                            ProductCard(
                                                p = p,
                                                cart = cart,
                                                modifier = Modifier.weight(1f),
                                                tile = true,
                                                onAdd = {
                                                    addProduct(
                                                        p,
                                                        cart,
                                                        products
                                                    ) { notice = it }
                                                },
                                                onMinus = {
                                                    decreaseCartItem(p, cart)
                                                },
                                                onEdit = {
                                                    newName = p.name
                                                    newPrice = p.price.toString()
                                                    newStock = p.stock.toString()
                                                    newCats = p.categories
                                                    formError = ""
                                                    editProduct = p
                                                }
                                            )
                                        }

                                        if (pair.size == 1) {
                                            Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            } else {
                                items(filtered) { p ->
                                    ProductCard(
                                        p = p,
                                        cart = cart,
                                        modifier = Modifier.fillMaxWidth(),
                                        tile = false,
                                        onAdd = {
                                            addProduct(
                                                p,
                                                cart,
                                                products
                                            ) { notice = it }
                                        },
                                        onMinus = {
                                            decreaseCartItem(p, cart)
                                        },
                                        onEdit = {
                                            newName = p.name
                                            newPrice = p.price.toString()
                                            newStock = p.stock.toString()
                                            newCats = p.categories
                                            formError = ""
                                            editProduct = p
                                        }
                                    )
                                }
                            }
                        }

                        ReceiptPanel(
                            cart = cart,
                            total = total,
                            count = count,
                            payment = payment,
                            onPayment = { payment = it },
                            comment = comment,
                            onComment = { comment = it },
                            modifier = Modifier.weight(0.56f),
                            onRemove = { idx ->
                                cart.removeAt(idx)
                            },
                            onQty = { idx, delta ->
                                val line = cart[idx]
                                val p = products.firstOrNull {
                                    it.id == line.productId
                                }

                                val current = cart
                                    .filter { it.productId == line.productId }
                                    .sumOf { it.qty }

                                val available =
                                    (p?.stock ?: 0) - current

                                if (delta > 0 && available <= 0) {
                                    notice = "Недостаточно остатка"
                                } else if (line.qty + delta <= 0) {
                                    cart.removeAt(idx)
                                } else {
                                    cart[idx] = line.copy(
                                        qty = line.qty + delta
                                    )
                                }
                            },
                            onClear = {
                                cart.clear()
                            },
                            onFinalize = {
                                if (cart.isEmpty()) {
                                    notice = "Чек пуст"
                                } else {
                                    val now = System.currentTimeMillis()
                                    val id = "CHK-" +
                                        SimpleDateFormat(
                                            "yyMMdd-HHmmss",
                                            Locale.US
                                        ).format(Date(now))

                                    try {
                                        db.addReceipt(
                                            Receipt(
                                                id,
                                                Date(now).toString(),
                                                cart.toList(),
                                                total,
                                                payment,
                                                comment
                                            )
                                        )

                                        cart.clear()
                                        comment = ""
                                        refresh()
                                        notice = "Чек $id записан"
                                    } catch (e: Exception) {
                                        notice =
                                            "Не удалось сохранить чек: ${e.message}"
                                    }
                                }
                            }
                        )
                    }

                    "Заказы" -> {
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(receipts) { r ->
                                ReceiptHistoryCard(r)
                            }
                        }
                    }

                    "Статистика" -> {
                        val revenue = receipts.sumOf { it.total }
                        val sold = receipts.sumOf {
                            r -> r.lines.sumOf { it.qty }
                        }

                        InfoCard(
                            "Продажи",
                            "Чеков: ${receipts.size}\n" +
                                "Продано единиц: $sold\n" +
                                "Общая сумма: ${money(revenue)}"
                        )

                        val stats = receipts
                            .flatMap { it.lines }
                            .groupBy { line ->
                                products.firstOrNull {
                                    it.id == line.productId
                                }?.categories?.ifBlank {
                                    "Без категории"
                                } ?: "Без категории"
                            }
                            .mapValues {
                                it.value.sumOf { line ->
                                    line.qty * line.price
                                }
                            }
                            .toList()
                            .sortedByDescending { it.second }

                        InfoCard(
                            "По категориям",
                            stats.joinToString("\n") {
                                "${it.first}: ${money(it.second)}"
                            }.ifBlank { "Пока нет продаж" }
                        )
                    }

                    else -> {
                        InfoCard(
                            "Данные и Excel",
                            "Данные хранятся локально на устройстве. " +
                                "ZIP с фотографиями не используется."
                        )

                        Button(
                            onClick = {
                                importLauncher.launch(
                                    arrayOf(
                                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                        "application/vnd.ms-excel"
                                    )
                                )
                            },
                            Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.FileOpen, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Импортировать товары из Excel")
                        }

                        Button(
                            onClick = {
                                exportProducts.launch("rr_count_products.xlsx")
                            },
                            Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.FileDownload, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Экспорт товаров и остатков")
                        }

                        Button(
                            onClick = {
                                exportReceipts.launch("rr_count_receipts.xlsx")
                            },
                            Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.ReceiptLong, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Экспорт чеков с составом")
                        }

                        OutlinedButton(
                            onClick = {
                                newName = ""
                                newPrice = ""
                                newStock = ""
                                newCats = ""
                                formError = ""
                                editProduct = Product(
                                    0L, "", 0.0, 0, ""
                                )
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Add, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Добавить товар вручную")
                        }
                    }
                }
            }
        }

        if (notice.isNotBlank()) {
            AlertDialog(
                onDismissRequest = { notice = "" },
                confirmButton = {
                    TextButton(onClick = { notice = "" }) {
                        Text("ОК")
                    }
                },
                title = { Text("RR Count") },
                text = { Text(notice) }
            )
        }

        if (editProduct != null) {
            val editing = editProduct!!

            AlertDialog(
                onDismissRequest = {
                    editProduct = null
                    formError = ""
                },
                title = {
                    Text(
                        if (editing.id == 0L) {
                            "Новый товар"
                        } else {
                            "Редактирование товара"
                        }
                    )
                },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text("Название") },
                            singleLine = true
                        )

                        OutlinedTextField(
                            value = newPrice,
                            onValueChange = { newPrice = it },
                            label = { Text("Цена") },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal
                            ),
                            singleLine = true
                        )

                        OutlinedTextField(
                            value = newStock,
                            onValueChange = { newStock = it },
                            label = { Text("Остаток") },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Number
                            ),
                            singleLine = true
                        )

                        OutlinedTextField(
                            value = newCats,
                            onValueChange = { newCats = it },
                            label = {
                                Text("Категории через запятую")
                            },
                            singleLine = true
                        )

                        if (formError.isNotBlank()) {
                            Text(
                                formError,
                                color = Color(0xFFFF9999),
                                fontSize = 12.sp
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val name = newName.trim()
                            val price = newPrice
                                .replace(',', '.')
                                .toDoubleOrNull()
                            val stock = newStock.toIntOrNull()

                            when {
                                name.isBlank() -> {
                                    formError = "Введи название товара"
                                }

                                price == null || price < 0 -> {
                                    formError = "Проверь цену"
                                }

                                stock == null || stock < 0 -> {
                                    formError =
                                        "Остаток должен быть целым числом от 0"
                                }

                                else -> {
                                    val id =
                                        if (editing.id == 0L) {
                                            System.currentTimeMillis()
                                        } else {
                                            editing.id
                                        }

                                    db.upsert(
                                        Product(
                                            id = id,
                                            name = name,
                                            price = price,
                                            stock = stock,
                                            categories = newCats.trim(),
                                            active = editing.active
                                        )
                                    )

                                    editProduct = null
                                    formError = ""
                                    refresh()

                                    notice =
                                        if (editing.id == 0L) {
                                            "Товар добавлен"
                                        } else {
                                            "Изменения сохранены"
                                        }
                                }
                            }
                        }
                    ) {
                        Text("Сохранить")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            editProduct = null
                            formError = ""
                        }
                    ) {
                        Text("Отмена")
                    }
                }
            )
        }
    }
}

private fun decreaseCartItem(
    p: Product,
    cart: MutableList<CartLine>
) {
    val i = cart.indexOfFirst { it.productId == p.id }

    if (i >= 0) {
        val line = cart[i]

        if (line.qty <= 1) {
            cart.removeAt(i)
        } else {
            cart[i] = line.copy(qty = line.qty - 1)
        }
    }
}

private fun addProduct(
    p: Product,
    cart: MutableList<CartLine>,
    products: List<Product>,
    notice: (String) -> Unit
) {
    val inCart = cart
        .filter { it.productId == p.id }
        .sumOf { it.qty }

    if (inCart >= p.stock) {
        notice("Нет доступного остатка: ${p.name}")
        return
    }

    val i = cart.indexOfFirst { it.productId == p.id }

    if (i >= 0) {
        cart[i] = cart[i].copy(qty = cart[i].qty + 1)
    } else {
        cart.add(
            CartLine(
                p.id,
                p.name,
                p.price,
                1
            )
        )
    }
}

@Composable
private fun ProductCard(
    p: Product,
    cart: List<CartLine>,
    modifier: Modifier,
    tile: Boolean,
    onAdd: () -> Unit,
    onMinus: () -> Unit,
    onEdit: () -> Unit
) {
    val inCart = cart
        .filter { it.productId == p.id }
        .sumOf { it.qty }

    val available = (p.stock - inCart).coerceAtLeast(0)

    Card(
        modifier,
        colors = CardDefaults.cardColors(containerColor = card),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            Modifier.padding(if (tile) 8.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    p.name,
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    fontSize = 14.sp
                )

                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        Icons.Default.Edit,
                        "Редактировать товар",
                        tint = Color.LightGray,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            Text(
                money(p.price),
                color = blue,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )

            Text(
                p.categories.ifBlank { "Без категории" },
                fontSize = 11.sp,
                color = Color.LightGray,
                maxLines = 1
            )

            Text(
                "Остаток: $available",
                fontSize = 12.sp,
                color = if (available > 0) {
                    Color(0xFF8DD6A5)
                } else {
                    Color(0xFFFF9999)
                }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onMinus,
                    enabled = inCart > 0,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        Icons.Default.Remove,
                        "Уменьшить количество"
                    )
                }

                Button(
                    onClick = onAdd,
                    enabled = available > 0,
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp),
                    contentPadding = PaddingValues(
                        horizontal = 4.dp,
                        vertical = 0.dp
                    )
                ) {
                    Text("Добавить", fontSize = 12.sp)
                }

                IconButton(
                    onClick = onAdd,
                    enabled = available > 0,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        Icons.Default.Add,
                        "Увеличить количество"
                    )
                }
            }
        }
    }
}

@Composable
private fun ReceiptPanel(
    cart: List<CartLine>,
    total: Double,
    count: Int,
    payment: String,
    onPayment: (String) -> Unit,
    comment: String,
    onComment: (String) -> Unit,
    modifier: Modifier,
    onRemove: (Int) -> Unit,
    onQty: (Int, Int) -> Unit,
    onClear: () -> Unit,
    onFinalize: () -> Unit
) {
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = panel),
        shape = RoundedCornerShape(
            topStart = 16.dp,
            topEnd = 16.dp
        )
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Текущий чек",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )

                Text(
                    "${cart.size} поз. · $count шт.",
                    fontSize = 12.sp,
                    color = Color.LightGray
                )
            }

            if (cart.isEmpty()) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "Добавляй товары из каталога выше",
                        color = Color.LightGray,
                        fontSize = 12.sp
                    )
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    items(cart.size) { i ->
                        val l = cart[i]

                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    l.name,
                                    maxLines = 1,
                                    fontSize = 12.sp
                                )

                                Text(
                                    "${money(l.price)} × ${l.qty} = " +
                                        money(l.price * l.qty),
                                    fontSize = 11.sp,
                                    color = Color.LightGray
                                )
                            }

                            IconButton(
                                onClick = { onQty(i, -1) },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(Icons.Default.Remove, null)
                            }

                            Text(
                                "${l.qty}",
                                fontSize = 12.sp
                            )

                            IconButton(
                                onClick = { onQty(i, 1) },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(Icons.Default.Add, null)
                            }

                            IconButton(
                                onClick = { onRemove(i) },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(Icons.Default.Close, null)
                            }
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Итого", fontWeight = FontWeight.Bold)

                Text(
                    money(total),
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    color = Color(0xFF8DD6A5)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                listOf("Наличные", "Перевод").forEach { t ->
                    val selected = payment == t

                    Button(
                        onClick = { onPayment(t) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selected) blue else card
                        )
                    ) {
                        Text(t)
                    }
                }
            }

            OutlinedTextField(
                comment,
                onComment,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text(
                        "Комментарий к чеку",
                        fontSize = 12.sp
                    )
                },
                textStyle = LocalTextStyle.current.copy(
                    fontSize = 12.sp
                )
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = onClear,
                    modifier = Modifier.weight(0.8f)
                ) {
                    Text("Очистить")
                }

                Button(
                    onClick = onFinalize,
                    modifier = Modifier.weight(1.5f),
                    enabled = cart.isNotEmpty()
                ) {
                    Text("Сохранить чек")
                }
            }
        }
    }
}

@Composable
private fun ReceiptHistoryCard(r: Receipt) {
    Card(
        colors = CardDefaults.cardColors(containerColor = panel),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(r.id, fontWeight = FontWeight.Bold)

            Text(
                r.date,
                fontSize = 11.sp,
                color = Color.LightGray
            )

            r.lines.forEach {
                Text(
                    "${it.name} × ${it.qty} — ${money(it.price * it.qty)}",
                    fontSize = 13.sp
                )
            }

            HorizontalDivider(
                Modifier.padding(vertical = 5.dp)
            )

            Text(
                "${money(r.total)} · ${r.payment}",
                fontWeight = FontWeight.Bold
            )

            if (r.comment.isNotBlank()) {
                Text(
                    "Комментарий: ${r.comment}",
                    fontSize = 12.sp,
                    color = Color.LightGray
                )
            }
        }
    }
}

@Composable
private fun InfoCard(title: String, body: String) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = panel)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                title,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )

            Spacer(Modifier.height(6.dp))

            Text(
                body,
                lineHeight = 22.sp
            )
        }
    }
}

private fun money(v: Double) =
    "%.2f ₽".format(Locale("ru", "RU"), v)

// XLSX reader/writer
private object Xlsx {

    fun read(
        context: Context,
        uri: Uri
    ): List<Map<String, String>> {
        val entries = mutableMapOf<String, ByteArray>()

        context.contentResolver.openInputStream(uri)!!.use { input ->
            ZipInputStream(input).use { z ->
                var e = z.nextEntry

                while (e != null) {
                    entries[e.name] = z.readBytes()
                    e = z.nextEntry
                }
            }
        }

        val shared = entries["xl/sharedStrings.xml"]
            ?.let { parseShared(it) }
            ?: emptyList()

        val sheet = entries["xl/worksheets/sheet1.xml"]
            ?: error("В книге не найден первый лист")

        val rows = mutableListOf<Map<String, String>>()
        val parser = Xml.newPullParser()

        parser.setInput(
            ByteArrayInputStream(sheet),
            "UTF-8"
        )

        var inRow = false
        var cellRef = ""
        var type = ""
        var value = ""
        var inV = false
        var row = linkedMapOf<String, String>()

        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "row" -> {
                            inRow = true
                            row = linkedMapOf()
                        }

                        "c" -> {
                            cellRef =
                                parser.getAttributeValue(null, "r") ?: ""
                            type =
                                parser.getAttributeValue(null, "t") ?: ""
                            value = ""
                        }

                        "v", "t" -> inV = true
                    }
                }

                XmlPullParser.TEXT -> {
                    if (inV) value += parser.text
                }

                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "v", "t" -> inV = false

                        "c" -> {
                            val col = cellRef.takeWhile { it.isLetter() }

                            val raw =
                                if (type == "s") {
                                    shared.getOrNull(
                                        value.toIntOrNull() ?: -1
                                    ).orEmpty()
                                } else {
                                    value
                                }

                            row[col] = raw
                        }

                        "row" -> {
                            if (inRow) rows.add(row)
                            inRow = false
                        }
                    }
                }
            }

            parser.next()
        }

        if (rows.isEmpty()) return emptyList()

        val headers = rows.first()
            .toSortedMap(compareBy { colIndex(it) })
            .values
            .map { it.trim().lowercase() }

        return rows.drop(1).map { r ->
            val vals = r
                .toSortedMap(compareBy { colIndex(it) })
                .values
                .toList()

            headers.mapIndexedNotNull { idx, h ->
                if (h.isBlank()) null
                else h to vals.getOrNull(idx).orEmpty()
            }.toMap()
        }
    }

    private fun colIndex(s: String): Int {
        var n = 0

        s.forEach {
            n = n * 26 + (it.uppercaseChar() - 'A' + 1)
        }

        return n
    }

    private fun parseShared(bytes: ByteArray): List<String> {
        val p = Xml.newPullParser()
        p.setInput(ByteArrayInputStream(bytes), "UTF-8")

        val out = mutableListOf<String>()
        var sb = StringBuilder()
        var inSi = false

        while (p.eventType != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG &&
                p.name == "si"
            ) {
                inSi = true
                sb = StringBuilder()
            } else if (p.eventType == XmlPullParser.TEXT && inSi) {
                sb.append(p.text)
            } else if (p.eventType == XmlPullParser.END_TAG &&
                p.name == "si"
            ) {
                out.add(sb.toString())
                inSi = false
            }

            p.next()
        }

        return out
    }

    fun writeProducts(
        context: Context,
        uri: Uri,
        products: List<Product>
    ) {
        val rows = mutableListOf(
            listOf("name", "price", "stock", "categories", "active")
        )

        products.forEach {
            rows.add(
                listOf(
                    it.name,
                    it.price.toString(),
                    it.stock.toString(),
                    it.categories,
                    if (it.active) "1" else "0"
                )
            )
        }

        write(context, uri, rows, "Товары")
    }

    fun writeReceipts(
        context: Context,
        uri: Uri,
        receipts: List<Receipt>
    ) {
        val rows = mutableListOf(
            listOf(
                "order_id",
                "created_at",
                "product_name",
                "qty",
                "price",
                "line_total",
                "payment",
                "comment",
                "order_total"
            )
        )

        receipts.forEach { r ->
            r.lines.forEach { l ->
                rows.add(
                    listOf(
                        r.id,
                        r.date,
                        l.name,
                        l.qty.toString(),
                        l.price.toString(),
                        (l.qty * l.price).toString(),
                        r.payment,
                        r.comment,
                        r.total.toString()
                    )
                )
            }
        }

        write(context, uri, rows, "Чеки")
    }

    private fun esc(s: String) =
        s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

    private fun write(
        context: Context,
        uri: Uri,
        rows: List<List<String>>,
        sheetName: String
    ) {
        val output = context.contentResolver.openOutputStream(uri)
            ?: error("Не удалось создать файл")

        ZipOutputStream(output).use { z ->

            fun entry(name: String, body: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(body.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }

            entry(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
</Types>"""
            )

            entry(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""
            )

            entry(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
<sheets><sheet name="${esc(sheetName)}" sheetId="1" r:id="rId1"/></sheets>
</workbook>"""
            )

            entry(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
</Relationships>"""
            )

            val body = buildString {
                append(
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                        "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">" +
                        "<sheetData>"
                )

                rows.forEachIndexed { ri, row ->
                    append("<row r=\"${ri + 1}\">")

                    row.forEachIndexed { ci, v ->
                        var n = ci + 1
                        var col = ""

                        while (n > 0) {
                            val rem = (n - 1) % 26
                            col = ('A' + rem) + col
                            n = (n - 1) / 26
                        }

                        append(
                            "<c r=\"$col${ri + 1}\" t=\"inlineStr\">" +
                                "<is><t xml:space=\"preserve\">" +
                                "${esc(v)}</t></is></c>"
                        )
                    }

                    append("</row>")
                }

                append("</sheetData></worksheet>")
            }

            entry("xl/worksheets/sheet1.xml", body)
        }
    }
}
