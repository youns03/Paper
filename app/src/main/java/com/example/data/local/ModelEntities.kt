package com.example.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "installed_models")
data class InstalledModelEntity(
    @PrimaryKey val modelId: String,
    val version: String,
    val source: String,
    val installState: String,
    val localPath: String,
    val fileSizeBytes: Long,
    val expectedBytes: Long,
    val downloadedBytes: Long,
    val sha256: String?,
    val runtimeVersion: String,
    val verifiedAt: Long,
    val errorMessage: String?,
    val updatedAt: Long
)

@Dao
interface ModelDao {
    @Query("SELECT * FROM installed_models")
    fun observeAllModels(): Flow<List<InstalledModelEntity>>

    @Query("SELECT * FROM installed_models")
    suspend fun getAllModelsOnce(): List<InstalledModelEntity>

    @Query("SELECT * FROM installed_models WHERE modelId = :modelId LIMIT 1")
    suspend fun getById(modelId: String): InstalledModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: InstalledModelEntity)

    @Query("DELETE FROM installed_models WHERE modelId = :modelId")
    suspend fun deleteById(modelId: String)
}
