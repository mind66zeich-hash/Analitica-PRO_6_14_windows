package it.coscienza.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

object Vec {
    fun dot(a: FloatArray, b: FloatArray): Double {
        val n = min(a.size, b.size)
        var s = 0.0
        for (i in 0 until n) s += a[i].toDouble() * b[i].toDouble()
        return s
    }

    fun norm(a: FloatArray): Double = sqrt(dot(a, a))

    fun normalized(a: FloatArray): FloatArray {
        val n = norm(a)
        if (n <= 0.0) return a.copyOf()
        val out = FloatArray(a.size)
        for (i in a.indices) out[i] = (a[i] / n).toFloat()
        return out
    }

    fun isZero(a: FloatArray): Boolean {
        for (x in a) if (x != 0f) return false
        return true
    }

    fun cosine(a: FloatArray, b: FloatArray): Double {
        val na = norm(a)
        val nb = norm(b)
        if (na <= 0.0 || nb <= 0.0) return 0.0
        return dot(a, b) / (na * nb)
    }
}

/**
 * Decomposizione spettrale di una matrice simmetrica reale (tridiagonalizzazione di Householder + QL implicito,
 * metodo classico di EISPACK/JAMA). Autovalori in ordine crescente; gli autovettori sono le colonne di V.
 */
class SymmetricEigen(a: Array<DoubleArray>) {
    val n: Int = a.size
    val eigenvalues: DoubleArray
    /** v[riga][colonna]: la colonna j è l'autovettore dell'autovalore j. */
    val v: Array<DoubleArray>

    private val d = DoubleArray(n)
    private val e = DoubleArray(n)

    init {
        v = Array(n) { i -> a[i].copyOf() }
        if (n > 0) {
            tred2()
            tql2()
        }
        eigenvalues = d
    }

    private fun tred2() {
        for (j in 0 until n) d[j] = v[n - 1][j]
        for (i in n - 1 downTo 1) {
            var scale = 0.0
            var h = 0.0
            for (k in 0 until i) scale += abs(d[k])
            if (scale == 0.0) {
                e[i] = d[i - 1]
                for (j in 0 until i) {
                    d[j] = v[i - 1][j]
                    v[i][j] = 0.0
                    v[j][i] = 0.0
                }
            } else {
                for (k in 0 until i) {
                    d[k] /= scale
                    h += d[k] * d[k]
                }
                var f = d[i - 1]
                var g = sqrt(h)
                if (f > 0) g = -g
                e[i] = scale * g
                h -= f * g
                d[i - 1] = f - g
                for (j in 0 until i) e[j] = 0.0
                for (j in 0 until i) {
                    f = d[j]
                    v[j][i] = f
                    g = e[j] + v[j][j] * f
                    for (k in j + 1..i - 1) {
                        g += v[k][j] * d[k]
                        e[k] += v[k][j] * f
                    }
                    e[j] = g
                }
                f = 0.0
                for (j in 0 until i) {
                    e[j] /= h
                    f += e[j] * d[j]
                }
                val hh = f / (h + h)
                for (j in 0 until i) e[j] -= hh * d[j]
                for (j in 0 until i) {
                    f = d[j]
                    g = e[j]
                    for (k in j..i - 1) v[k][j] -= (f * e[k] + g * d[k])
                    d[j] = v[i - 1][j]
                    v[i][j] = 0.0
                }
            }
            d[i] = h
        }
        for (i in 0 until n - 1) {
            v[n - 1][i] = v[i][i]
            v[i][i] = 1.0
            val h = d[i + 1]
            if (h != 0.0) {
                for (k in 0..i) d[k] = v[k][i + 1] / h
                for (j in 0..i) {
                    var g = 0.0
                    for (k in 0..i) g += v[k][i + 1] * v[k][j]
                    for (k in 0..i) v[k][j] -= g * d[k]
                }
            }
            for (k in 0..i) v[k][i + 1] = 0.0
        }
        for (j in 0 until n) {
            d[j] = v[n - 1][j]
            v[n - 1][j] = 0.0
        }
        v[n - 1][n - 1] = 1.0
        e[0] = 0.0
    }

