package com.rsos.lock.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface FaceUserDao {

    @Transaction
    @Query("SELECT * FROM face_users ORDER BY createdAt ASC, id ASC")
    suspend fun getAllUsersWithEmbeddings(): List<FaceUserWithEmbeddings>

    @Transaction
    @Query("SELECT * FROM face_users WHERE isActive = 1 ORDER BY createdAt ASC, id ASC")
    suspend fun getActiveUsersWithEmbeddings(): List<FaceUserWithEmbeddings>

    @Transaction
    @Query("SELECT * FROM face_users WHERE id = :userId LIMIT 1")
    suspend fun getUserWithEmbeddings(userId: Long): FaceUserWithEmbeddings?

    @Query("SELECT COUNT(*) FROM face_users WHERE isActive = 1")
    suspend fun getActiveUserCount(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertUser(user: FaceUser): Long

    @Query("UPDATE face_users SET name = :newName WHERE id = :userId")
    suspend fun updateUserName(userId: Long, newName: String)

    @Query("UPDATE face_users SET isActive = :active WHERE id = :userId")
    suspend fun setUserActive(userId: Long, active: Boolean)

    @Query("DELETE FROM face_users WHERE id = :userId")
    suspend fun deleteUserById(userId: Long)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEmbeddings(embeddings: List<FaceEmbedding>)

    @Query("DELETE FROM face_embeddings WHERE userId = :userId")
    suspend fun deleteEmbeddingsForUser(userId: Long)

    @Transaction
    suspend fun insertUserWithEmbeddings(user: FaceUser, embeddings: List<FaceEmbedding>): Long {
        val userId = insertUser(user)
        val bound = embeddings.map { it.copy(userId = userId) }
        insertEmbeddings(bound)
        return userId
    }

    @Transaction
    suspend fun replaceEmbeddingsForUser(userId: Long, embeddings: List<FaceEmbedding>) {
        deleteEmbeddingsForUser(userId)
        insertEmbeddings(embeddings.map { it.copy(userId = userId) })
    }
}
