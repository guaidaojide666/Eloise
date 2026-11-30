package com.eloise.app.core.provider

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Portable evaluation of the released, trained sklearn HistGradientBoostingRegressor. */
@Serializable
data class PronunciationRegressor(val initial: Double, val learningRate: Double, val trees: List<Tree>) {
    @Serializable
    data class Tree(val left: List<Int>, val right: List<Int>, val feature: List<Int>,
                    val threshold: List<Double>, val value: List<Double>)

    fun predict(features: FloatArray): Double {
        var prediction = initial
        trees.forEach { tree ->
            var node = 0
            while (tree.left[node] != -1) {
                node = if (features[tree.feature[node]] <= tree.threshold[node]) tree.left[node] else tree.right[node]
            }
            prediction += learningRate * tree.value[node]
        }
        require(prediction.isFinite())
        return prediction.coerceIn(0.0, 2.0)
    }

    companion object {
        fun parse(json: String): PronunciationRegressor = Json.decodeFromString(json)
    }
}
