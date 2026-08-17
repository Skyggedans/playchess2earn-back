package com.playchess2earn.chess.fairplay

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The handful of statistics the signals need, kept framework-free so they unit
 * test directly — the same reason `PuzzleValidator` is a plain object.
 *
 * Everything returns null rather than a neutral number when there is not enough
 * data. A signal that quietly reports zero for "I could not tell" is worse than
 * one that admits it: zero is a strong claim of innocence, and it would be
 * averaged into a verdict as if it were evidence.
 */
object Statistics {
    fun mean(values: List<Double>): Double? = if (values.isEmpty()) null else values.sum() / values.size

    /** Sample standard deviation; null below two observations. */
    fun stdev(values: List<Double>): Double? {
        if (values.size < 2) return null

        val average = values.sum() / values.size
        val variance = values.sumOf { (it - average) * (it - average) } / (values.size - 1)

        return sqrt(variance)
    }

    /**
     * Spread relative to level. Null when the mean is at or below zero, where the
     * ratio stops meaning anything.
     */
    fun coefficientOfVariation(values: List<Double>): Double? {
        val average = mean(values) ?: return null

        if (average <= 0.0) return null

        val deviation = stdev(values) ?: return null

        return deviation / average
    }

    /**
     * Spearman's rank correlation.
     *
     * Rank-based on purpose: think times are heavy-tailed — one twelve-minute
     * think would dominate a Pearson correlation on its own — and the difficulty
     * proxy is ordinal at best, so only the ordering of both is trustworthy.
     *
     * Null when either series is constant, since rank correlation is undefined
     * there rather than zero.
     */
    fun spearman(
        xs: List<Double>,
        ys: List<Double>,
    ): Double? {
        if (xs.size != ys.size || xs.size < 3) return null

        val rankX = ranks(xs) ?: return null
        val rankY = ranks(ys) ?: return null

        val meanX = rankX.sum() / rankX.size
        val meanY = rankY.sum() / rankY.size

        var covariance = 0.0
        var varianceX = 0.0
        var varianceY = 0.0

        rankX.indices.forEach { index ->
            val dx = rankX[index] - meanX
            val dy = rankY[index] - meanY

            covariance += dx * dy
            varianceX += dx * dx
            varianceY += dy * dy
        }

        if (varianceX == 0.0 || varianceY == 0.0) return null

        return covariance / sqrt(varianceX * varianceY)
    }

    /** Fractional ranks, ties averaged. Null when every value is identical. */
    private fun ranks(values: List<Double>): List<Double>? {
        val order = values.indices.sortedBy { values[it] }
        val result = MutableList(values.size) { 0.0 }
        var index = 0

        while (index < order.size) {
            var last = index

            while (last + 1 < order.size && values[order[last + 1]] == values[order[index]]) {
                last += 1
            }

            // Ranks are 1-based; a tied block shares the average of its positions.
            val shared = (index + last + 2) / 2.0

            (index..last).forEach { result[order[it]] = shared }

            index = last + 1
        }

        return if (result.distinct().size < 2) null else result
    }

    /**
     * How far [observed] successes out of [trials] sit above what probability
     * [expected] predicts, in standard deviations.
     *
     * This is what bounds small samples structurally: twelve-for-twelve cannot
     * reach the z that forty-of-forty-eight does, so a short lucky run cannot
     * impersonate a sustained pattern.
     */
    fun binomialZ(
        observed: Int,
        trials: Int,
        expected: Double,
    ): Double? {
        if (trials <= 0 || expected <= 0.0 || expected >= 1.0) return null

        val deviation = sqrt(trials * expected * (1.0 - expected))

        if (deviation <= 0.0) return null

        return (observed - trials * expected) / deviation
    }

    /** Mean after discarding the single largest value; null below two values. */
    fun meanDroppingHighest(values: List<Double>): Double? {
        if (values.size < 2) return null

        val highest = values.max()
        val remaining = values.toMutableList()

        remaining.remove(highest)

        return mean(remaining)
    }

    fun clamp(
        value: Double,
        low: Double,
        high: Double,
    ): Double = value.coerceIn(low, high)

    /**
     * Maps [value] onto 0..1 where [atZero] scores 0 and [atOne] scores 1.
     *
     * [atOne] may sit below [atZero], which is how "less of this is worse" reads
     * without every caller inverting its own arithmetic.
     */
    fun scale(
        value: Double,
        atZero: Double,
        atOne: Double,
    ): Double? {
        val span = atOne - atZero

        if (abs(span) < 1e-9) return null

        return clamp((value - atZero) / span, 0.0, 1.0)
    }
}
