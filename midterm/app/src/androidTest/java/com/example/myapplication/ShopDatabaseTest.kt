package com.example.myapplication

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.example.myapplication.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ShopDatabaseTest {
    @Test fun cacheRefreshPreservesSelectionsAndOrdersHaveOwnedLines() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
        try {
            val dao = db.dao()
            dao.saveProducts(listOf(ProductEntity(42, "Phone", "Cached", 1999, "SMARTPHONES")))
            dao.saveSelection(SelectionEntity(42, true, 2))
            dao.saveProducts(listOf(ProductEntity(42, "Phone updated", "Remote refresh", 2099, "SMARTPHONES")))
            assertEquals(SelectionEntity(42, true, 2), dao.selections().first().single())
            db.withTransaction {
                dao.insertOrder(OrderEntity("order", "owner", 1, "AB", "12345678901", "Street 10", 3998))
                dao.insertLines(listOf(OrderLineEntity("order", 42, "Phone", 1999, 2)))
                dao.clearCart()
            }
            assertEquals(0, dao.selections().first().single().quantity)
            assertTrue(dao.orders("other").first().isEmpty())
            assertEquals(1999L, dao.orders("owner").first().single().lines.single().price)
            dao.setOrderStatus("order", "ACCEPTED")
            assertTrue(dao.pending("owner").isEmpty())
            dao.deleteSelection(42)
            assertTrue(dao.selections().first().isEmpty())
        } finally { db.close() }
    }

    @Test fun sampleCatalogIsAddedOnceAndPreservesUserData() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
        try {
            val dao = db.dao()
            SampleCatalog.populate(db.openHelper.writableDatabase)
            val products = dao.products().first()
            assertEquals(48, products.size)
            assertEquals(4, products.map { it.category }.toSet().size)
            assertTrue(products.all { it.price > 0 && it.description.isNotBlank() })
            val edited = products.first().copy(name = "Saved product")
            dao.saveProducts(listOf(edited))
            dao.saveSelection(SelectionEntity(edited.id, true, 2))
            SampleCatalog.populate(db.openHelper.writableDatabase)
            assertEquals(48, dao.products().first().size)
            assertEquals(edited, dao.product(edited.id))
            assertEquals(SelectionEntity(edited.id, true, 2), dao.selection(edited.id))
        } finally { db.close() }
    }

    @Test fun databaseSurvivesReopening() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test.db"
        context.deleteDatabase(name)
        fun open() = Room.databaseBuilder(context, ShopDatabase::class.java, name).build()
        val first = open()
        first.dao().saveProducts(listOf(ProductEntity(42, "Phone", "Cached", 1999, "SMARTPHONES")))
        first.dao().saveSelection(SelectionEntity(42, true, 3))
        first.close()
        val second = open()
        try {
            assertEquals(3, second.dao().selections().first().single().quantity)
            assertEquals("Phone", second.dao().products().first().single().name)
        } finally { second.close(); context.deleteDatabase(name) }
    }

    @Test fun migrationAddsErrorWithoutLosingExistingOrder() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-test.db"
        context.deleteDatabase(name)
        // A version-1 file, before the order error column existed.
        context.openOrCreateDatabase(name, 0, null).use { old ->
            old.execSQL("CREATE TABLE products (id INTEGER NOT NULL PRIMARY KEY, name TEXT NOT NULL, description TEXT NOT NULL, price INTEGER NOT NULL, category TEXT NOT NULL)")
            old.execSQL("CREATE TABLE selections (productId INTEGER NOT NULL PRIMARY KEY, favorite INTEGER NOT NULL, quantity INTEGER NOT NULL, FOREIGN KEY(productId) REFERENCES products(id) ON DELETE CASCADE)")
            old.execSQL("CREATE TABLE orders (id TEXT NOT NULL PRIMARY KEY, ownerId TEXT NOT NULL, createdAt INTEGER NOT NULL, name TEXT NOT NULL, phone TEXT NOT NULL, address TEXT NOT NULL, total INTEGER NOT NULL, status TEXT NOT NULL)")
            old.execSQL("CREATE TABLE order_lines (orderId TEXT NOT NULL, productId INTEGER NOT NULL, name TEXT NOT NULL, price INTEGER NOT NULL, quantity INTEGER NOT NULL, PRIMARY KEY(orderId, productId), FOREIGN KEY(orderId) REFERENCES orders(id) ON DELETE CASCADE)")
            old.execSQL("INSERT INTO orders VALUES ('old', 'owner', 1, 'AB', '12345678901', 'Street 10', 1999, 'PENDING')")
            old.version = 1
        }
        val upgraded = Room.databaseBuilder(context, ShopDatabase::class.java, name)
            .addMigrations(ShopDatabase.MIGRATION_1_2).build()
        try {
            val order = upgraded.dao().orders("owner").first().single().order
            assertEquals("old", order.id)
            assertEquals("", order.error)
            assertEquals(1999L, order.total)
        } finally { upgraded.close(); context.deleteDatabase(name) }
    }
}
