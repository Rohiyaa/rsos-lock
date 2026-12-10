package com.rsos.lock.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Registered local user profile for passive lock-screen greeting personalization.
 * This entity never participates in device authentication or PIN/lock security.
 */
@Entity(tableName = "face_users")
data class FaceUser(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    val createdAt: Long = System.currentTimeMillis(),
    val isActive: Boolean = true
)
