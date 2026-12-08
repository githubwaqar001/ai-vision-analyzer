package com.aivision.core.track

/** Minimum-cost assignment (Hungarian algorithm) with a gate on the cost of each pair. */
object Assignment {
    private const val BLOCKED = 1e5

    /** @return matched (row, column) pairs whose cost is at most [maxCost]. */
    fun solve(rows: Int, cols: Int, maxCost: Float, cost: (Int, Int) -> Float): List<Pair<Int, Int>> {
        if (rows == 0 || cols == 0) return emptyList()
        val transposed = rows > cols
        val n = if (transposed) cols else rows
        val m = if (transposed) rows else cols
        val a = Array(n) { i ->
            DoubleArray(m) { j ->
                val c = if (transposed) cost(j, i) else cost(i, j)
                if (c > maxCost) BLOCKED else c.toDouble()
            }
        }
        val u = DoubleArray(n + 1)
        val v = DoubleArray(m + 1)
        val p = IntArray(m + 1)
        val way = IntArray(m + 1)
        for (i in 1..n) {
            p[0] = i
            var j0 = 0
            val minv = DoubleArray(m + 1) { Double.MAX_VALUE }
            val used = BooleanArray(m + 1)
            do {
                used[j0] = true
                val i0 = p[j0]
                var delta = Double.MAX_VALUE
                var j1 = 0
                for (j in 1..m) {
                    if (used[j]) continue
                    val cur = a[i0 - 1][j - 1] - u[i0] - v[j]
                    if (cur < minv[j]) {
                        minv[j] = cur
                        way[j] = j0
                    }
                    if (minv[j] < delta) {
                        delta = minv[j]
                        j1 = j
                    }
                }
                for (j in 0..m) {
                    if (used[j]) {
                        u[p[j]] += delta
                        v[j] -= delta
                    } else {
                        minv[j] -= delta
                    }
                }
                j0 = j1
            } while (p[j0] != 0)
            do {
                val j1 = way[j0]
                p[j0] = p[j1]
                j0 = j1
            } while (j0 != 0)
        }
        val result = ArrayList<Pair<Int, Int>>()
        for (j in 1..m) {
            val i = p[j]
            if (i == 0 || a[i - 1][j - 1] >= BLOCKED) continue
            result.add(if (transposed) (j - 1) to (i - 1) else (i - 1) to (j - 1))
        }
        return result
    }
}
