package com.example.myapplication.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.example.myapplication.ShopApplication
import com.example.myapplication.data.userMessage
import com.example.myapplication.model.ProductCategory
import com.example.myapplication.work.OrderSyncWorker
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException

class ShopViewModel(application: Application, private val savedState: SavedStateHandle) : AndroidViewModel(application) {
    private val repository = (application as ShopApplication).repository
    private val _uiState = MutableStateFlow(ShopUiState(
        query = savedState["query"] ?: "",
        category = savedState.get<String>("category")?.let(ProductCategory::valueOf),
        favoritesOnly = savedState["favoritesOnly"] ?: false
    ))
    val uiState = _uiState.asStateFlow()

    init {
        viewModelScope.launch { repository.products.collect { products -> _uiState.update { it.copy(products = products) } } }
        viewModelScope.launch { repository.selections.collect { rows -> _uiState.update { it.copy(
            favoriteIds = rows.filter { row -> row.favorite }.map { row -> row.productId }.toSet(),
            cart = rows.filter { row -> row.quantity > 0 }.associate { row -> row.productId to row.quantity }
        ) } } }
        viewModelScope.launch {
            repository.sessions.session.collectLatest { session ->
                _uiState.update { it.copy(signedIn = session != null, profile = null, orders = emptyList(), profileError = null) }
                if (session != null) {
                    OrderSyncWorker.enqueue(application)
                    coroutineScope {
                        launch { loadProfile() }
                        repository.dao.orders(session.userId).collect { orders -> _uiState.update { it.copy(orders = orders) } }
                    }
                }
            }
        }
        refresh()
    }

    fun refresh(force: Boolean = false) {
        if (_uiState.value.loading) return
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true, catalogError = null) }
            try { repository.refresh(force) }
            catch (e: Exception) { _uiState.update { it.copy(catalogError = userMessage(e)) } }
            finally { _uiState.update { it.copy(loading = false) } }
        }
    }
    fun clearMessage() { _uiState.update { it.copy(message = null) } }
    private fun edit(id: Long, toggle: Boolean = false, delta: Int = 0, remove: Boolean = false) {
        viewModelScope.launch {
            try { repository.editSelection(id, toggle, delta, remove) }
            catch (e: Exception) { _uiState.update { it.copy(message = userMessage(e)) } }
        }
    }
    fun toggleFavorite(id: Long) = edit(id, toggle = true)
    fun addToCart(id: Long) = edit(id, delta = 1)
    fun decreaseQuantity(id: Long) = edit(id, delta = -1)
    fun removeFromCart(id: Long) = edit(id, remove = true)
    fun updateQuery(query: String) { savedState["query"] = query; _uiState.update { it.copy(query = query) } }
    fun selectCategory(category: ProductCategory?) { savedState["category"] = category?.name; _uiState.update { it.copy(category = category) } }
    fun showFavorites(only: Boolean) { savedState["favoritesOnly"] = only; _uiState.update { it.copy(favoritesOnly = only) } }

    fun authenticate(register: Boolean, email: String, password: String, name: String) {
        if (_uiState.value.authLoading) return
        if (!validAccount(register, email, password, name)) {
            _uiState.update { it.copy(message = "Укажите корректный email, пароль 8–128 символов и имя 2–80 символов при регистрации.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(authLoading = true) }
            try { repository.authenticate(register, email, password, name) }
            catch (e: Exception) { _uiState.update { it.copy(message = userMessage(e)) } }
            finally { _uiState.update { it.copy(authLoading = false) } }
        }
    }
    private suspend fun loadProfile() {
        _uiState.update { it.copy(profileLoading = true, profileError = null) }
        try { val profile = repository.profile(); _uiState.update { it.copy(profile = profile) } }
        catch (e: Exception) { _uiState.update { it.copy(profileError = userMessage(e)) } }
        finally { _uiState.update { it.copy(profileLoading = false) } }
    }
    fun refreshProfile() { if (!_uiState.value.profileLoading) viewModelScope.launch { loadProfile() } }
    fun logout() {
        if (_uiState.value.authLoading) return
        viewModelScope.launch {
            _uiState.update { it.copy(authLoading = true) }
            try { repository.logout() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { _uiState.update { it.copy(message = "Вы вышли на этом устройстве. Сервер недоступен; удалённая сессия истечёт автоматически.") } }
            finally { _uiState.update { it.copy(authLoading = false) } }
        }
    }
    fun placeOrder(name: String, phone: String, address: String, onSuccess: () -> Unit) {
        if (_uiState.value.submitting) return
        if (!validDelivery(name, phone, address)) {
            _uiState.update { it.copy(message = "Проверьте имя, телефон и полный адрес.") }; return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(submitting = true) }
            try {
                repository.createOrder(name, phone, address)
                OrderSyncWorker.enqueue(getApplication())
                onSuccess()
            } catch (e: Exception) { _uiState.update { it.copy(message = userMessage(e)) } }
            finally { _uiState.update { it.copy(submitting = false) } }
        }
    }
    fun retryOrders() {
        if (!_uiState.value.signedIn) return
        OrderSyncWorker.enqueue(getApplication())
        _uiState.update { it.copy(message = "Синхронизация запланирована. При наличии сети заказы будут отправлены.") }
    }
    companion object {
        fun validDelivery(name: String, phone: String, address: String): Boolean =
            name.trim().length in 2..80 && phone.length <= 40 && phone.count(Char::isDigit) in 10..15 && address.trim().length in 8..300
        fun validAccount(register: Boolean, email: String, password: String, name: String): Boolean =
            email.trim().length <= 254 && Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+").matches(email.trim()) &&
                password.length in 8..128 && (!register || name.trim().length in 2..80)
    }
}
