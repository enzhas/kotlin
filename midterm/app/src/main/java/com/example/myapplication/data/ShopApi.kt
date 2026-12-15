package com.example.myapplication.data

import retrofit2.http.*
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import com.example.myapplication.BuildConfig

data class ProductDto(val id: Long, val title: String, val description: String, val price: Double, val category: String)
data class CatalogDto(val products: List<ProductDto>)
interface CatalogApi {
    @GET("products") suspend fun products(@Query("limit") limit: Int = 0): CatalogDto
}

data class Credentials(val email: String, val password: String, val name: String = "")
data class UserProfile(val id: String, val name: String, val email: String, val createdAt: Long)
data class AuthResponse(val token: String, val user: UserProfile)
data class OrderRequest(val id: String, val name: String, val phone: String, val address: String, val lines: List<OrderLineEntity>)
data class OrderReceipt(val id: String, val status: String)
interface AccountApi {
    @POST("auth/register") suspend fun register(@Body credentials: Credentials): AuthResponse
    @POST("auth/login") suspend fun login(@Body credentials: Credentials): AuthResponse
    @GET("me") suspend fun profile(@Header("Authorization") auth: String): UserProfile
    @POST("auth/logout") suspend fun logout(@Header("Authorization") auth: String)
    @POST("orders") suspend fun order(@Header("Authorization") auth: String, @Body order: OrderRequest): OrderReceipt
}

object ShopApi {
    private fun retrofit(url: String): Retrofit = Retrofit.Builder().baseUrl(url)
        .client(OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS).build())
        .addConverterFactory(GsonConverterFactory.create()).build()
    val catalog: CatalogApi = retrofit("https://dummyjson.com/").create(CatalogApi::class.java)
    val accounts: AccountApi = retrofit(BuildConfig.BACKEND_URL).create(AccountApi::class.java)
}
