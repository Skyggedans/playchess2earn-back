package com.playchess2earn.chess.shared.event

import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaCodeUnit
import com.tngtech.archunit.core.domain.JavaMethod
import com.tngtech.archunit.core.domain.JavaModifier
import org.springframework.context.ApplicationEventPublisher
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource
import org.springframework.transaction.event.TransactionalEventListener

/**
 * Where, in [classes], an event that only a transaction can deliver is
 * published with no transaction running (EG-547).
 *
 * Such an event is one some `@TransactionalEventListener` without
 * `fallbackExecution` consumes -- every `@ApplicationModuleListener` is one.
 * A publishing site is a method that builds one and calls
 * [ApplicationEventPublisher.publishEvent]. It runs in a transaction when it,
 * or every method that leads to it, is one a transaction proxy wraps -- read
 * with Spring's own [AnnotationTransactionAttributeSource], so class-level and
 * meta-annotations (`@ApplicationModuleListener` is `REQUIRES_NEW`) count as
 * they do at runtime. A private method, or one nothing in [classes] calls, has
 * only what its callers give it; a call through an interface counts as a call
 * of its implementation. `NOT_SUPPORTED` and `NEVER` suspend whatever the
 * caller had.
 *
 * Bytecode, so a call inside a lambda belongs to the method that holds it --
 * one handed to `TransactionTemplate.execute` is not seen as inside it. And a
 * call cannot say whether it went through `self` or `this`: a `@Transactional`
 * method of the same class called through `this` skips the proxy, yet is
 * taken here at its annotation's word.
 */
class TransactionalPublishing(
    private val classes: JavaClasses,
) {
    private val attributes = AnnotationTransactionAttributeSource(false)

    /** Events some listener hears only after a commit, never without a transaction. */
    val events: Set<JavaClass> =
        classes
            .flatMap { it.methods }
            .filter {
                it.isAnnotatedWith(TransactionalEventListener::class.java) ||
                    it.isMetaAnnotatedWith(TransactionalEventListener::class.java)
            }.filter { listener ->
                val annotation = AnnotatedElementUtils.findMergedAnnotation(listener.reflect(), TransactionalEventListener::class.java)

                annotation != null && !annotation.fallbackExecution
            }.mapNotNull { it.rawParameterTypes.firstOrNull() }
            .toSet()

    /** Each method that builds one of [events] and publishes it, with what it builds. */
    val sites: Map<JavaCodeUnit, Set<JavaClass>> =
        classes
            .flatMap { it.codeUnits }
            .filter(::publishes)
            .associateWith(::builds)
            .filterValues { it.isNotEmpty() }

    /** Methods that build one of [events] and publish none: the guard cannot follow those. */
    val buildersThatDoNotPublish: List<String> =
        classes
            .flatMap { it.codeUnits }
            .filterNot(::publishes)
            .filter { unit -> builds(unit).any { it != unit.owner } }
            .map(::name)

    private val safe = mutableSetOf<JavaCodeUnit>()

    /** One line per site some way leads to with no transaction: the events, then that way, outermost first. */
    fun outsideTransaction(): List<String> =
        sites.mapNotNull { (site, built) ->
            pathOutside(site, emptySet())?.let { path ->
                built.joinToString(", ") { it.simpleName } + ": " + path.joinToString(" -> ", transform = ::name)
            }
        }

    private fun publishes(unit: JavaCodeUnit): Boolean =
        unit.methodCallsFromSelf.any {
            it.target.name == "publishEvent" && it.targetOwner.isAssignableTo(ApplicationEventPublisher::class.java)
        }

    private fun builds(unit: JavaCodeUnit): Set<JavaClass> =
        unit.constructorCallsFromSelf
            .map { it.targetOwner }
            .filter { built -> events.any { built.isAssignableTo(it.name) } }
            .toSet()

    /** A way from where nothing calls any more down to [unit] that no transaction covers, or null. */
    private fun pathOutside(
        unit: JavaCodeUnit,
        seen: Set<JavaCodeUnit>,
    ): List<JavaCodeUnit>? {
        if (unit in safe) return null

        when (transactionOf(unit)) {
            Transaction.STARTED -> return null
            Transaction.SUSPENDED -> return listOf(unit)
            Transaction.CALLERS -> Unit
        }

        val callers = callersOf(unit) - unit

        if (callers.isEmpty()) return listOf(unit)

        for (caller in callers - seen) {
            pathOutside(caller, seen + unit)?.let { return it + unit }
        }

        safe.add(unit)

        return null
    }

    private fun transactionOf(unit: JavaCodeUnit): Transaction {
        if (unit !is JavaMethod) return Transaction.CALLERS
        // A proxy never sees a private or a static call.
        if (JavaModifier.PRIVATE in unit.modifiers || JavaModifier.STATIC in unit.modifiers) return Transaction.CALLERS

        val attribute = attributes.getTransactionAttribute(unit.reflect(), unit.owner.reflect()) ?: return Transaction.CALLERS

        return when (attribute.propagationBehavior) {
            TransactionDefinition.PROPAGATION_NOT_SUPPORTED, TransactionDefinition.PROPAGATION_NEVER -> Transaction.SUSPENDED
            TransactionDefinition.PROPAGATION_SUPPORTS -> Transaction.CALLERS
            else -> Transaction.STARTED
        }
    }

    private fun callersOf(unit: JavaCodeUnit): Set<JavaCodeUnit> {
        if (unit !is JavaMethod) return unit.callsOfSelf.map { it.origin }.toSet()

        val parameters = unit.rawParameterTypes.map { it.name }.toTypedArray()
        val declarations =
            (unit.owner.allRawSuperclasses + unit.owner.allRawInterfaces)
                .mapNotNull { it.tryGetMethod(unit.name, *parameters).orElse(null) }

        return (declarations + unit).flatMap { method -> method.accessesToSelf.map { it.origin } }.toSet()
    }

    private fun name(unit: JavaCodeUnit) = "${unit.owner.simpleName}.${unit.name}"

    private enum class Transaction { STARTED, SUSPENDED, CALLERS }
}
