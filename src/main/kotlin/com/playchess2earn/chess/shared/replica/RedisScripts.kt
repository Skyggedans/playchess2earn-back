package com.playchess2earn.chess.shared.replica

import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.data.redis.serializer.RedisSerializer
import org.springframework.data.redis.serializer.StringRedisSerializer

private val plain = StringRedisSerializer()

/**
 * Runs [script] with its arguments and its result as plain strings.
 *
 * The template's own serializer would hand the script JSON instead: a string
 * arrives quoted and a Long as a typed array, so `tonumber` reads nothing and a
 * member never compares equal (RedisEncodingTest). The keys go through the
 * template's key serializer, which is plain already.
 */
@Suppress("UNCHECKED_CAST")
fun <T : Any> RedisTemplate<String, Any>.runScript(
    script: RedisScript<T>,
    keys: List<String>,
    vararg args: String,
): T? = execute(script, plain, plain as RedisSerializer<T>, keys, *args)
