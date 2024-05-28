package com.playchess2earn.chess.service.impl;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import com.antkorwin.xsync.XSync;
import com.google.api.client.http.HttpStatusCodes;
import com.google.gson.Gson;
import com.playchess2earn.chess.dto.stomp.StompGameDto;
import com.playchess2earn.chess.dto.stomp.StompGameInteractionDto;
import com.playchess2earn.chess.dto.stomp.StompGameMoveDto;
import com.playchess2earn.chess.dto.stomp.StompGameShortDto;
import com.playchess2earn.chess.entity.Game;
import com.playchess2earn.chess.entity.GameMove;
import com.playchess2earn.chess.entity.GameTimers;
import com.playchess2earn.chess.entity.LobbyGame;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.GameSide;
import com.playchess2earn.chess.enums.GameStatus;
import com.playchess2earn.chess.enums.GameTimeLimit;
import com.playchess2earn.chess.enums.GameVariant;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.exception.GameException;
import com.playchess2earn.chess.mapper.GameMapper;
import com.playchess2earn.chess.mapper.lichess.LichessMapper;
import com.playchess2earn.chess.repository.GameRepository;
import com.playchess2earn.chess.service.GameService;
import com.playchess2earn.chess.service.MoneyService;
import com.playchess2earn.chess.service.UserService;

import chess.LichessGame;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
class LichessCacheEntry {
    @Enumerated(EnumType.STRING)
    private GameVariant variant;

    private List<String> sans;
}

@Service
public class GameServiceImpl implements GameService {

    private static final String CACHE_GAME_TIMERS = "timers_cache";
    private static final String CACHE_BOARDS = "boards_cache";
    private static final String CACHE_GAMES = "games_cache";
    private static final String CACHE_LICHESS_GAMES = "lichess_cache";
    private static final String CACHE_RUNNING_GAMES = "running_games_cache";
    private static final String TOPIC_GAME_ID = "/topic/game/%s";
    private static final String TOPIC_GAME_ERROR_ID = "/topic/game/error/%s";
    private static final String TOPIC_RUNNING = "/topic/running/%s";

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private GameRepository gameRepository;

    @Autowired
    private GameMapper gameMapper;

    @Autowired
    private Gson gson;

    @Autowired
    private LichessMapper lichessMapper;

    @Autowired
    private MoneyService moneyService;

    @Autowired
    private RedisTemplate<String, Object> redisTemplate;

    @Lazy
    @Autowired
    private GameService self;

    @Autowired
    private SimpMessagingTemplate socket;

    @Autowired
    private UserService userService;

    @Autowired
    private XSync<Long> xSync;

    @Override
    public void checkGameTimers(String gameId) {
        getGameTimersFromCache(gameId).ifPresent((gameTimers) -> {
            final var currentTime = System.currentTimeMillis();
            final var expired = gameTimers.getExpiration() <= currentTime;

            if (expired) {
                final var winnerSide = gameTimers.getSide().negate();
                final var game = self.getGame(gameId);

                if (gameTimers.getSide().equals(GameSide.WHITE)) {
                    game.setWhitePlayerTime(0);
                } else {
                    game.setBlackPlayerTime(0);
                }

                game.setCurrentSide(null);
                game.setWinnerSide(winnerSide);
                game.setStatus(GameStatus.TIMEOUT);

                incrementScoreForWinner(game, winnerSide);
                clearGameCaches(game);

                final var gameDto = self.saveGameAndMemoGameDto(game);

                sendGameState(gameMapper.mapToStompShortDto(gameDto));
                updateRunningGamesCachesAndSend(game);
            }
        });
    }

    @Override
    public void createGame(LobbyGame lobby) {
        final var whitePlayerUser = lobby.getWhitePlayer();
        final var blackPlayerUser = lobby.getBlackPlayer();

        if (whitePlayerUser == null || blackPlayerUser == null) {
            throw new ApiException(HttpStatusCodes.STATUS_CODE_NOT_FOUND, "User not found");
        }

        final var variant = lichessMapper.mapToLichessVariant(lobby.getVariant());
        final var lichessGameMapper = LichessGame.create(variant);

        final var game = Game.builder()
                .whitePlayerNickname(whitePlayerUser.getNickname())
                .blackPlayerNickname(blackPlayerUser.getNickname())
                .whitePlayerTime(lobby.getTime())
                .blackPlayerTime(lobby.getTime())
                .timeLimit(lobby.getTimeLimit())
                .status(GameStatus.START)
                .lobby(lobby)
                .currentSide(GameSide.WHITE)
                .moves(new ArrayList<>())
                .fen(lichessGameMapper.getFen())
                .halfMoves(lichessGameMapper.getPly())
                .fullMoves(lichessGameMapper.getFullMoveNumber())
                .build();

        final var gameDto = self.saveGameAndMemoGameDto(game);

        updateLichessGamesCache(game, lichessGameMapper);
        sendGameState(gameDto);
        updateRunningGamesCachesAndSend(game);
    }

