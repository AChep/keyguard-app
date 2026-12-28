package com.artemchep.keyguard.common.service.similarity.impl

import com.artemchep.keyguard.common.service.similarity.SimilarityService
import com.artemchep.keyguard.common.service.similarity.util.JaroWinklerStrategy

class SimilarityServiceImpl : SimilarityService {
    override fun forBatch(minimumScore: Float): SimilarityService = object : SimilarityService {
        private val scorer = JaroWinklerStrategy.Batch(minimumScore)

        override fun score(a: String, b: String) = scorer.score(a, b).toFloat()
    }

    override fun score(
        a: String,
        b: String,
    ): Float = JaroWinklerStrategy.score(a, b).toFloat()
}
