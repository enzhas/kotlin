package com.example.myapplication.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import com.example.myapplication.MainActivity
import com.example.myapplication.R
import com.example.myapplication.ShopApplication
import com.example.myapplication.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException
import java.io.IOException
import java.util.concurrent.TimeUnit

class OrderSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repository = (applicationContext as ShopApplication).repository
        return repository.syncLock.withLock { synchronize(repository) }
    }

    private suspend fun synchronize(repository: ShopRepository): Result {
        val session = repository.sessions.session.value ?: return Result.success()
        for (entry in repository.dao.pending(session.userId)) {
            if (repository.sessions.session.value != session) return Result.success()
            try {
                val order = entry.order
                val receipt = ShopApi.accounts.order("Bearer ${session.token}",
                    OrderRequest(order.id, order.name, order.phone, order.address, entry.lines))
                check(receipt.id == order.id && receipt.status == "ACCEPTED")
                repository.dao.setOrderStatus(order.id, "ACCEPTED")
                if (repository.sessions.session.value == session) notifyAccepted(order.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                repository.dao.setOrderStatus(entry.order.id, "PENDING", userMessage(e))
                if (e.code() == 401) {
                    repository.sessions.clear(session.token)
                    return Result.failure()
                }
                if (e.code() in 400..499 && e.code() != 429 && e.code() != 408) {
                    repository.dao.setOrderStatus(entry.order.id, "FAILED", userMessage(e))
                    continue
                }
                return Result.retry()
            } catch (e: IOException) {
                repository.dao.setOrderStatus(entry.order.id, "PENDING", userMessage(e))
                return Result.retry()
            } catch (e: Exception) {
                repository.dao.setOrderStatus(entry.order.id, "FAILED", userMessage(e))
            }
        }
        return Result.success()
    }

    private fun notifyAccepted(id: String) {
        val context = applicationContext
        if (Build.VERSION.SDK_INT >= 26) context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("orders", "Статус заказов", NotificationManager.IMPORTANCE_DEFAULT))
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val intent = Intent(context, MainActivity::class.java).putExtra("open_orders", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(context, id.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, "orders").setSmallIcon(R.drawable.ic_cart)
            .setContentTitle("Заказ принят сервером").setContentText("Заказ ${id.take(8)} успешно синхронизирован.")
            .setContentIntent(pending).setAutoCancel(true).build()
        try { NotificationManagerCompat.from(context).notify(id.hashCode(), notification) } catch (_: SecurityException) { /* Permission may be revoked while work runs. */ }
    }

    companion object {
        private val connected = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        fun enqueue(context: Context) {
            val work = OneTimeWorkRequestBuilder<OrderSyncWorker>().setConstraints(connected)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork("order-sync", ExistingWorkPolicy.APPEND_OR_REPLACE, work)
        }
        fun schedulePeriodic(context: Context) {
            val work = PeriodicWorkRequestBuilder<OrderSyncWorker>(15, TimeUnit.MINUTES).setConstraints(connected)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("order-sync-periodic", ExistingPeriodicWorkPolicy.KEEP, work)
        }
    }
}