    @Override
    // @Cacheable(value = CACHE_GAMES, key = "#gameId")
    public Game getGame(String gameId) {
        return gameRepository.findById(gameId)
                .orElseThrow(() -> new ApiException(HttpStatusCodes.STATUS_CODE_NOT_FOUND, "Game not found"));
    }

    @Override
    // @Cacheable(value = CACHE_GAMES, key = "#gameId")
    public StompGameDto getGameDto(String gameId) {
        final var game = self.getGame(gameId);

        return gameMapper.mapToStompDto(game);
    }

    @Override
    @Cacheable(value = CACHE_GAME_TIMERS, key = "#gameId")
    public GameTimers getGameTimers(String gameId, GameSide side, long expiration) {
        return new GameTimers(side, expiration);
    }

    @Override
    @Cacheable(value = CACHE_RUNNING_GAMES, key = "#userId")
    public List<StompGameDto> getRunningGames(long userId) {
        final var games = gameRepository
                .findAllByLobbyWhitePlayerIdOrLobbyBlackPlayerIdAndStatusInOrderByUpdatedAtDesc(userId, userId,
                        List.of(GameStatus.START, GameStatus.PROGRESS, GameStatus.OFFER_DRAW,
                                GameStatus.OFFER_REVERT_MOVE, GameStatus.REVERT_MOVE));

        return games.stream().map(gameMapper::mapToStompDto).collect(Collectors.toList());
    }

    @Override
    public void processInteraction(Authentication authentication, String gameId, StompGameInteractionDto interaction) {
        final var user = userService.getAuthenticatedUser(authentication);
        final var game = self.getGame(gameId);

        checkAccess(user, game);

        switch (interaction.getInteraction()) {
            case DRAW -> draw(interaction, user, game);
            case GIVE_UP -> giveUp(user, game);
            case REVERT_MOVE -> revertMove(interaction, user, game);
            case CANCEL_GAME -> cancelGame(user, game);
            case REMATCH -> rematch(interaction, user, game);
        }

        final var gameDto = self.saveGameAndMemoGameDto(game);

        switch (interaction.getInteraction()) {
            case REMATCH -> sendGameState(gameDto);
            default -> sendGameState(gameMapper.mapToStompShortDto(gameDto));
        }

        updateRunningGamesCachesAndSend(game);
    }

