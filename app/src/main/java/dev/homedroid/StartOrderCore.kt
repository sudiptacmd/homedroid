package dev.homedroid

/**
 * Pure logic for "start after": a module that lists others waits, when it starts, until their port
 * accepts a connection. Dependencies come from the catalog (`"after"` in apps.json) and from the
 * user (Config). They never enter [Spec], so changing or restarting a dependency leaves its dependents running.
 */
object StartOrderCore {
    /** How long a daemon waits for a dependency before starting anyway. */
    const val TIMEOUT_MS = 60_000L
    const val POLL_MS = 500L

    /** A dependency to wait for: the module [id] and the loopback [port] that shows it is ready. */
    data class Wait(val id: String, val port: Int)

    /** Why a chosen list was refused. */
    enum class Problem { UNKNOWN, SELF, CYCLE }

    data class Checked(val list: List<String>, val problem: Problem? = null, val culprit: String? = null)

    /** Splits a stored "a,b" value; blanks and repeats are dropped. */
    fun parse(raw: String?): List<String> =
        raw.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun encode(ids: List<String>): String = ids.distinct().joinToString(",")

    /**
     * Checks [wanted] as the user's list for [id]: every entry must be a [known] module other than [id], and
     * adding it to [catalog] and the other users' lists ([user]) must not close a cycle.
     */
    fun check(
        id: String,
        wanted: List<String>,
        known: Set<String>,
        catalog: Map<String, List<String>>,
        user: Map<String, List<String>>,
    ): Checked {
        val list = wanted.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        for (dep in list) {
            if (dep == id) return Checked(list, Problem.SELF, dep)
            if (dep !in known) return Checked(list, Problem.UNKNOWN, dep)
        }
        val graph = merge(catalog, user - id + (id to list))
        val cycle = findCycle(graph)
        if (cycle != null) return Checked(list, Problem.CYCLE, cycle.firstOrNull { it != id } ?: cycle.first())
        return Checked(list)
    }

    /** The union of two edge maps, with repeats removed. */
    fun merge(a: Map<String, List<String>>, b: Map<String, List<String>>): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        for (k in (a.keys + b.keys)) out[k] = ((a[k].orEmpty()) + (b[k].orEmpty())).distinct()
        return out
    }

    /** A cycle as the ids along it (first id repeated at the end), or null when [graph] has none. */
    fun findCycle(graph: Map<String, List<String>>): List<String>? {
        val state = HashMap<String, Int>() // 1 = on the current path, 2 = done
        val path = ArrayList<String>()
        fun visit(node: String): List<String>? {
            when (state[node]) {
                2 -> return null
                1 -> return path.subList(path.indexOf(node), path.size) + node
            }
            state[node] = 1
            path += node
            for (next in graph[node].orEmpty()) visit(next)?.let { return it }
            path.removeAt(path.size - 1)
            state[node] = 2
            return null
        }
        for (start in graph.keys.sorted()) visit(start)?.let { return it }
        return null
    }

    /**
     * The catalog and user edges together, for modules in [known] only. A stored edge that would close a cycle
     * (the catalog changed under a saved choice) is skipped, in sorted order, so the result never has one.
     */
    fun effective(
        catalog: Map<String, List<String>>,
        user: Map<String, List<String>>,
        known: Set<String>,
    ): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        for (id in known.sorted()) out[id] = mutableListOf()
        val edges = ArrayList<Pair<String, String>>()
        for (src in listOf(catalog, user)) {
            for ((id, deps) in src.toSortedMap()) for (dep in deps) if (id in known && dep in known && dep != id) edges += id to dep
        }
        for ((id, dep) in edges.distinct()) {
            if (dep in out[id]!!) continue
            out[id]!! += dep
            if (findCycle(out) != null) out[id]!!.remove(dep)
        }
        return out
    }

    /**
     * What each daemon waits for. [daemonsOf] maps every active module (installed, on, supervised) to its
     * daemon names; [ports] gives each module's readiness port. A dependency that is not active is skipped, but
     * its own dependencies still count (A after B after C, B off: A waits for C).
     */
    fun waits(
        edges: Map<String, List<String>>,
        daemonsOf: Map<String, List<String>>,
        ports: Map<String, Int>,
    ): Map<String, List<Wait>> {
        fun active(id: String, seen: MutableSet<String>): List<String> {
            if (!seen.add(id)) return emptyList()
            return if (id in daemonsOf) listOf(id) else edges[id].orEmpty().flatMap { active(it, seen) }
        }
        val out = LinkedHashMap<String, List<Wait>>()
        for ((id, names) in daemonsOf) {
            val seen = mutableSetOf(id)
            val deps = edges[id].orEmpty().flatMap { active(it, seen) }.distinct()
                .mapNotNull { dep -> ports[dep]?.takeIf { it in 1..65535 }?.let { Wait(dep, it) } }
            if (deps.isEmpty()) continue
            for (n in names) out[n] = deps
        }
        return out
    }

    /** How a wait ended: the dependencies that never opened (empty when all did) and how long it took. */
    data class Outcome(val waitedMs: Long, val timedOut: List<Wait>, val cancelled: Boolean)

    /**
     * Polls until every [waits] port is open, [timeoutMs] passes, or [cancelled]. Each dependency is judged
     * separately, so a dependency that opens is not asked again.
     */
    fun await(
        waits: List<Wait>,
        timeoutMs: Long,
        pollMs: Long,
        isOpen: (Int) -> Boolean,
        nowMs: () -> Long,
        sleep: (Long) -> Unit,
        cancelled: () -> Boolean,
    ): Outcome {
        val t0 = nowMs()
        val pending = waits.toMutableList()
        while (true) {
            pending.removeAll { isOpen(it.port) }
            val waited = nowMs() - t0
            if (pending.isEmpty()) return Outcome(waited, emptyList(), false)
            if (cancelled()) return Outcome(waited, pending.toList(), true)
            if (waited >= timeoutMs) return Outcome(waited, pending.toList(), false)
            sleep(minOf(pollMs, timeoutMs - waited))
        }
    }
}
