package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val title: String,
    val sourceFileName: String,
    val pageCount: Int,
    val blockCount: Int,
    val fileSizeBytes: Long,
    val languagesCsv: String,
    val reconstructionMode: String,
    val templateId: String,
    val status: String,
    val averageConfidence: Float,
    val thumbnailPath: String?,
    val hasIssues: Boolean,
    val updatedAt: Long,
    val documentJson: String
)

@Entity(tableName = "document_versions")
data class VersionEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val label: String,
    val createdAt: Long,
    val snapshotJson: String
)

@Entity(
    tableName = "document_pages",
    primaryKeys = ["projectId", "pageIndex"],
    indices = [Index(value = ["projectId"])]
)
data class DocumentPageEntity(
    val projectId: String,
    val pageIndex: Int,
    val pageJson: String
)
