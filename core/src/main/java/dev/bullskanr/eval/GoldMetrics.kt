package dev.bullskanr.eval

import dev.bullskanr.ml.tagger.EventType

/** Accuracy metrics for a [GoldReport]: direction, events, materiality ranking, macro factors. */
object GoldMetrics {
    private fun sign(x: Double) =
        if (x > 0.2) {
            1
        } else if (x < -0.2) {
            -1
        } else {
            0
        }

    fun spearman(
        a: List<Double>,
        b: List<Double>,
    ): Double {
        if (a.size < 3) return Double.NaN

        fun ranks(x: List<Double>): List<Double> {
            val idx = x.indices.sortedBy { x[it] }
            val r = DoubleArray(x.size)
            var i = 0
            while (i < idx.size) {
                var j = i
                while (j + 1 < idx.size && x[idx[j + 1]] == x[idx[i]]) j++
                val avg = (i + j) / 2.0
                for (k in i..j) r[idx[k]] = avg
                i = j + 1
            }
            return r.toList()
        }
        val ra = ranks(a)
        val rb = ranks(b)
        val ma = ra.average()
        val mb = rb.average()
        val cov = ra.indices.sumOf { (ra[it] - ma) * (rb[it] - mb) }
        val va = ra.sumOf { (it - ma) * (it - ma) }
        val vb = rb.sumOf { (it - mb) * (it - mb) }
        return if (va == 0.0 || vb == 0.0) Double.NaN else cov / kotlin.math.sqrt(va * vb)
    }

    fun compute(r: GoldReport): Map<String, Double> {
        val m = linkedMapOf<String, Double>()
        val c = r.company
        if (c.isNotEmpty()) {
            m["company.n"] = c.size.toDouble()
            m["company.valid_output"] = validShare(c.map { it.ok to it.engineError })
            c.count { it.engineError }.takeIf { it > 0 }?.let { m["company.engine_errors"] = it.toDouble() }
            val ok = c.filter { it.ok }
            val classes = listOf(-1, 0, 1).filter { cl -> ok.any { it.item.direction == cl } }
            m["company.direction_balanced_acc"] =
                classes
                    .map { cl ->
                        val xs = ok.filter { it.item.direction == cl }
                        xs.count { sign(it.sentiment) == cl }.toDouble() / xs.size
                    }.average()
            val moving = ok.filter { it.item.direction != 0 }
            if (moving.isNotEmpty()) {
                m["company.direction_acc_on_movers"] =
                    moving.count { sign(it.sentiment) == it.item.direction }.toDouble() / moving.size
            }
            val opposite = moving.count { sign(it.sentiment) == -it.item.direction }
            if (moving.isNotEmpty()) m["company.direction_opposite_rate"] = opposite.toDouble() / moving.size
            val events = ok.filter { it.item.event != EventType.OTHER.wire }
            if (events.isNotEmpty()) m["company.event_acc_non_other"] = events.count { it.event == it.item.event }.toDouble() / events.size
            m["company.materiality_spearman"] = spearman(ok.map { it.item.materiality }, ok.map { it.materiality })
            val irrelevant = ok.filter { !it.item.about }
            if (irrelevant.isNotEmpty()) {
                m["company.irrelevant_detected"] =
                    irrelevant.count { it.materiality < 0.15 }.toDouble() / irrelevant.size
            }
            val important = ok.filter { it.item.about && it.item.materiality >= 0.5 }
            if (important.isNotEmpty()) {
                m["company.important_flagged"] =
                    important.count { it.materiality >= 0.3 }.toDouble() / important.size
            }
            m["company.mean_ms"] = c.map { it.millis }.average()
        }
        val mc = r.macro
        if (mc.isNotEmpty()) {
            m["macro.n"] = mc.size.toDouble()
            m["macro.valid_output"] = validShare(mc.map { it.ok to it.engineError })
            mc.count { it.engineError }.takeIf { it > 0 }?.let { m["macro.engine_errors"] = it.toDouble() }
            val ok = mc.filter { it.ok }
            var tp = 0
            var fp = 0
            var fn = 0
            ok.forEach { o ->
                val got = if (o.relevance < 0.3) emptySet() else o.factors
                tp += got.count { it in o.item.factors }
                fp += got.count { it !in o.item.factors }
                fn +=
                    o.item.factors.count { it !in got }
            }
            val p = if (tp + fp == 0) 0.0 else tp.toDouble() / (tp + fp)
            val rc = if (tp + fn == 0) 0.0 else tp.toDouble() / (tp + fn)
            m["macro.factor_precision"] = p
            m["macro.factor_recall"] = rc
            m["macro.factor_f1"] = if (p + rc == 0.0) 0.0 else 2 * p * rc / (p + rc)
            val noise = ok.filter { it.item.factors.isEmpty() }
            if (noise.isNotEmpty()) {
                m["macro.noise_rejected"] =
                    noise.count { it.factors.isEmpty() || it.relevance < 0.3 }.toDouble() / noise.size
            }
            m["macro.relevance_spearman"] = spearman(ok.map { it.item.relevance }, ok.map { it.relevance })
            m["macro.mean_ms"] = mc.map { it.millis }.average()
        }
        return m
    }

    /** Share of valid answers among items the model actually answered; engine failures are reported separately. */
    private fun validShare(okAndEngineError: List<Pair<Boolean, Boolean>>): Double {
        val answered = okAndEngineError.filter { !it.second }
        return if (answered.isEmpty()) 0.0 else answered.count { it.first }.toDouble() / answered.size
    }

    fun summary(r: GoldReport): String =
        buildString {
            append("Gold ${r.goldVersion} · ${r.model}\n")
            compute(r).forEach { (k, v) ->
                append(
                    "%-34s %s\n".format(
                        k,
                        if (k.endsWith(".n") ||
                            k.endsWith("_ms") ||
                            k.endsWith("_errors")
                        ) {
                            "%.0f".format(v)
                        } else {
                            "%.3f".format(v)
                        },
                    ),
                )
            }
        }
}
