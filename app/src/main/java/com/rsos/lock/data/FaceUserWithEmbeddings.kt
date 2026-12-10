package com.rsos.lock.data

import androidx.room.Embedded
import androidx.room.Relation

/**
 * One-to-many Room projection pairing a [FaceUser] with all of its enrolled [FaceEmbedding] rows.
 */
data class FaceUserWithEmbeddings(
    @Embedded
    val user: FaceUser,
    @Relation(
        parentColumn = "id",
        entityColumn = "userId"
    )
    val embeddings: List<FaceEmbedding>
)
