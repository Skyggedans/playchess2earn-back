package com.playchess2earn.chess.shared.config

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.AsyncConfigurer
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import java.util.concurrent.Executor

/**
 * The async pools. Each that throws its refusals at the caller counts them
 * and warns about them too ([CountedRefusal], EG-525); the analysis pool's
 * caller handles its own, and the LiveKit pool refuses with a WARN only
 * ([WarnOnRefusal], EG-524).
 *
 * The meter registry is looked up only when a pool refuses: the async
 * configuration is read early, while the registry may still be on its way.
 */
@Configuration
@EnableAsync
class AsyncConfig(
    private val registry: ObjectProvider<MeterRegistry>,
    @param:Value("\${async.executor.pool-size:10}") private val sharedPoolSize: Int,
    @param:Value("\${async.executor.queue-capacity:500}") private val sharedQueueCapacity: Int,
) : AsyncConfigurer {
    /**
     * Shared pool for short-lived async work (@Async, @ApplicationModuleListener):
     * notifications, chat, websocket subscribe handling, email, game events.
     *
     * Ten threads, and room for 500 tasks waiting (EG-525). An arena's opening
     * hands it two game-ready notifications per board, the boards committing
     * milliseconds apart, and with 25 waiting every task past the 35th was
     * refused. An opening of `TournamentArenaService.POOL_LIMIT` players is
     * 250 boards, 500 notifications: they fit, beside whatever else the pool
     * is running.
     *
     * All ten are core threads, and like the rest they stop when idle. A pool
     * grows past its core only once its queue is full: the five core threads
     * the pool had would have worked through a burst five at a time until 500
     * were waiting.
     */
    @Bean(name = ["asyncExecutor"])
    fun asyncExecutor(): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = sharedPoolSize
            maxPoolSize = sharedPoolSize
            setAllowCoreThreadTimeOut(true)
            queueCapacity = sharedQueueCapacity
            setThreadNamePrefix("Async-")
            setRejectedExecutionHandler(CountedRefusal("asyncExecutor", registry))
            initialize()
        }

        return executor
    }

    /**
     * Dedicated pool for whole-game engine analysis. Isolated from [asyncExecutor]
     * so a burst of long (up to minutes) analysis calls can't starve the realtime
     * async work above. Bounded because the analysis engine, not the app, is the
     * throughput bottleneck.
     */
    @Bean(name = ["analysisExecutor"])
    fun analysisExecutor(
        @Value("\${analysis.executor.core-pool-size:2}") corePool: Int,
        @Value("\${analysis.executor.max-pool-size:4}") maxPool: Int,
        @Value("\${analysis.executor.queue-capacity:100}") queue: Int,
    ): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = corePool
            maxPoolSize = maxPool
            queueCapacity = queue
            setThreadNamePrefix("analysis-")
            initialize()
        }

        return executor
    }

    /**
     * The post-game coach's streamed answers (EG-794): one thread per answer
     * being written, for up to a few minutes each, kept off [asyncExecutor]
     * for the reason [analysisExecutor] is. A full pool refuses at once, and
     * the player is told the coach is busy, with the question given back.
     */
    @Bean(name = ["coachExecutor"])
    fun coachExecutor(
        @Value("\${coach.executor.core-pool-size:4}") corePool: Int,
        @Value("\${coach.executor.max-pool-size:16}") maxPool: Int,
        @Value("\${coach.executor.queue-capacity:16}") queue: Int,
    ): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = corePool
            maxPoolSize = maxPool
            queueCapacity = queue
            setThreadNamePrefix("coach-")
            initialize()
        }

        return executor
    }

    /**
     * Dedicated pool for per-move live position evaluation (the eval bar). Kept
     * separate from both [asyncExecutor] (so frequent ~second-long engine calls
     * don't starve realtime work) and [analysisExecutor] (so a burst of finished
     * games queuing minutes-long whole-game analysis can't block live eval). Sized
     * a bit larger since these are frequent and short; the engine still serializes
     * the actual work.
     */
    @Bean(name = ["evaluationExecutor"])
    fun evaluationExecutor(
        @Value("\${analysis.evaluation-executor.core-pool-size:4}") corePool: Int,
        @Value("\${analysis.evaluation-executor.max-pool-size:8}") maxPool: Int,
        @Value("\${analysis.evaluation-executor.queue-capacity:200}") queue: Int,
    ): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = corePool
            maxPoolSize = maxPool
            queueCapacity = queue
            setThreadNamePrefix("eval-")
            setRejectedExecutionHandler(CountedRefusal("evaluationExecutor", registry))
            initialize()
        }

        return executor
    }

    /**
     * Dedicated pool for the STOMP SUBSCRIBE side-effects (push initial game
     * state / spectator list / unread notifications / running games on join).
     * These fire once per subscription, so a connection burst (e.g. many
     * spectators) would otherwise flood the shared [asyncExecutor] and get
     * rejected (RejectedExecutionException), starving realtime work. Sized for
     * bursts with a deep queue; the work itself is a short query + a broadcast.
     */
    @Bean(name = ["subscribeExecutor"])
    fun subscribeExecutor(
        @Value("\${websocket.subscribe-executor.core-pool-size:8}") corePool: Int,
        @Value("\${websocket.subscribe-executor.max-pool-size:16}") maxPool: Int,
        @Value("\${websocket.subscribe-executor.queue-capacity:1000}") queue: Int,
    ): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = corePool
            maxPoolSize = maxPool
            queueCapacity = queue
            setThreadNamePrefix("ws-subscribe-")
            setRejectedExecutionHandler(CountedRefusal("subscribeExecutor", registry))
            initialize()
        }

        return executor
    }

    /**
     * The one thread the LiveKit listeners of `AfterCommitListener` run on
     * (EG-524): the room, the recording's start and stop, the room's delete.
     *
     * They ran where their event was published: on the thread that commits a
     * game's ending, before the frame that tells the table, and for a rematch
     * on the STOMP inbound thread, before the START frame and with the new
     * white's first-move deadline already running. A LiveKit that hung held
     * those frames for the full client timeouts.
     *
     * One thread, because a game's calls must keep the order they were
     * published in: the room before its recording, the recording stopped
     * before the room goes. A second thread would start a game's recording
     * while its room was still being made. The calls take tens of ms while
     * LiveKit is well; when it is not, each waits out the same timeouts
     * (`livekit.read-timeout`), and more threads would only hold more sockets
     * to a LiveKit that does not answer.
     *
     * Full, it refuses a call with a WARN ([WarnOnRefusal]) and nothing reaches
     * the publisher. The call's event publication stays incomplete, for the
     * resubmission job (EG-510).
     */
    /**
     * The pool mail is sent on (EG-716). It ran on [asyncExecutor] with every
     * module listener, and JavaMail waits forever by default: a server that
     * accepted and stalled pinned one shared thread per mail. Its own two
     * threads, and the SMTP timeouts in `spring.mail`, keep a slow mail server
     * to delaying mail. Full, it refuses a mail with a count and a WARN.
     */
    @Bean(name = [MAIL_EXECUTOR])
    fun mailExecutor(
        @Value("\${mail.executor.queue-capacity:500}") queue: Int,
    ): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = 2
            maxPoolSize = 2
            queueCapacity = queue
            setThreadNamePrefix("mail-")
            setRejectedExecutionHandler(CountedRefusal(MAIL_EXECUTOR, registry))
            initialize()
        }

        return executor
    }

    @Bean(name = [LIVEKIT_EXECUTOR])
    fun livekitExecutor(
        @Value("\${livekit.executor.queue-capacity:100}") queue: Int,
    ): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = 1
            maxPoolSize = 1
            queueCapacity = queue
            setThreadNamePrefix("livekit-")
            setRejectedExecutionHandler(WarnOnRefusal(LIVEKIT_EXECUTOR))
            initialize()
        }

        return executor
    }

    /**
     * The pool every board's game is started on (EG-525): the listener that
     * makes a lobby's game, `GameService.onLobbyGameReadyToStart`.
     *
     * It ran on [asyncExecutor] with every other module listener. An arena's
     * opening hands that listener one task per board, its two game-ready
     * notifications two more, and the boards commit milliseconds apart: a
     * 30-board opening on the EG-503 stand was refused 37 of them. A refused
     * start leaves its board with no game and its players busy, so the next
     * pairings pass them by, until the resubmission job (EG-510) runs it five
     * minutes later.
     *
     * Few threads: each start holds a database connection, up to two at its
     * commit, and takes milliseconds. A deep queue: an opening of
     * `TournamentArenaService.POOL_LIMIT` players is 250 boards, and a queue of
     * 1000 takes four of them at once. Full, it refuses a start, counted and
     * warned about ([CountedRefusal]), and the start's publication stays
     * incomplete for the resubmission job.
     */
    @Bean(name = [GAME_START_EXECUTOR])
    fun gameStartExecutor(
        @Value("\${game.start-executor.pool-size:4}") pool: Int,
        @Value("\${game.start-executor.queue-capacity:1000}") queue: Int,
    ): ThreadPoolTaskExecutor {
        val executor = ThreadPoolTaskExecutor()

        with(executor) {
            corePoolSize = pool
            maxPoolSize = pool
            queueCapacity = queue
            setThreadNamePrefix("gameStart-")
            setRejectedExecutionHandler(CountedRefusal(GAME_START_EXECUTOR, registry))
            initialize()
        }

        return executor
    }

    /**
     * Keep [asyncExecutor] as the default for @Async / @ApplicationModuleListener;
     * without this, adding more TaskExecutor beans makes Spring fall back to an
     * unbounded SimpleAsyncTaskExecutor for unqualified @Async.
     */
    override fun getAsyncExecutor(): Executor = asyncExecutor()

    companion object {
        /** The pool the LiveKit listeners name in `@Async` (EG-524). */
        const val LIVEKIT_EXECUTOR = "livekitExecutor"

        /** Mail only, so a stalled SMTP server can only delay mail (EG-716). */
        const val MAIL_EXECUTOR = "mailExecutor"

        /** The pool the game start names in `@Async` (EG-525). */
        const val GAME_START_EXECUTOR = "gameStartExecutor"
    }
}
