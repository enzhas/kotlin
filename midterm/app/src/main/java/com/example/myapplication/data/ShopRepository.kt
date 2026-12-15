package com.example.myapplication.data

import androidx.room.withTransaction
import com.example.myapplication.model.Product
import com.example.myapplication.model.ProductCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToLong

class ShopRepository(val database: ShopDatabase, val sessions: SessionStore) {
    val dao = database.dao()
    private val refreshLock = Mutex()
    val syncLock = Mutex()
    private var refreshedAt = 0L
    val products = dao.products().map { rows -> rows.map {
        Product(it.id, it.name, it.description, it.price, ProductCategory.valueOf(it.category))
    } }
    val selections = dao.selections()


    suspend fun refresh(force: Boolean = false) = refreshLock.withLock {
        if (!force && System.currentTimeMillis() - refreshedAt < 5 * 60_000) return@withLock
        val categories = mapOf("smartphones" to ProductCategory.SMARTPHONES, "laptops" to ProductCategory.LAPTOPS,
            "mobile-accessories" to ProductCategory.AUDIO, "kitchen-accessories" to ProductCategory.HOME)
        val rows = ShopApi.catalog.products().products.mapNotNull { dto ->
            categories[dto.category]?.let { category ->
                require(dto.id > 0 && dto.price.isFinite() && dto.price >= 0 && dto.title.isNotBlank())
                ProductEntity(dto.id, dto.title, dto.description, (dto.price * 100).roundToLong(), category.name)
            }
        }
        check(rows.isNotEmpty()) { "Каталог сервера пуст. Сохранённые товары доступны." }
        // Upsert preserves foreign keys, favorites and cart. Never replace/delete cached selections on refresh.
        dao.saveProducts(rows)
        refreshedAt = System.currentTimeMillis()
    }

    suspend fun editSelection(id: Long, favoriteToggle: Boolean = false, quantityChange: Int = 0, remove: Boolean = false) {
        database.withTransaction {
            if (dao.product(id) == null) return@withTransaction
            val old = dao.selection(id) ?: SelectionEntity(id)
            val row = old.copy(favorite = if (favoriteToggle) !old.favorite else old.favorite,
                quantity = if (remove) 0 else (old.quantity + quantityChange).coerceIn(0, 99))
            if (!row.favorite && row.quantity == 0) dao.deleteSelection(id) else dao.saveSelection(row)
        }
    }

    suspend fun createOrder(name: String, phone: String, address: String): String {
        val session = sessions.session.value ?: error("Войдите, чтобы оформить заказ")
        val id = UUID.randomUUID().toString()
        database.withTransaction {
            check(sessions.session.value == session) { "Сессия изменилась. Войдите снова." }
            val selected = dao.selections().first().filter { it.quantity > 0 }
            check(selected.isNotEmpty()) { "Корзина пуста" }
            val lines = selected.map { row ->
                val product = checkNotNull(dao.product(row.productId))
                OrderLineEntity(id, product.id, product.name, product.price, row.quantity)
            }
            dao.insertOrder(OrderEntity(id, session.userId, System.currentTimeMillis(), name.trim(), phone.trim(),
                address.trim(), lines.sumOf { it.price * it.quantity }))
            dao.insertLines(lines)
            dao.clearCart()
        }
        return id
    }

    suspend fun authenticate(register: Boolean, email: String, password: String, name: String) {
        val credentials = Credentials(email.trim(), password, name.trim())
        val response = if (register) ShopApi.accounts.register(credentials) else ShopApi.accounts.login(credentials)
        sessions.save(response)
    }
    suspend fun profile(): UserProfile {
        val session = sessions.session.value ?: error("Необходимо войти")
        try { return ShopApi.accounts.profile("Bearer ${session.token}") }
        catch (e: HttpException) {
            if (e.code() == 401) sessions.clear(session.token)
            throw e
        }
    }
    suspend fun logout() {
        val session = sessions.session.value ?: return
        try { ShopApi.accounts.logout("Bearer ${session.token}") }
        finally { sessions.clear(session.token) }
    }
}

fun userMessage(error: Exception): String = when (error) {
    is CancellationException -> throw error
    is HttpException -> when (error.code()) {
        401 -> "Неверные данные или сессия истекла. Войдите снова."
        409 -> "Этот email уже зарегистрирован."
        422, 400 -> "Проверьте введённые данные."
        429 -> "Слишком много попыток. Попробуйте позже."
        else -> "Ошибка сервера (${error.code()}). Попробуйте снова."
    }
    is IOException -> "Нет связи с сервером. Проверьте интернет и запуск backend. Сохранённые данные доступны офлайн."
    else -> error.message ?: "Не удалось выполнить действие. Попробуйте снова."
}
