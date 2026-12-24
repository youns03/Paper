package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updatedAt DESC")
    fun observeAllProjects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :id LIMIT 1")
    suspend fun getProjectById(id: String): ProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(project: ProjectEntity)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteProjectById(id: String)

    @Query("SELECT * FROM document_versions WHERE projectId = :projectId ORDER BY createdAt DESC")
    fun observeVersions(projectId: String): Flow<List<VersionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVersion(version: VersionEntity)

    @Query("DELETE FROM document_versions WHERE projectId = :projectId")
    suspend fun deleteVersionsForProject(projectId: String)

    @Query("SELECT * FROM document_pages WHERE projectId = :projectId ORDER BY pageIndex ASC")
    suspend fun getPagesForProject(projectId: String): List<DocumentPageEntity>

    @Query("SELECT * FROM document_pages WHERE projectId = :projectId AND pageIndex = :pageIndex LIMIT 1")
    suspend fun getPageForProject(projectId: String, pageIndex: Int): DocumentPageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPage(page: DocumentPageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPages(pages: List<DocumentPageEntity>)

    @Query("DELETE FROM document_pages WHERE projectId = :projectId")
    suspend fun deletePagesForProject(projectId: String)

    @Transaction
    suspend fun replaceProjectAndPages(project: ProjectEntity, pages: List<DocumentPageEntity>) {
        upsertProject(project)
        deletePagesForProject(project.id)
        if (pages.isNotEmpty()) upsertPages(pages)
    }

    @Transaction
    suspend fun upsertProjectAndPage(project: ProjectEntity, page: DocumentPageEntity) {
        upsertProject(project)
        upsertPage(page)
    }

    @Transaction
    suspend fun deleteProjectData(projectId: String) {
        deleteVersionsForProject(projectId)
        deletePagesForProject(projectId)
        deleteProjectById(projectId)
    }
}
