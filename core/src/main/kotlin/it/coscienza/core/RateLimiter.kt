package it.coscienza.core

data class RateLimits(val rpm: Int, val rpd: Int, val tpm: Int, val tpd: Int)

data class UsageSnapshot(
    val rpmUsed: Int, val tpmUsed: Int, val rpdUsed: Int, val tpdUsed: Int,
    val cooldownMs: Long, val limits: RateLimits
)

/**
 * Contabilità delle quote per modello su finestre mobili: 60 s (richieste e token al minuto) e 24 h (al giorno).
 * Un limite pari a 0 significa "nessun limite". waitMs() dice quanto aspettare prima di poter chiamare (0 = subito),
 * oppure INFINITE se la richiesta non può mai passare (troppo grande per la finestra o quota giornaliera esaurita).
 */
class ModelLimiter(private val clock: Clock = RealClock) {
    private class Ev(val t: Long, val tokens: Int, val requests: Int)

    private val limits = HashMap<String, RateLimits>()
    private val events = HashMap<String, ArrayDeque<Ev>>()
    private val cooldownUntil = HashMap<String, Long>()

    @Synchronized
    fun configure(id: String, l: RateLimits) {
        limits[id] = l
    }

    @Synchronized
    fun waitMs(id: String, estTokens: Int, requests: Int = 1): Long {
        val l = limits[id] ?: return 0L
        val now = clock.nowMs()
        purge(id, now)
        val list = events[id] ?: ArrayDeque()
        var wait = max0(cooldownUntil[id]?.minus(now) ?: 0L)

        wait = maxOf(wait, windowWait(list, now, MINUTE, l.rpm, requests) { it.requests })
        wait = maxOf(wait, windowWait(list, now, MINUTE, l.tpm, estTokens) { it.tokens })
        wait = maxOf(wait, windowWait(list, now, DAY, l.rpd, requests) { it.requests })
        wait = maxOf(wait, windowWait(list, now, DAY, l.tpd, estTokens) { it.tokens })
        return wait
    }

    private fun max0(v: Long) = if (v < 0) 0L else v

    private fun windowWait(list: ArrayDeque<Ev>, now: Long, windowMs: Long, cap: Int, need: Int, pick: (Ev) -> Int): Long {
        if (cap <= 0) return 0L
        if (need > cap) return INFINITE
        val inWindow = list.filter { it.t > now - windowMs }
        val used = inWindow.sumOf { pick(it) }
        if (used + need <= cap) return 0L
        var mustFree = used + need - cap
        for (e in inWindow) {
            mustFree -= pick(e)
            if (mustFree <= 0) return e.t + windowMs - now
        }
        return INFINITE
    }

    @Synchronized
    fun record(id: String, tokens: Int, requests: Int = 1) {
        val now = clock.nowMs()
        purge(id, now)
        events.getOrPut(id) { ArrayDeque() }.addLast(Ev(now, tokens.coerceAtLeast(0), requests))
    }

    @Synchronized
    fun noteRateLimited(id: String, retryAfterMs: Long) {
        val until = clock.nowMs() + retryAfterMs.coerceIn(1_000L, 6 * 3_600_000L)
        val cur = cooldownUntil[id] ?: 0L
        if (until > cur) cooldownUntil[id] = until
    }

    @Synchronized
    fun usage(id: String): UsageSnapshot {
        val l = limits[id] ?: RateLimits(0, 0, 0, 0)
        val now = clock.nowMs()
        purge(id, now)
        val list = events[id] ?: ArrayDeque()
        val minute = list.filter { it.t > now - MINUTE }
        return UsageSnapshot(
            minute.sumOf { it.requests }, minute.sumOf { it.tokens },
            list.sumOf { it.requests }, list.sumOf { it.tokens },
            max0((cooldownUntil[id] ?: 0L) - now), l
        )
    }

    private fun purge(id: String, now: Long) {
        val list = events[id] ?: return
        while (list.isNotEmpty() && list.first().t <= now - DAY) list.removeFirst()
    }

    /** Stato persistibile (ultime 24 ore): sopravvive al riavvio dell'app, perché le quote giornaliere no. */
    @Synchronized
    fun exportState(): String {
        val now = clock.nowMs()
        val rows = ArrayList<List<Any?>>()
        for ((id, list) in events) {
            purge(id, now)
            for (e in list) rows.add(listOf(id, e.t, e.tokens, e.requests))
        }
        val cool = cooldownUntil.filter { it.value > now }
        return Json.stringify(mapOf("events" to rows, "cooldown" to cool))
    }

    @Synchronized
    fun importState(json: String) {
        val root = Json.parseOrNull(json).jMap() ?: return
        events.clear()
        for (row in root["events"].jList().orEmpty()) {
            val r = row.jList() ?: continue
            if (r.size < 4) continue
            val id = r[0].jStr() ?: continue
            events.getOrPut(id) { ArrayDeque() }.addLast(Ev(r[1].jLong() ?: continue, r[2].jInt() ?: 0, r[3].jInt() ?: 1))
        }
        cooldownUntil.clear()
        root["cooldown"].jMap()?.forEach { (k, v) -> v.jLong()?.let { cooldownUntil[k] = it } }
    }

    companion object {
        const val INFINITE = Long.MAX_VALUE
        private const val MINUTE = 60_000L
        private const val DAY = 86_400_000L
    }
}
