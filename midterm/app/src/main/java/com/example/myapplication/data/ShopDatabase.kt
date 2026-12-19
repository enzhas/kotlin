package com.example.myapplication.data

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "products")
data class ProductEntity(
    @PrimaryKey val id: Long, val name: String, val description: String,
    val price: Long, val category: String
)

// The product is cached once; this row contains only the local user's choices.
@Entity(tableName = "selections", foreignKeys = [ForeignKey(
    entity = ProductEntity::class, parentColumns = ["id"], childColumns = ["productId"],
    onDelete = ForeignKey.CASCADE
)])
data class SelectionEntity(@PrimaryKey val productId: Long, val favorite: Boolean = false, val quantity: Int = 0)

@Entity(tableName = "orders")
data class OrderEntity(
    @PrimaryKey val id: String, val ownerId: String, val createdAt: Long,
    val name: String, val phone: String, val address: String, val total: Long,
    val status: String = "PENDING", @ColumnInfo(defaultValue = "''") val error: String = ""
)

@Entity(tableName = "order_lines", primaryKeys = ["orderId", "productId"],
    foreignKeys = [ForeignKey(entity = OrderEntity::class, parentColumns = ["id"],
        childColumns = ["orderId"], onDelete = ForeignKey.CASCADE)])
data class OrderLineEntity(val orderId: String, val productId: Long, val name: String, val price: Long, val quantity: Int)

data class OrderWithLines(
    @Embedded val order: OrderEntity,
    @Relation(parentColumn = "id", entityColumn = "orderId") val lines: List<OrderLineEntity>
)

@Dao
interface ShopDao {
    @Query("SELECT * FROM products ORDER BY id") fun products(): Flow<List<ProductEntity>>
    @Query("SELECT * FROM selections") fun selections(): Flow<List<SelectionEntity>>
    @Upsert suspend fun saveProducts(products: List<ProductEntity>)
    @Query("SELECT * FROM selections WHERE productId = :id") suspend fun selection(id: Long): SelectionEntity?
    @Upsert suspend fun saveSelection(selection: SelectionEntity)
    @Query("DELETE FROM selections WHERE productId = :id") suspend fun deleteSelection(id: Long)
    @Query("UPDATE selections SET quantity = 0") suspend fun clearCart()
    @Query("SELECT * FROM products WHERE id = :id") suspend fun product(id: Long): ProductEntity?
    @Transaction @Query("SELECT * FROM orders WHERE ownerId = :owner ORDER BY createdAt DESC")
    fun orders(owner: String): Flow<List<OrderWithLines>>
    @Transaction @Query("SELECT * FROM orders WHERE ownerId = :owner AND status = 'PENDING'")
    suspend fun pending(owner: String): List<OrderWithLines>
    @Insert suspend fun insertOrder(order: OrderEntity)
    @Insert suspend fun insertLines(lines: List<OrderLineEntity>)
    @Query("UPDATE orders SET status = :status, error = :error WHERE id = :id")
    suspend fun setOrderStatus(id: String, status: String, error: String = "")
}

@Database(entities = [ProductEntity::class, SelectionEntity::class, OrderEntity::class, OrderLineEntity::class], version = 2, exportSchema = true)
abstract class ShopDatabase : RoomDatabase() {
    abstract fun dao(): ShopDao
    companion object {
        // Version 2 adds a visible synchronization error without deleting any user data.
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE orders ADD COLUMN error TEXT NOT NULL DEFAULT ''")
            }
        }
        fun create(context: Context): ShopDatabase = Room.databaseBuilder(
            context, ShopDatabase::class.java, "shop.db"
        ).addMigrations(MIGRATION_1_2).addCallback(object : Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                SampleCatalog.populate(db)
            }
        }).build()
    }
}