    @Override
    public void move(Authentication authentication, String gameId, StompGameMoveDto gameMoveDto) {
        final var user = userService.getAuthenticatedUser(authentication);
        final var game = getGame(gameId);

        checkAccess(user, game);

        if (game.getStatus().equals(GameStatus.OFFER_DRAW) || game.getStatus().equals(GameStatus.OFFER_REVERT_MOVE)
                || game.getStatus().equals(GameStatus.REVERT_MOVE)) {
            game.setStatus(GameStatus.PROGRESS);
        }

        if (!game.getStatus().isInProgress()) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), HttpStatus.BAD_REQUEST.value(),
                    "Game not in progress", gameMapper.mapToStompDto(game));
        }

        final var lichessGame = getLichessGame(gameId);
        final var fromSquare = gameMoveDto.getFromSquare();
        final var toSquare = gameMoveDto.getToSquare();
        final var orig = LichessGame.getSquareFromKey(fromSquare).getAsInt();
        final var dest = LichessGame.getSquareFromKey(toSquare).getAsInt();
        final var legalMoves = lichessGame.getLegalMoves();

        final var piece = lichessGame.getPieceAt(orig)
                .orElseThrow(() -> new GameException(String.format(TOPIC_GAME_ERROR_ID,
                        game.getId()),
                        HttpStatus.BAD_REQUEST.value(),
                        "No piece at specified square", gameMapper.mapToStompDto(game)));

        final var currentMoveSide = lichessMapper.mapToGameSide(lichessGame.getCurrentColor());
        String san = "";
        String uci = "";

        // if (gameMoveDto.getIsDrop()) {
        // final var role = gameMoveDto.get
        // final var maybeDrop = promotion != null ? lichessGame.drop(dest)
        // : lichessGame.move(orig, dest);

        // final var moveResult = maybeDrop
        // .orElseThrow(() -> new GameException(String.format(TOPIC_GAME_ERROR_ID,
        // game.getId()),
        // HttpStatus.BAD_REQUEST.value(),
        // "Move was unsuccessful", gameMapper.mapToStompDto(game)));

        // san = moveResult.san();
        // uci = lichessGame.getMoveUci(moveResult);
        // } else {
        final var promotion = gameMoveDto.getPromotion();

        if (promotion != null) {
            validateMove(game, lichessGame, orig, dest, promotion);
            lichessGame.move(orig, dest, promotion);
        } else {
            validateMove(game, lichessGame, orig, dest);
            lichessGame.move(orig, dest);
        }

        san = lichessGame.getLastMoveSan().orElse(null);
        uci = lichessGame.getLastMoveUci().orElse(null);
        // }

        updateLichessGamesCache(game, lichessGame);

        final var currentTime = System.currentTimeMillis();

        updatePlayerTimes(game, currentMoveSide, currentTime);

        final var gameMove = GameMove.builder()
                .fromSquare(fromSquare)
                .toSquare(toSquare)
                .piece(piece)
                .side(currentMoveSide)
                .time(currentTime)
                .whitePlayerTime(game.getWhitePlayerTime())
                .blackPlayerTime(game.getBlackPlayerTime())
                .san(san)
                .uci(uci)
                .number(lichessGame.getFullMoveNumber())
                .build();

        final var nextMoveSide = currentMoveSide.negate();
        final var sans = String.join(" ", lichessGame.getSans());

        game.getMoves().add(gameMove);
        game.setCurrentSide(nextMoveSide);
        game.setFen(lichessGame.getFen());
        game.setSans(sans);
        game.setHalfMoves(lichessGame.getPly());
        game.setFullMoves(lichessGame.getFullMoveNumber());
        game.setLastMove(gameMove);

        if (currentMoveSide.equals(GameSide.BLACK) && game.getStatus().equals(GameStatus.START)) {
            game.setStatus(GameStatus.PROGRESS);
        }

        if (lichessGame.isAutoDraw() || lichessGame.isInsufficientMaterial()) {
            declareDraw(game);
        } else if (lichessGame.isCheckMate()) {
            declareCheckmate(game, currentMoveSide);
        } else if (game.getLobby().getTimeLimit().equals(GameTimeLimit.LIMITED)
                && game.getStatus().equals(GameStatus.PROGRESS)) {
            updateGameTimersCache(game, nextMoveSide);
        }

        final var gameDto = self.saveGameAndMemoGameDto(game);

        sendGameState(gameMapper.mapToStompShortDto(gameDto));
        updateRunningGamesCachesAndSend(game);
    }

    @Override
    public void rematch(StompGameInteractionDto interaction, User user, Game game) {
        if (isRematchOfferConfirmed(interaction, user, game)) {
            final var lichessVariant = lichessMapper.mapToLichessVariant(game.getLobby().getVariant());
            final var lichessGame = LichessGame.create(lichessVariant);

            updateLichessGamesCache(game, lichessGame);

            final var lobby = game.getLobby();

            game.setBlackPlayerTime(lobby.getTime());
            game.setCurrentSide(GameSide.WHITE);
            game.setFen(lichessGame.getFen());
            game.setHalfMoves(lichessGame.getPly());
            game.setFullMoves(lichessGame.getFullMoveNumber());
            game.setLastMove(null);
            game.setMoves(new ArrayList<>());
            game.setOfferNickname(null);
            game.setRematchOffered(null);
            game.setStatus(GameStatus.START);
            game.setTimesPlayed(game.getTimesPlayed() + 1);
            game.setWhitePlayerTime(lobby.getTime());
            game.setWinnerSide(null);
        }
    }

    @Override
    @CachePut(value = CACHE_GAMES, key = "#game.id")
    public StompGameDto saveGameAndMemoGameDto(Game game) {
        final var gameDto = gameMapper.mapToStompDto(gameRepository.save(game));

        return gameDto;
    }

    @Override
    public void sendGameState(StompGameShortDto gameDto) {
        socket.convertAndSend(String.format(TOPIC_GAME_ID, gameDto.getId()), gameDto);
    }

    @Override
    public void sendRunningGames(long userId) {
        final var runningGames = self.getRunningGames(userId);

        socket.convertAndSend(String.format(TOPIC_RUNNING, userId), runningGames);
    }

    @Override
    public void sendRunningGames(long userId, List<StompGameDto> runningGames) {
        socket.convertAndSend(String.format(TOPIC_RUNNING, userId), runningGames);
    }

    @CachePut(value = CACHE_RUNNING_GAMES, key = "#userId")
    public List<StompGameDto> updateUsersRunningGamesCache(long userId, Game game) {
        return xSync.evaluate(userId, () -> {
            final var runningGames = self.getRunningGames(userId);

            if (runningGames != null) {
                runningGames.removeIf(gameDto -> gameDto.getId().equals(game.getId()));

                if (game.getStatus().isInProgress() || game.getStatus().equals(GameStatus.OFFER_REMATCH)) {
                    runningGames.add(0, gameMapper.mapToStompDto(game));
                }

                return runningGames;
            } else {
                return List.of(gameMapper.mapToStompDto(game));
            }
        });
    }

    private void cancelGame(User user, Game game) {
        if (!game.getStatus().equals(GameStatus.START) && !game.getStatus().equals(GameStatus.REVERT_MOVE)) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    HttpStatusCodes.STATUS_CODE_BAD_REQUEST,
                    "Cannot cancel a game in progress", gameMapper.mapToStompDto(game));
        }

        moneyService.takeCommission(user);
        game.setStatus(GameStatus.CANCEL);

        clearGameCaches(game);
    }

    private void checkAccess(User user, Game game) {
        if (!game.getWhitePlayerNickname().equals(user.getNickname())
                && !game.getBlackPlayerNickname().equals(user.getNickname())) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    HttpStatusCodes.STATUS_CODE_FORBIDDEN, "User is not in the game",
                    gameMapper.mapToStompDto(game));
        }
    }

    private void clearGameCaches(Game game) {
        evictBoardFromCache(game.getId());
        evictGameTimersFromCache(game.getId());
    }

    private void declareCheckmate(Game game, GameSide side) {
        game.setStatus(GameStatus.FINISH);
        game.setCurrentSide(null);
        game.setWinnerSide(side);

        incrementScoreForWinner(game, side);
        clearGameCaches(game);
    }

    private void declareDraw(Game game) {
        game.setStatus(GameStatus.DRAW);
        game.setCurrentSide(null);
        game.setWinnerSide(null);

        clearGameCaches(game);
    }

    private void draw(StompGameInteractionDto interaction, User user, Game game) {
        if (isOfferConfirmed(interaction, user, game, GameStatus.OFFER_DRAW)) {
            declareDraw(game);
        }
    }

    private void evictBoardFromCache(String gameId) {
        cacheManager.getCache(CACHE_BOARDS).evict(gameId);
    }

    private void evictGameTimersFromCache(String gameId) {
        cacheManager.getCache(CACHE_GAME_TIMERS).evict(gameId);
    }

    private LichessGame getLichessGame(String gameId) {
        final var json = cacheManager.getCache(CACHE_LICHESS_GAMES).get(gameId, String.class);

        if (json != null) {
            final var entry = gson.fromJson(json, LichessCacheEntry.class);
            final var variant = lichessMapper.mapToLichessVariant(entry.getVariant());

            return LichessGame.create(variant, entry.getSans());
        } else {
            return getDefaultLichessGame(gameId);
        }
    }

    private LichessGame getDefaultLichessGame(String gameId) {
        final var game = self.getGame(gameId);
        final var variant = lichessMapper.mapToLichessVariant(game.getLobby().getVariant());
        final var sans = Arrays.asList(game.getSans().split(" "));

        return LichessGame.create(variant, sans);
    }

    private Optional<GameTimers> getGameTimersFromCache(String gameId) {
        return Optional.ofNullable(cacheManager.getCache(CACHE_GAME_TIMERS).get(gameId, GameTimers.class));
    }

    // private Color getColorByNickname(Game game, User user) {
    //     return game.getWhitePlayerNickname().equals(user.getNickname()) ? LichessColorHolder.white()
    //             : LichessColorHolder.black();
    // }

    private GameSide getSideByNickname(Game game, User user) {
        return game.getWhitePlayerNickname().equals(user.getNickname()) ? GameSide.WHITE : GameSide.BLACK;
    }

    private void giveUp(User user, Game game) {
        if (!game.getStatus().equals(GameStatus.PROGRESS)) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    HttpStatusCodes.STATUS_CODE_BAD_REQUEST, "Game not in progress",
                    gameMapper.mapToStompDto(game));
        }

        final var side = getSideByNickname(game, user);
        final var winnerSide = side.negate();

        game.setStatus(GameStatus.GIVE_UP);
        game.setWinnerSide(winnerSide);

        incrementScoreForWinner(game, winnerSide);
        clearGameCaches(game);
    }

    private void incrementScoreForWinner(Game game, GameSide winnerSide) {
        if (winnerSide.equals(GameSide.WHITE)) {
            game.setWhitePlayerScore(game.getWhitePlayerScore() + 1);
        } else {
            game.setBlackPlayerScore(game.getBlackPlayerScore() + 1);
        }
    }

    private boolean isOfferConfirmed(StompGameInteractionDto interaction, User user, Game game, GameStatus status) {
        game.setRematchOffered(null);

        switch (interaction.getAction()) {
            case OFFER -> {
                if (!game.getStatus().isInProgress()) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            HttpStatusCodes.STATUS_CODE_BAD_REQUEST,
                            "Game not in progress", gameMapper.mapToStompDto(game));
                }

                if (game.getOfferNickname() != null) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            HttpStatusCodes.STATUS_CODE_BAD_REQUEST,
                            "Offer has been sent", gameMapper.mapToStompDto(game));
                }

                game.setOfferNickname(user.getNickname());
                game.setStatus(GameStatus.getStatus(interaction.getAction(), interaction.getInteraction()));
            }
            case CONFIRM -> {
                if (!game.getStatus().equals(status)) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            HttpStatusCodes.STATUS_CODE_BAD_REQUEST,
                            "Unable to confirm the offer", gameMapper.mapToStompDto(game));
                }

                if (game.getOfferNickname().equals(user.getNickname())) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            HttpStatusCodes.STATUS_CODE_BAD_REQUEST,
                            "Please wait for your opponent to consider your offer", gameMapper.mapToStompDto(game));
                }

                game.setOfferNickname(null);
                game.setStatus(GameStatus.PROGRESS);

                return true;
            }
            case CANCEL -> {
                if (game.getOfferNickname() == null) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            HttpStatusCodes.STATUS_CODE_BAD_REQUEST, "Game can't be canceled",
                            gameMapper.mapToStompDto(game));
                }

                game.setOfferNickname(null);
                game.setStatus(game.getRematchOffered() ? GameStatus.FINISH : GameStatus.PROGRESS);
            }
        }

        return false;
    }

    private boolean isRematchOfferConfirmed(StompGameInteractionDto interaction, User user, Game game) {
        switch (interaction.getAction()) {
            case OFFER -> {
                if (game.getOfferNickname() != null) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            HttpStatusCodes.STATUS_CODE_BAD_REQUEST,
                            "Offer has been sent", gameMapper.mapToStompDto(game));
                }

                game.setOfferNickname(user.getNickname());
                game.setRematchOffered(true);
            }
            case CONFIRM -> {
                if (!game.getRematchOffered()) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            HttpStatusCodes.STATUS_CODE_BAD_REQUEST,
                            "Unable to confirm the offer", gameMapper.mapToStompDto(game));
                }

                if (game.getOfferNickname().equals(user.getNickname())) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            HttpStatusCodes.STATUS_CODE_BAD_REQUEST,
                            "Please wait for your opponent to consider your offer", gameMapper.mapToStompDto(game));
                }

                game.setOfferNickname(null);

                return true;
            }
            case CANCEL -> {
                if (game.getOfferNickname() == null) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            HttpStatusCodes.STATUS_CODE_BAD_REQUEST, "Game can't be canceled",
                            gameMapper.mapToStompDto(game));
                }

                game.setOfferNickname(null);
                game.setRematchOffered(false);
            }
        }

        return false;
    }

    private void revertMove(StompGameInteractionDto interaction, User user, Game game) {
        if (isOfferConfirmed(interaction, user, game, GameStatus.OFFER_REVERT_MOVE)) {
            final var moves = game.getMoves();

            if (moves.isEmpty()) {
                throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                        HttpStatusCodes.STATUS_CODE_BAD_REQUEST, "Unable to revert move",
                        gameMapper.mapToStompDto(game));
            }

            final var lichessGame = getLichessGame(game.getId());

            lichessGame.undoMove();
            updateLichessGamesCache(game, lichessGame);

            moves.remove(moves.size() - 1);

            final var gameMove = moves.get(moves.size() - 1);
            final var currentColor = lichessGame.getCurrentColor();
            final var currentSide = lichessMapper.mapToGameSide(currentColor);

            game.setBlackPlayerTime(gameMove.getBlackPlayerTime());
            game.setCurrentSide(currentSide);
            game.setFen(lichessGame.getFen());
            game.setHalfMoves(lichessGame.getPly());
            game.setFullMoves(lichessGame.getFullMoveNumber());
            game.setLastMove(gameMove);
            game.setStatus(GameStatus.REVERT_MOVE);
            game.setWhitePlayerTime(gameMove.getWhitePlayerTime());

            if (game.getTimeLimit().equals(GameTimeLimit.LIMITED) && moves.size() >= 2) {
                updateGameTimersCache(game, currentSide);
            } else {
                evictGameTimersFromCache(game.getId());
            }
        }
    }

    private void updateLichessGamesCache(Game game, LichessGame lichessGame) {
        final var entry = LichessCacheEntry.builder()
                .variant(game.getLobby().getVariant())
                .sans(lichessGame.getSans())
                .build();

        final var json = gson.toJson(entry);

        cacheManager.getCache(CACHE_LICHESS_GAMES).put(game.getId(), json);

        long ttl;

        if (game.getTimeLimit().equals(GameTimeLimit.LIMITED)) {
            ttl = Math.max(game.getWhitePlayerTime(), game.getBlackPlayerTime()) / 1000
                    + Duration.ofSeconds(300).toSeconds();
        } else {
            ttl = Duration.ofDays(1).toSeconds();
        }

        redisTemplate.expire(CACHE_LICHESS_GAMES + "::" + game.getId(), ttl, TimeUnit.SECONDS);
    }

    private void updateRunningGamesCachesAndSend(Game game) {
        final var whitePlayerId = game.getLobby().getWhitePlayer().getId();
        final var blackPlayerId = game.getLobby().getBlackPlayer().getId();
        final var whitePlayerRunningGames = self.updateUsersRunningGamesCache(whitePlayerId, game);
        final var blackPlayerRunningGames = self.updateUsersRunningGamesCache(blackPlayerId, game);

        sendRunningGames(whitePlayerId, whitePlayerRunningGames);
        sendRunningGames(blackPlayerId, blackPlayerRunningGames);
    }

    private void updateGameTimersCache(Game game, GameSide side) {
        final var currentTime = System.currentTimeMillis();
        final var timeLeft = side.equals(GameSide.WHITE) ? game.getWhitePlayerTime()
                : game.getBlackPlayerTime();
        final var timeExpiration = currentTime + timeLeft;

        self.getGameTimers(game.getId(), side, timeExpiration);
        redisTemplate.expire(CACHE_GAME_TIMERS + "::" + game.getId(),
                Duration.ofMillis(timeLeft).plus(Duration.ofSeconds(15)).toSeconds(),
                TimeUnit.SECONDS);
    }

    private void updatePlayerTimes(Game game, GameSide side, Long currentTime) {
        final var moves = game.getMoves();
        final var gameTime = game.getLobby().getTimeLimit();

        if (gameTime.equals(GameTimeLimit.LIMITED) && game.getStatus().isInProgress()
                && moves.size() >= 2) {
            final var lastMove = game.getLastMove();
            final Long timeSpentOnMove = currentTime - lastMove.getTime();

            if (side.equals(GameSide.WHITE)) {
                final Long timeLeft = game.getWhitePlayerTime() - timeSpentOnMove + game.getLobby().getTimeIncrement();

                game.setWhitePlayerTime(timeLeft.intValue());
            } else {
                final Long timeLeft = game.getBlackPlayerTime() - timeSpentOnMove + game.getLobby().getTimeIncrement();

                game.setBlackPlayerTime(timeLeft.intValue());
            }
        }
    }

    private void validateMove(Game game, LichessGame lichessGame, int from, int to) {
        final var hasValidMove = lichessGame.isMoveLegal(from, to);

        if (!hasValidMove) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    HttpStatusCodes.STATUS_CODE_BAD_REQUEST, "Move is illegal",
                    gameMapper.mapToStompDto(game));
        }
    }

    private void validateMove(Game game, LichessGame lichessGame, int from, int to, char promotion) {
        final var hasValidMove = lichessGame.isMoveLegal(from, to, promotion);

        if (!hasValidMove) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    HttpStatusCodes.STATUS_CODE_BAD_REQUEST, "Move is illegal",
                    gameMapper.mapToStompDto(game));
        }
    }
}