    private fun tql2() {
        for (i in 1 until n) e[i - 1] = e[i]
        e[n - 1] = 0.0
        var f = 0.0
        var tst1 = 0.0
        val eps = 2.0.pow(-52.0)
        for (l in 0 until n) {
            tst1 = max(tst1, abs(d[l]) + abs(e[l]))
            var m = l
            while (m < n) {
                if (abs(e[m]) <= eps * tst1) break
                m++
            }
            if (m == n) m = n - 1
            if (m > l) {
                var iter = 0
                do {
                    iter++
                    var g = d[l]
                    var p = (d[l + 1] - g) / (2.0 * e[l])
                    var r = hypot(p, 1.0)
                    if (p < 0) r = -r
                    d[l] = e[l] / (p + r)
                    d[l + 1] = e[l] * (p + r)
                    val dl1 = d[l + 1]
                    var h = g - d[l]
                    for (i in l + 2 until n) d[i] -= h
                    f += h
                    p = d[m]
                    var c = 1.0
                    var c2 = c
                    var c3 = c
                    val el1 = e[l + 1]
                    var s = 0.0
                    var s2 = 0.0
                    for (i in m - 1 downTo l) {
                        c3 = c2
                        c2 = c
                        s2 = s
                        g = c * e[i]
                        h = c * p
                        r = hypot(p, e[i])
                        e[i + 1] = s * r
                        s = e[i] / r
                        c = p / r
                        p = c * d[i] - s * g
                        d[i + 1] = h + s * (c * g + s * d[i])
                        for (k in 0 until n) {
                            h = v[k][i + 1]
                            v[k][i + 1] = s * v[k][i] + c * h
                            v[k][i] = c * v[k][i] - s * h
                        }
                    }
                    p = -s * s2 * c3 * el1 * e[l] / dl1
                    e[l] = s * p
                    d[l] = c * p
                } while (abs(e[l]) > eps * tst1 && iter < 200)
            }
            d[l] = d[l] + f
            e[l] = 0.0
        }
        // ordinamento crescente
        for (i in 0 until n - 1) {
            var k = i
            var p = d[i]
            for (j in i + 1 until n) {
                if (d[j] < p) {
                    k = j
                    p = d[j]
                }
            }
            if (k != i) {
                d[k] = d[i]
                d[i] = p
                for (j in 0 until n) {
                    val t = v[j][i]
                    v[j][i] = v[j][k]
                    v[j][k] = t
                }
            }
        }
    }
}

/**
 * Banda di risonanza della matrice di Gram K = MᵀM: autovettori con |λ − ω_r| ≤ ρ,
 * dove ω_r è la mediana degli autovalori e ρ = frazione · deviazione standard.
 * Il proiettore non viene mai formato: con [exclude] = false q_r = V (Vᵀ q) sui vettori della banda;
 * con [exclude] = true q_r = q − V (Vᵀ q) sui vettori FUORI banda (forma "complemento", stesso proiettore).
 */
