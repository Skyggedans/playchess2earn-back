package com.playchess2earn.chess.notification

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

/**
 * The type → screen map. Every notification in the centre is tappable, so a
 * type whose link is wrong is a row that takes the user somewhere they did not
 * ask to go — and a type whose link falls back to `/` silently is a row that
 * looks tappable and does nothing useful.
 */
class NotificationLinkTest {

    private fun user(id: Long, nickname: String) =
        User(id = id, email = "$nickname@test", nickname = nickname, roles = listOf(UserRole.USER))

    private val recipient = user(1, "bob")

    private fun notification(
        type: NotificationType,
        lobbyGame: LobbyGame? = null,
        targetId: String? = null,
        fromUser: User? = null,
    ) = Notification(
        type = type,
        toUser = recipient,
        lobbyGame = lobbyGame,
        targetId = targetId,
        fromUser = fromUser,
    )

    private fun game(id: String) = LobbyGame(
        id = id,
        bet = BigDecimal.ZERO,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.RANDOM,
        creatorNickname = "alice",
        type = GameType.PUBLIC,
        creator = user(2, "alice"),
    )

    @Test
    fun `board-shaped types open the game they are about`() {
        listOf(
            NotificationType.INVITE_TO_GAME,
            NotificationType.GAME_ACCEPTED,
            NotificationType.GAME_DECLINED,
            NotificationType.YOUR_MOVE,
            NotificationType.TOURNAMENT_GAME_READY,
            NotificationType.GAME_STAKE_WON,
            NotificationType.GAME_STAKE_LOST,
        ).forEach { type ->
            assertThat(linkFor(notification(type, lobbyGame = game("g42"))))
                .`as`("%s", type)
                .isEqualTo("/g42")
        }
    }

    @Test
    fun `an outbid game opens the lobby, not its board`() {
        // What the reader wants is the Boost button on their own strip. The
        // game has not started — there is nothing on its board to look at —
        // and it is board-shaped enough to be mis-filed with the group above.
        assertThat(linkFor(notification(NotificationType.LOBBY_GAME_OUTBID, lobbyGame = game("g42"))))
            .isEqualTo("/")
    }

    @Test
    fun `a filed auto-withdrawal opens that request, not the wallet at large`() {
        listOf(
            NotificationType.AUTO_WITHDRAWAL_FILED,
            NotificationType.AUTO_WITHDRAWAL_APPROVED,
        ).forEach { type ->
            assertThat(linkFor(notification(type, targetId = "88")))
                .`as`("%s", type)
                .isEqualTo("/wallet/withdraw/88")
        }
    }

    @Test
    fun `a withdrawal notification with no target still lands somewhere useful`() {
        listOf(
            NotificationType.AUTO_WITHDRAWAL_FILED,
            NotificationType.AUTO_WITHDRAWAL_APPROVED,
        ).forEach { type ->
            assertThat(linkFor(notification(type)))
                .`as`("%s", type)
                .isEqualTo("/@me/wallet")
        }
    }

    @Test
    fun `tournament types open the tournament named by targetId`() {
        assertThat(linkFor(notification(NotificationType.TOURNAMENT_STARTING, targetId = "t7")))
            .isEqualTo("/tournament/t7")
        assertThat(linkFor(notification(NotificationType.TOURNAMENT_PRIZE_WON, targetId = "t7")))
            .isEqualTo("/tournament/t7")
    }

    @Test
    fun `a verdict opens the case it decided, not just the tab`() {
        // The client parses ?case= and expands that verdict in the archive, and
        // nothing ever built such an address (EG-673). The queue has no case to
        // name, so it stays on the tab.
        assertThat(linkFor(notification(NotificationType.TRIBUNAL_VERDICT, targetId = "1531")))
            .isEqualTo("/@me/tribunal?case=1531")
        assertThat(linkFor(notification(NotificationType.FAIRPLAY_VERDICT_OVERTURNED, targetId = "1531")))
            .isEqualTo("/@me/tribunal?case=1531")
        assertThat(linkFor(notification(NotificationType.TRIBUNAL_CASE_OPENED, targetId = "1531")))
            .isEqualTo("/@me/tribunal")
    }

    @Test
    fun `tribunal, wallet and settings types open their own screen`() {
        // A row written before the case id was carried still opens the tab
        // rather than an address with a hole in it.
        assertThat(linkFor(notification(NotificationType.TRIBUNAL_VERDICT))).isEqualTo("/@me/tribunal")
        assertThat(linkFor(notification(NotificationType.TRIBUNAL_CASE_OPENED))).isEqualTo("/@me/tribunal")
        // Where the archive shows the case overturned (EG-571).
        assertThat(linkFor(notification(NotificationType.FAIRPLAY_VERDICT_OVERTURNED))).isEqualTo("/@me/tribunal")

        assertThat(linkFor(notification(NotificationType.DEPOSIT_CREDITED))).isEqualTo("/@me/wallet")
        assertThat(linkFor(notification(NotificationType.AUTO_WITHDRAWAL_FILED))).isEqualTo("/@me/wallet")
        assertThat(linkFor(notification(NotificationType.AUTO_WITHDRAWAL_APPROVED))).isEqualTo("/@me/wallet")

        // Not the wallet: a paused instruction is turned back on in Settings,
        // which is also what the notification's own copy tells the user to do.
        assertThat(linkFor(notification(NotificationType.AUTO_WITHDRAWAL_PAUSED)))
            .isEqualTo("/settings/payments")
    }

    @Test
    fun `social types open the other person's profile`() {
        val alice = user(2, "alice")

        listOf(
            NotificationType.FRIENDSHIP_REQUESTED,
            NotificationType.FRIENDSHIP_ACCEPTED,
            NotificationType.FRIENDSHIP_REMOVED,
            NotificationType.FRIENDSHIP_DECLINED,
            NotificationType.FOLLOWED,
        ).forEach { type ->
            assertThat(linkFor(notification(type, fromUser = alice)))
                .`as`("%s", type)
                .isEqualTo("/@alice")
        }
    }

    @Test
    fun `a row missing the part its link needs degrades to home rather than a broken path`() {
        // Rows written before `targetId` existed have none, and a lobby game
        // can be deleted out from under a notification. Either way the client
        // must not be handed "/tournament/null".
        assertThat(linkFor(notification(NotificationType.TOURNAMENT_STARTING))).isEqualTo("/")
        assertThat(linkFor(notification(NotificationType.YOUR_MOVE))).isEqualTo("/")
        assertThat(linkFor(notification(NotificationType.FOLLOWED))).isEqualTo("/")
    }

    @Test
    fun `every type produces an absolute client path`() {
        NotificationType.entries.forEach { type ->
            val link =
                linkFor(
                    notification(type, lobbyGame = game("g1"), targetId = "t1", fromUser = user(2, "alice")),
                )

            assertThat(link).`as`("%s", type).startsWith("/")
            assertThat(link).`as`("%s", type).doesNotContain("null")
        }
    }

    @Test
    fun `a direct message links to the thread, and to the inbox without one`() {
        assertThat(linkFor(notification(NotificationType.DIRECT_MESSAGE, targetId = "3")))
            .isEqualTo("/messages/3")

        // The bell should land where the message is rather than on an inbox the
        // reader still has to search.
        assertThat(linkFor(notification(NotificationType.DIRECT_MESSAGE)))
            .isEqualTo("/messages")
    }
}
