package app.mcorg

import app.mcorg.config.AppConfig
import app.mcorg.config.SchemaValidation
import app.mcorg.config.configureOutboundHttp
import app.mcorg.event.configureEvents
import app.mcorg.pipeline.minecraftfiles.configureUnmappedItemWarning
import app.mcorg.webhook.configureWebhooks
import app.mcorg.presentation.plugins.configureMonitoring
import app.mcorg.presentation.plugins.configureFrontDoor
import app.mcorg.presentation.plugins.configureSessions
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import io.ktor.server.application.Application
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty

fun main() {
    // First, before anything binds a port or opens a pool: a bad configuration must fail here
    // rather than surface later as a runtime mystery (MCO-332).
    AppConfig.initOrExit()
    // Then the schema: a build whose migrations have not been applied must refuse to start
    // rather than fail one query at a time (MCO-551).
    SchemaValidation.validateOrExit()
    defaultServer { module() }.start(wait = true)
}

private fun defaultServer(module: Application.() -> Unit) =
    embeddedServer(
        Netty,
        environment = applicationEnvironment { },
        configure = {
            callGroupSize = callThreadsFor(parallelism)
            connector {
                // PORT, defaulting to 8080 (MCO-476). Set per worktree so several dev servers can
                // run at once; unset everywhere else, which is what Docker and Fly expect.
                port = AppConfig.port
            }
        },
        module
    )

/**
 * How many threads Netty runs application calls on: at least [MIN_CALL_THREADS], whatever the CPU
 * count (MCO-602).
 *
 * Ktor's default is one per processor, and production is one vCPU, so every request used to share
 * one call thread: anything slow on it, blocking or CPU, stalled every other request, favicons
 * included. Netty pins each connection to one call thread, so with several a slow request holds up
 * only the connections on its own thread, and the OS time-slices CPU work across the rest instead
 * of one request owning the only thread. It adds no CPU.
 *
 * Measured with the JVM pinned to one core (`taskset -c 0`, `-XX:ActiveProcessorCount=1`), timing a
 * favicon every 100 ms on a fresh connection while another request ran. Each cell is the slowest
 * favicon, worst across runs (two for one thread, three for eight, one for two CPUs); on its own a
 * favicon serves in ~5 ms:
 *
 * | while another request…             | 1 call thread | 8 call threads | 2 CPUs, 2 threads |
 * |------------------------------------|---------------|----------------|-------------------|
 * | builds a cold graph (project page) | 0.40 s        | 0.13 s         | 0.01 s            |
 * | four warm project pages at once    | 0.21 s        | 0.18 s         | 0.05 s            |
 * | waits on a table lock (7.6 s)      | 0.08 s        | 0.01 s         | 0.006 s           |
 *
 * The pages themselves were no slower with eight. The lock row was already fine with one thread:
 * JDBC runs on `Dispatchers.IO` (MCO-551). What is left with eight is CPU contention, not threads,
 * and only more CPU removes it — the machine size is MCO-654's decision.
 */
internal fun callThreadsFor(parallelism: Int): Int = maxOf(parallelism, MIN_CALL_THREADS)

private const val MIN_CALL_THREADS = 8

private fun Application.module() {
    configureEvents()
    configureWebhooks()
    // After the two above: they cancel their scopes on ApplicationStopping, this closes the
    // clients on ApplicationStopped, so nothing in flight meets a closed client (MCO-552).
    configureOutboundHttp()
    // Ahead of routing; the order inside it is what makes a refusal carry the security headers.
    configureFrontDoor()
    configureMonitoring()
    configureAppRouter()
    configureStatusStaticRouter()
    configureSessions()
    configureUnmappedItemWarning()
}