class ResonanceBand(
    val dim: Int,
    /** vettori ortonormali di lunghezza dim: della banda (exclude = false) o esclusi dalla banda (exclude = true) */
    val bandVectors: List<DoubleArray>,
    val omegaR: Double,
    val rho: Double,
    val sourceRows: Int,
    val exclude: Boolean = false,
    /** numero di direzioni nella banda, spazio nullo compreso */
    val size: Int = bandVectors.size,
    /** "eigh" (Gram d×d) oppure "dual" (Gram n×n, come la SVD sottile) */
    val solver: String = "eigh"
) {
    val excluded: Int get() = dim - size

    fun project(q: DoubleArray): DoubleArray {
        val inner = DoubleArray(dim)
        for (vec in bandVectors) {
            var c = 0.0
            for (i in 0 until dim) c += vec[i] * q[i]
            for (i in 0 until dim) inner[i] += c * vec[i]
        }
        if (!exclude) return inner
        return DoubleArray(dim) { q[it] - inner[it] }
    }

    companion object {
        /** Gram K = MᵀM in doppia precisione, solo triangolo superiore calcolato e poi specchiato. */
        fun gram(rows: List<FloatArray>, dim: Int): Array<DoubleArray> {
            val k = Array(dim) { DoubleArray(dim) }
            val tmp = DoubleArray(dim)
            for (r in rows) {
                if (r.size != dim) continue
                for (i in 0 until dim) tmp[i] = r[i].toDouble()
                for (i in 0 until dim) {
                    val ti = tmp[i]
                    if (ti == 0.0) continue
                    val ki = k[i]
                    for (j in i until dim) ki[j] += ti * tmp[j]
                }
            }
            for (i in 0 until dim) for (j in 0 until i) k[i][j] = k[j][i]
            return k
        }

        /** Mediana e ρ dello spettro (deviazione standard di popolazione, 1e-5 se nulla): stesse regole del Lab. */
        internal fun stats(values: DoubleArray, bandStdFraction: Double): Pair<Double, Double> {
            val n = values.size
            val sorted = values.sortedArray()
            val median = if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0
            val mean = values.average()
            var varSum = 0.0
            for (x in values) varSum += (x - mean) * (x - mean)
            val std = sqrt(varSum / n)
            return median to (if (std > 0) std * bandStdFraction else 1e-5)
        }

        fun fromEigen(eig: SymmetricEigen, bandStdFraction: Double, sourceRows: Int): ResonanceBand? {
            val n = eig.n
            if (n == 0) return null
            val ev = eig.eigenvalues
            val (median, rho) = stats(ev, bandStdFraction)
            val inBand = BooleanArray(n) { abs(ev[it] - median) <= rho }
            val size = inBand.count { it }
            if (size == 0) return null
            // rappresentazione più compatta, stesso proiettore (come spectral_fast.band_projector)
            val exclude = size > n / 2
            val cols = ArrayList<DoubleArray>()
            for (j in 0 until n) {
                if (inBand[j] != exclude) {
                    val col = DoubleArray(n)
                    for (i in 0 until n) col[i] = eig.v[i][j]
                    cols.add(col)
                }
            }
            return ResonanceBand(n, cols, median, rho, sourceRows, exclude, size, "eigh")
        }

        /**
         * Stessa banda calcolata dalla Gram duale G = M Mᵀ (n×n): gli autovalori non nulli di MᵀM sono quelli di G,
         * con autovettori v = Mᵀu/√λ; gli altri d − n autovalori di MᵀM sono esattamente 0. Mediana e σ si calcolano
         * sullo spettro completo. Si usa solo se 2n < d: allora la mediana è 0, lo spazio nullo è in banda e basta
         * la forma complemento con i soli autovettori esclusi (quelli grandi, numericamente stabili).
         */
        fun computeDual(rows: List<FloatArray>, dim: Int, bandStdFraction: Double, sourceRows: Int = rows.size): ResonanceBand? {
            val x = rows.filter { it.size == dim && Vec.norm(it) > 0.0 && it.all { v -> v.isFinite() } }
            val n = x.size
            if (n < 2 || 2 * n >= dim) return null
            val g = Array(n) { DoubleArray(n) }
            for (i in 0 until n) for (j in i until n) {
                val s = Vec.dot(x[i], x[j])
                g[i][j] = s; g[j][i] = s
            }
            val eig = SymmetricEigen(g)
            val computed = DoubleArray(n) { maxOf(0.0, eig.eigenvalues[it]) }
            val full = DoubleArray(dim)
            for (i in 0 until n) full[i] = computed[i]
            val (median, rho) = stats(full, bandStdFraction)
            val zeros = dim - n
            val nullIn = abs(0.0 - median) <= rho
            if (!nullIn) return null // non accade con 2n < d (mediana 0); per sicurezza si ripiega su eigh
            val cols = ArrayList<DoubleArray>()
            var inBand = zeros
            for (j in 0 until n) {
                if (abs(computed[j] - median) <= rho) { inBand++; continue }
                val s = sqrt(computed[j])
                val v = DoubleArray(dim)
                for (r in 0 until n) {
                    val u = eig.v[r][j]
                    if (u == 0.0) continue
                    val row = x[r]
                    for (k in 0 until dim) v[k] += row[k] * u
                }
                for (k in 0 until dim) v[k] /= s
                cols.add(v)
            }
            if (inBand == 0) return null
            return ResonanceBand(dim, cols, median, rho, sourceRows, exclude = true, size = inBand, solver = "dual")
        }

        /** solver = "auto": duale se 2n < d (dove è più rapida), altrimenti decomposizione completa d×d. */
        fun compute(rows: List<FloatArray>, dim: Int, bandStdFraction: Double, solver: String = "eigh"): ResonanceBand? {
            if (rows.size < 2) return null
            val valid = rows.count { it.size == dim && Vec.norm(it) > 0.0 }
            if ((solver == "dual" || solver == "auto") && 2 * valid < dim) {
                computeDual(rows, dim, bandStdFraction)?.let { return it }
            }
            val eig = SymmetricEigen(gram(rows, dim))
            return fromEigen(eig, bandStdFraction, rows.size)
        }
    }
}
