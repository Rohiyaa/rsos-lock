package com.rsos.lock.data

import android.content.Context
import android.os.UserManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class EnrolledUserEmbeddings(
    val user: FaceUser,
    val embeddings: List<FloatArray>
)

data class FaceUserSummary(
    val user: FaceUser,
    val sampleCount: Int
)

/**
 * Local application-private repository for enrolled user profiles and encrypted face embeddings.
 */
class FaceRepository private constructor(
    private val appContext: Context,
    private val cipher: EmbeddingCipher = AndroidKeystoreEmbeddingCipher()
) {

    private val userManager: UserManager? =
        appContext.getSystemService(Context.USER_SERVICE) as? UserManager

    private fun isCredentialStorageUnlocked(): Boolean {
        return userManager?.isUserUnlocked != false
    }

    private fun daoOrNull(): FaceUserDao? {
        if (!isCredentialStorageUnlocked()) return null
        return FaceDatabase.getInstance(appContext).faceUserDao()
    }

    suspend fun hasActiveEnrolledUsers(): Boolean = withContext(Dispatchers.IO) {
        val dao = daoOrNull() ?: return@withContext false
        try {
            dao.getActiveUserCount() > 0
        } catch (_: Exception) {
            false
        }
    }

    suspend fun getAllUsersSummary(): List<FaceUserSummary> = withContext(Dispatchers.IO) {
        val dao = daoOrNull() ?: return@withContext emptyList()
        try {
            dao.getAllUsersWithEmbeddings().map { row ->
                FaceUserSummary(
                    user = row.user,
                    sampleCount = row.embeddings.size
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getActiveEnrolledUsers(): List<EnrolledUserEmbeddings> = withContext(Dispatchers.IO) {
        val dao = daoOrNull() ?: return@withContext emptyList()
        try {
            dao.getActiveUsersWithEmbeddings().mapNotNull { row ->
                val vectors = row.embeddings.mapNotNull { entity ->
                    try {
                        cipher.decrypt(entity.embedding)
                    } catch (_: Exception) {
                        null
                    }
                }
                if (vectors.isEmpty()) {
                    null
                } else {
                    EnrolledUserEmbeddings(user = row.user, embeddings = vectors)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getUserSummary(userId: Long): FaceUserSummary? = withContext(Dispatchers.IO) {
        val dao = daoOrNull() ?: return@withContext null
        try {
            dao.getUserWithEmbeddings(userId)?.let { row ->
                FaceUserSummary(user = row.user, sampleCount = row.embeddings.size)
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun registerUser(name: String, embeddings: List<FloatArray>): Long =
        withContext(Dispatchers.IO) {
            val trimmed = name.trim()
            require(trimmed.isNotEmpty()) { "User name cannot be blank" }
            require(embeddings.isNotEmpty()) { "At least one face embedding is required" }

            val dao = daoOrNull() ?: error("Device credential storage is locked")
            val now = System.currentTimeMillis()
            val user = FaceUser(name = trimmed, createdAt = now, isActive = true)
            val entities = embeddings.map { vector ->
                FaceEmbedding(
                    userId = 0L,
                    embedding = cipher.encrypt(vector),
                    createdAt = now
                )
            }
            dao.insertUserWithEmbeddings(user, entities)
        }

    suspend fun replaceUserEmbeddings(userId: Long, embeddings: List<FloatArray>) =
        withContext(Dispatchers.IO) {
            require(embeddings.isNotEmpty()) { "At least one face embedding is required" }
            val dao = daoOrNull() ?: error("Device credential storage is locked")
            val now = System.currentTimeMillis()
            val entities = embeddings.map { vector ->
                FaceEmbedding(
                    userId = userId,
                    embedding = cipher.encrypt(vector),
                    createdAt = now
                )
            }
            dao.replaceEmbeddingsForUser(userId, entities)
            dao.setUserActive(userId, true)
        }

    suspend fun updateUserName(userId: Long, newName: String) = withContext(Dispatchers.IO) {
        val trimmed = newName.trim()
        require(trimmed.isNotEmpty()) { "User name cannot be blank" }
        val dao = daoOrNull() ?: return@withContext
        dao.updateUserName(userId, trimmed)
    }

    suspend fun setUserActive(userId: Long, active: Boolean) = withContext(Dispatchers.IO) {
        val dao = daoOrNull() ?: return@withContext
        dao.setUserActive(userId, active)
    }

    suspend fun deleteUser(userId: Long) = withContext(Dispatchers.IO) {
        val dao = daoOrNull() ?: return@withContext
        dao.deleteUserById(userId)
    }

    companion object {
        @Volatile
        private var instance: FaceRepository? = null

        fun getInstance(context: Context): FaceRepository {
            return instance ?: synchronized(this) {
                instance ?: FaceRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
