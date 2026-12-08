package com.aivision.core.track

import com.aivision.core.model.Box

/**
 * Constant-velocity Kalman filter over (centre x, centre y, aspect, height), with the noise model used by
 * SORT/ByteTrack. Time is measured in 1/30 s units so skipped frames are handled correctly.
 */
class KalmanBoxFilter(box: Box) {
    private val mean = DoubleArray(8)
    private var cov = Array(8) { DoubleArray(8) }

    init {
        val z = measure(box)
        for (i in 0 until 4) mean[i] = z[i]
        val h = z[3]
        val std = doubleArrayOf(2 * POS * h, 2 * POS * h, 1e-2, 2 * POS * h, 10 * VEL * h, 10 * VEL * h, 1e-5, 10 * VEL * h)
        for (i in 0 until 8) cov[i][i] = std[i] * std[i]
    }

    fun box(): Box {
        val h = mean[3].coerceAtLeast(1.0)
        val w = (mean[2] * h).coerceAtLeast(1.0)
        return Box((mean[0] - w / 2).toFloat(), (mean[1] - h / 2).toFloat(), (mean[0] + w / 2).toFloat(), (mean[1] + h / 2).toFloat())
    }

    fun predict(dt: Double, freezeHeight: Boolean) {
        if (dt <= 0) return
        if (freezeHeight) mean[7] = 0.0
        for (i in 0 until 4) mean[i] += dt * mean[i + 4]
        // P = F P F^T + Q, with F = I + dt on the (position, velocity) pairs.
        for (i in 0 until 4) for (j in 0 until 8) cov[i][j] += dt * cov[i + 4][j]
        for (j in 0 until 4) for (i in 0 until 8) cov[i][j] += dt * cov[i][j + 4]
        val h = mean[3]
        val std = doubleArrayOf(POS * h, POS * h, 1e-2, POS * h, VEL * h, VEL * h, 1e-5, VEL * h)
        for (i in 0 until 8) cov[i][i] += std[i] * std[i] * dt
    }

    fun update(box: Box) {
        val z = measure(box)
        val h = mean[3]
        val std = doubleArrayOf(POS * h, POS * h, 1e-1, POS * h)
        val s = Array(4) { i -> DoubleArray(4) { j -> cov[i][j] + if (i == j) std[i] * std[i] else 0.0 } }
        val si = invert(s)
        val k = Array(8) { i -> DoubleArray(4) { j -> (0 until 4).sumOf { cov[i][it] * si[it][j] } } }
        val innovation = DoubleArray(4) { z[it] - mean[it] }
        for (i in 0 until 8) for (j in 0 until 4) mean[i] += k[i][j] * innovation[j]
        val next = Array(8) { i -> DoubleArray(8) { j -> cov[i][j] - (0 until 4).sumOf { k[i][it] * cov[it][j] } } }
        cov = next
    }

    private fun measure(box: Box): DoubleArray {
        val h = box.height.toDouble().coerceAtLeast(1.0)
        return doubleArrayOf(box.cx.toDouble(), box.cy.toDouble(), box.width / h, h)
    }

    private fun invert(m: Array<DoubleArray>): Array<DoubleArray> {
        val n = m.size
        val a = Array(n) { i -> DoubleArray(2 * n) { j -> if (j < n) m[i][j] else if (j - n == i) 1.0 else 0.0 } }
        for (col in 0 until n) {
            var pivot = col
            for (r in col + 1 until n) if (kotlin.math.abs(a[r][col]) > kotlin.math.abs(a[pivot][col])) pivot = r
            val tmp = a[col]
            a[col] = a[pivot]
            a[pivot] = tmp
            val d = a[col][col]
            check(kotlin.math.abs(d) > 1e-12) { "singular covariance" }
            for (j in 0 until 2 * n) a[col][j] /= d
            for (r in 0 until n) {
                if (r == col) continue
                val f = a[r][col]
                for (j in 0 until 2 * n) a[r][j] -= f * a[col][j]
            }
        }
        return Array(n) { i -> DoubleArray(n) { j -> a[i][j + n] } }
    }

    private companion object {
        const val POS = 1.0 / 20
        const val VEL = 1.0 / 160
    }
}
