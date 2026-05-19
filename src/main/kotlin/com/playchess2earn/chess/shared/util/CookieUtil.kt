package com.playchess2earn.chess.shared.util

import jakarta.servlet.http.Cookie
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.util.SerializationUtils
import java.util.*


object CookieUtil {
    fun getCookie(request: HttpServletRequest, name: String): Optional<Cookie> =
        Optional.ofNullable(request.cookies.find {
            it.name == name
        })

    fun addCookie(response: HttpServletResponse, name: String?, value: String?, maxAge: Int) {
        Cookie(name, value).apply {
            path = "/"
            isHttpOnly = true
            this.maxAge = maxAge

            response.addCookie(this)
        }
    }

    fun deleteCookie(request: HttpServletRequest, response: HttpServletResponse, name: String) {
        request.cookies.find {
            it.name == name
        }?.apply {
            value = ""
            path = "/"
            maxAge = 0

            response.addCookie(this)
        }
    }

    fun serialize(`object`: Any?): String =
        Base64.getUrlEncoder().encodeToString(SerializationUtils.serialize(`object`))

    fun <T> deserialize(cookie: Cookie, cls: Class<T>): T = cls.cast(
        SerializationUtils.deserialize(Base64.getUrlDecoder().decode(cookie.value))
    )
}