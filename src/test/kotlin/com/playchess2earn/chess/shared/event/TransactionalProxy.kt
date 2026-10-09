package com.playchess2earn.chess.shared.event

import org.aopalliance.intercept.MethodInterceptor
import org.springframework.aop.framework.ProxyFactory
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionManager
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource
import org.springframework.transaction.interceptor.TransactionInterceptor

/**
 * [target] behind the proxy Spring gives a bean: its own `@Transactional`
 * annotations, read as Spring reads them, over [transactions]. Whether a call
 * runs in a transaction is then the production annotation's doing, not the
 * test's. [ahead] runs before the transaction is opened, for a method the
 * test stands in for.
 */
fun <T : Any> transactional(
    target: T,
    transactions: PlatformTransactionManager,
    vararg ahead: MethodInterceptor,
): T {
    val proxy =
        ProxyFactory(target).apply {
            isProxyTargetClass = true
            ahead.forEach(::addAdvice)
            addAdvice(TransactionInterceptor(transactions as TransactionManager, AnnotationTransactionAttributeSource(false)))
        }

    @Suppress("UNCHECKED_CAST")
    return proxy.proxy as T
}
