package com.example.myapplication

import android.app.Application
import com.example.myapplication.data.*
import com.example.myapplication.work.OrderSyncWorker

class ShopApplication : Application() {
    val repository by lazy { ShopRepository(ShopDatabase.create(this), SessionStore(this)) }
    override fun onCreate() {
        super.onCreate()
        OrderSyncWorker.schedulePeriodic(this)
    }
}
