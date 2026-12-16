package eu.kanade.tachiyomi.multisrc.aurora

internal const val GATE_START_ROUTE = "/api/gate/start"
internal const val GATE_UNLOCK_ROUTE = "/api/reader/unlock"
internal const val READER_KEY_ROUTE = "/api/atfield/key"

internal data class AuroraRoutes(
    val gateStart: String = GATE_START_ROUTE,
    val unlock: String = GATE_UNLOCK_ROUTE,
    val key: String = READER_KEY_ROUTE,
)

private val routeRegex = Regex("""["'`](/api/[A-Za-z0-9_./-]+)["'`]""")

/**
 * The Aurora bundles have renamed reader routes more than once. Read any quoted /api/ paths from a bundle or an
 * error response so a renamed route can be tried before falling back to the known candidates.
 */
internal fun discoverRoutes(text: String, defaults: AuroraRoutes = AuroraRoutes()): AuroraRoutes {
    var gateStart = defaults.gateStart
    var unlock = defaults.unlock
    var key = defaults.key
    var foundStart = false
    var foundUnlock = false
    var foundKey = false
    routeRegex.findAll(text).forEach { match ->
        val path = match.groupValues[1]
        when {
            !foundUnlock && "unlock" in path && ("reader" in path || "gate" in path) -> {
                unlock = path
                foundUnlock = true
            }
            !foundStart && "gate" in path && ("start" in path || "init" in path) && "callback" !in path -> {
                gateStart = path
                foundStart = true
            }
            !foundKey && (path.endsWith("/key") || path.endsWith("/keys")) -> {
                key = path
                foundKey = true
            }
        }
    }
    return AuroraRoutes(gateStart, unlock, key)
}

internal fun routeCandidates(preferred: String, fallbacks: List<String>, discovered: String? = null): MutableList<String> = (listOfNotNull(discovered?.takeIf { it != preferred }, preferred) + fallbacks)
    .filter { it.startsWith("/api/") }
    .distinct()
    .toMutableList()
