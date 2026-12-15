package com.example.myapplication

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.myapplication.model.*
import com.example.myapplication.ui.ShopScreen
import com.example.myapplication.ui.theme.MyApplicationTheme
import com.example.myapplication.viewmodel.ShopUiState
import org.junit.Rule
import org.junit.Test

// UI tests provide their own input, so they never depend on a live API or user account.
class ShopScreenTest {
    @get:Rule val compose = createComposeRule()
    @Test fun cachedProductAndNetworkErrorAreVisibleTogether() {
        val product = Product(42, "Cached phone", "Offline description", 1999, ProductCategory.SMARTPHONES)
        compose.setContent {
            MyApplicationTheme {
                ShopScreen(ShopUiState(products = listOf(product), catalogError = "Network unavailable"),
                    {}, {}, {}, {}, {}, {}, {})
            }
        }
        compose.onNodeWithText("Network unavailable").assertExists()
        compose.onNodeWithTag("shop_list").performScrollToNode(hasText("Cached phone"))
        compose.onNodeWithText("Cached phone").assertExists()
        compose.onNodeWithTag("nav_profile").assertExists()
    }
}
