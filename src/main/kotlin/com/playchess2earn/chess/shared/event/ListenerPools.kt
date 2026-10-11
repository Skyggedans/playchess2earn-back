package com.playchess2earn.chess.shared.event

import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.modulith.events.EventPublication
import org.springframework.modulith.events.core.TargetEventPublication
import org.springframework.scheduling.annotation.Async
import org.springframework.util.ClassUtils
import java.util.concurrent.ConcurrentHashMap

/**
 * The pool a publication's listener runs on, read from the listener itself
 * (EG-525): the one its `@Async` names, or the shared pool.
 *
 * Modulith keeps the listener as Spring names it --
 * `com.x.GameService.onLobbyGameReadyToStart(com.x.LobbyGameReadyToStartEvent)`
 * -- and a resubmission runs it through its proxy, so on the pool its
 * `@Async` names. A listener this cannot find (a class gone since, an id of
 * its own) is taken to run on the shared pool, as every listener was before.
 */
internal class ListenerPools(
    private val shared: String,
) {
    private val byListener = ConcurrentHashMap<String, String>()

    fun of(publication: EventPublication): String =
        (publication as? TargetEventPublication)
            ?.targetIdentifier
            ?.value
            ?.let { listener -> byListener.computeIfAbsent(listener) { named(it) ?: shared } }
            ?: shared

    private fun named(listener: String): String? =
        runCatching {
            val signature = listener.substringBefore('(')
            val type = ClassUtils.forName(signature.substringBeforeLast('.'), javaClass.classLoader)
            val name = signature.substringAfterLast('.')
            val parameters =
                listener
                    .substringAfter('(')
                    .substringBefore(')')
                    .split(',')
                    .filter { it.isNotEmpty() }
            val method =
                type.declaredMethods.single { method ->
                    method.name == name && method.parameterTypes.map { it.name } == parameters
                }

            (
                AnnotatedElementUtils.findMergedAnnotation(method, Async::class.java)
                    ?: AnnotatedElementUtils.findMergedAnnotation(type, Async::class.java)
            )?.value
                ?.takeIf { it.isNotEmpty() }
        }.getOrNull()
}
