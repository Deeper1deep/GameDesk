package com.deeper.gamedesk.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ProductDao {
    @Query("SELECT * FROM products ORDER BY active DESC, category, name")
    fun observeAll(): Flow<List<Product>>

    @Query("SELECT * FROM products WHERE active = 1 ORDER BY category, name")
    fun observeActive(): Flow<List<Product>>

    @Query("SELECT * FROM products WHERE active = 1 AND trackStock = 1 AND stockQty <= lowStockThreshold ORDER BY name")
    fun observeLowStock(): Flow<List<Product>>

    @Query("SELECT * FROM products WHERE id = :id")
    suspend fun get(id: Long): Product?

    @Insert
    suspend fun insert(product: Product): Long

    @Update
    suspend fun update(product: Product)

    @Query("SELECT COUNT(*) FROM products WHERE active = 1 AND LOWER(name) = LOWER(:name) AND id != :exceptId")
    suspend fun countActiveWithName(name: String, exceptId: Long): Int

    /**
     * Takes [quantity] out of stock in one atomic statement. Returns 1 on success and 0 when the
     * product does not have enough stock. Products that do not track stock are never limited.
     */
    @Query(
        "UPDATE products SET stockQty = CASE WHEN trackStock = 1 THEN stockQty - :quantity ELSE stockQty END " +
            "WHERE id = :id AND (trackStock = 0 OR stockQty >= :quantity)",
    )
    suspend fun takeStock(id: Long, quantity: Int): Int

    /**
     * Puts [quantity] back (after a cancelled line or sale). Unconditional on purpose: the
     * caller passes the stock the line actually took at sale time
     * ([SessionItem.stockTakenQty] / [SaleItem.stockTakenQty]), so the product's *current*
     * trackStock flag must not decide whether the units come back. Returns 1 on success
     * and 0 when the product row is gone.
     */
    @Query("UPDATE products SET stockQty = stockQty + :quantity WHERE id = :id")
    suspend fun returnStockTaken(id: Long, quantity: Int): Int

    /**
     * Adds [quantity] to stock in one atomic statement (a supplier purchase). Products
     * that do not track stock are left alone, exactly like [takeStock] leaves them
     * alone on a sale. Returns 1 when the row exists, 0 when it is gone.
     */
    @Query(
        "UPDATE products SET stockQty = CASE WHEN trackStock = 1 THEN stockQty + :quantity ELSE stockQty END " +
            "WHERE id = :id",
    )
    suspend fun addStock(id: Long, quantity: Int): Int
}

@Dao
interface SaleDao {
    @Insert
    suspend fun insert(sale: Sale): Long

    @Update
    suspend fun update(sale: Sale)

    @Query("SELECT * FROM sales WHERE id = :id")
    suspend fun get(id: Long): Sale?

    /** The sale a replayed idempotency key belongs to, if any (v6: `sales.idempotencyKey`). */
    @Query("SELECT * FROM sales WHERE idempotencyKey = :key LIMIT 1")
    suspend fun findByKey(key: String): Sale?

    @Insert
    suspend fun insertItems(items: List<SaleItem>)

    @Query("SELECT * FROM sale_items WHERE saleId = :saleId ORDER BY id")
    suspend fun itemsOf(saleId: Long): List<SaleItem>

    @Query("SELECT * FROM sales WHERE createdAtWall >= :fromWall AND createdAtWall < :toWall ORDER BY id DESC")
    fun observeBetween(fromWall: Long, toWall: Long): Flow<List<Sale>>

    @Query(
        "SELECT COALESCE(SUM(totalMinor), 0) FROM sales " +
            "WHERE status = 'COMPLETED' AND createdAtWall >= :fromWall AND createdAtWall < :toWall",
    )
    fun observeRevenueBetween(fromWall: Long, toWall: Long): Flow<Long>
}

@Dao
interface ExpenseDao {
    @Insert
    suspend fun insert(expense: Expense): Long

    @Update
    suspend fun update(expense: Expense)

    @Query("SELECT * FROM expenses WHERE id = :id")
    suspend fun get(id: Long): Expense?

    @Query(
        "SELECT * FROM expenses WHERE voidedAtWall IS NULL AND spentAtWall >= :fromWall AND spentAtWall < :toWall " +
            "ORDER BY spentAtWall DESC, id DESC",
    )
    fun observeBetween(fromWall: Long, toWall: Long): Flow<List<Expense>>

    @Query(
        "SELECT COALESCE(SUM(amountMinor), 0) FROM expenses " +
            "WHERE voidedAtWall IS NULL AND spentAtWall >= :fromWall AND spentAtWall < :toWall",
    )
    fun observeTotalBetween(fromWall: Long, toWall: Long): Flow<Long>
}
