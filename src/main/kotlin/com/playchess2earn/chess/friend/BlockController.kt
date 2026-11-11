package com.playchess2earn.chess.friend

import com.playchess2earn.chess.friend.dto.BlockedUserDto
import com.playchess2earn.chess.user.UserService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** The signed-in player's block list (EG-734). Every route is their own. */
@RestController
@RequestMapping("/blocks")
class BlockController(
    private val blockService: BlockService,
    private val userService: UserService,
) {
    @GetMapping
    fun blocked(authentication: Authentication): List<BlockedUserDto> =
        blockService.blockedBy(userService.getAuthenticatedUser(authentication))

    @PostMapping("/{userId}")
    fun block(
        @PathVariable userId: Long,
        authentication: Authentication,
    ) {
        blockService.block(userService.getAuthenticatedUser(authentication), userId)
    }

    @DeleteMapping("/{userId}")
    fun unblock(
        @PathVariable userId: Long,
        authentication: Authentication,
    ) {
        blockService.unblock(userService.getAuthenticatedUser(authentication), userId)
    }
}
