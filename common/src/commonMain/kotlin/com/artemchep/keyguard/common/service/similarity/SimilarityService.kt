package com.artemchep.keyguard.common.service.similarity

interface SimilarityService {
    /** A fresh serial scorer. Scores below [minimumScore] may be returned as zero. */
    fun forBatch(minimumScore: Float = 0f): SimilarityService = this

    fun score(
        a: String,
        b: String,
    ): Float
}
