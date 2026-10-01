package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal

/**
 * A game's whole SAN list, against Postgres (EG-500).
 *
 * Every move writes the list again — space-separated, the game row and its
 * round's alike — and the board is rebuilt from it whenever the cache is cold.
 * Both columns were the varchar(255) an unqualified String gets, so the list
 * stopped fitting around move 30: the next move failed on save with "value too
 * long for type character varying(255)", rolled back, and the game could not
 * go on. Every other game test mocks the repositories and plays a few moves,
 * so nothing noticed.
 */
class GameSanListRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var rounds: GameRoundRepository

    private lateinit var lobby: LobbyGame

    @BeforeEach
    fun match() {
        val zoe = users.save(User(email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER)))

        lobby =
            LobbyGame(
                id = "kt1999",
                bet = BigDecimal.ZERO,
                time = 300_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = zoe.nickname,
                type = GameType.PUBLIC,
                creator = zoe,
            )

        entityManager.persist(lobby)
    }

    private fun saveGameAndRound(sans: String) {
        val game =
            Game(
                id = "kt1999",
                lobby = lobby,
                sans = sans,
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
            )

        entityManager.persist(game)
        entityManager.persist(GameRound(game = game, number = 1, status = GameStatus.PROGRESS, sans = sans))
        entityManager.flush()
        entityManager.clear()
    }

    @Test
    fun `a 44-move game's SAN list is stored whole on the game and its round`() {
        // Kasparov - Topalov, Wijk aan Zee 1999: 87 plies, 366 characters. The
        // list passed 255 characters at 31...Kxa3, the 62nd ply.
        saveGameAndRound(KASPAROV_TOPALOV)

        assertThat(entityManager.find(Game::class.java, "kt1999").sans).isEqualTo(KASPAROV_TOPALOV).hasSize(366)
        assertThat(rounds.findByGameIdAndNumber("kt1999", 1)!!.sans).isEqualTo(KASPAROV_TOPALOV)
    }

    @Test
    fun `a SAN list has no ceiling of its own`() {
        // A game ends on the board or the clock, never on the length of its
        // record: a column with any fixed width is the same defect further out.
        // 1000 plies of knights going back and forth, 3999 characters.
        val shuffle = List(250) { "Nf3 Nf6 Ng1 Ng8" }.joinToString(" ")

        saveGameAndRound(shuffle)

        assertThat(entityManager.find(Game::class.java, "kt1999").sans).isEqualTo(shuffle).hasSize(3999)
        assertThat(rounds.findByGameIdAndNumber("kt1999", 1)!!.sans).isEqualTo(shuffle)
    }

    companion object {
        const val KASPAROV_TOPALOV =
            "e4 d6 d4 Nf6 Nc3 g6 Be3 Bg7 Qd2 c6 f3 b5 Nge2 Nbd7 Bh6 Bxh6 Qxh6 Bb7 a3 e5 " +
                "O-O-O Qe7 Kb1 a6 Nc1 O-O-O Nb3 exd4 Rxd4 c5 Rd1 Nb6 g3 Kb8 Na5 Ba8 Bh3 d5 " +
                "Qf4+ Ka7 Rhe1 d4 Nd5 Nbxd5 exd5 Qd6 Rxd4 cxd4 Re7+ Kb6 Qxd4+ Kxa5 b4+ Ka4 " +
                "Qc3 Qxd5 Ra7 Bb7 Rxb7 Qc4 Qxf6 Kxa3 Qxa6+ Kxb4 c3+ Kxc3 Qa1+ Kd2 Qb2+ Kd1 " +
                "Bf1 Rd2 Rd7 Rxd7 Bxc4 bxc4 Qxh8 Rd3 Qa8 c3 Qa4+ Ke1 f4 f5 Kc1 Rd2 Qa7"
    }
}
