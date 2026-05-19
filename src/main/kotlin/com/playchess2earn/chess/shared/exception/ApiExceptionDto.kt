package com.playchess2earn.chess.shared.exception


class ApiExceptionDto(
    val code: Int, val message: String, val fieldErrors: List<String>?
) {
    constructor(code: Int, message: String) : this(code, message, null)
}