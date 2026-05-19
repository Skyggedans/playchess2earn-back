package com.playchess2earn.chess.shared.web

import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController


@RestController
@RequestMapping("/")
class HomeController {
    @GetMapping
    fun home(): String = "Hello, home!"
}