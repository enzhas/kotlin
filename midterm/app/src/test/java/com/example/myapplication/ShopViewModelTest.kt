package com.example.myapplication

import com.example.myapplication.model.*
import com.example.myapplication.viewmodel.ShopUiState
import com.example.myapplication.viewmodel.ShopViewModel
import org.junit.Assert.*
import org.junit.Test

class ShopViewModelTest {
    private val phone = Product(1, "Phone", "Compact", 15999, ProductCategory.SMARTPHONES)
    private val laptop = Product(2, "Laptop", "Work", 99999, ProductCategory.LAPTOPS)

    @Test fun filtersCombineWithoutChangingCart() {
        val state = ShopUiState(products = listOf(phone, laptop), query = " PHONE ",
            category = ProductCategory.SMARTPHONES, favoritesOnly = true,
            favoriteIds = setOf(1), cart = mapOf(2L to 2))
        assertEquals(listOf(phone), state.visibleProducts)
        assertEquals(2, state.cartCount)
        assertEquals(199998L, state.cartTotal)
        assertTrue(state.copy(favoriteIds = emptySet()).visibleProducts.isEmpty())
    }
    @Test fun totalsUseIntegerCentsAndIgnoreZeroQuantities() {
        val state = ShopUiState(products = listOf(phone, laptop), cart = mapOf(1L to 3, 2L to 0))
        assertEquals(47997L, state.cartTotal)
        assertEquals(3, state.cartCount)
        assertEquals(1, state.cartItems.size)
    }
    @Test fun deliveryValidationChecksBounds() {
        assertTrue(ShopViewModel.validDelivery("AB", "+7 700 123 45 67", "Street 10"))
        assertFalse(ShopViewModel.validDelivery("A", "123", "short"))
        assertFalse(ShopViewModel.validDelivery("AB", "1".repeat(16), "Street 10"))
        assertFalse(ShopViewModel.validDelivery("AB", "1".repeat(11), "x".repeat(301)))
    }
    @Test fun accountValidationDoesNotRequireNameForLogin() {
        val email = "student@example.org"
        assertTrue(ShopViewModel.validAccount(false, email, "a".repeat(8), ""))
        assertFalse(ShopViewModel.validAccount(true, email, "a".repeat(8), ""))
        assertFalse(ShopViewModel.validAccount(true, "invalid", "a".repeat(8), "AB"))
        assertFalse(ShopViewModel.validAccount(true, email, "short", "AB"))
        assertFalse(ShopViewModel.validAccount(true, email, "a".repeat(129), "AB"))
    }
}
