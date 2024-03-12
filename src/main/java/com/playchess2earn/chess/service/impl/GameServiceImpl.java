package com.playchess2earn.chess.service.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CachePut;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import com.github.bhlangonijr.chesslib.Board;
import com.github.bhlangonijr.chesslib.Piece;
import com.github.bhlangonijr.chesslib.Side;
import com.github.bhlangonijr.chesslib.Square;
import com.github.bhlangonijr.chesslib.move.Move;
import com.google.gson.Gson;
import com.playchess2earn.chess.dto.GameDto;
import com.playchess2earn.chess.dto.GameInteractionDto;
import com.playchess2earn.chess.dto.GameMoveDto;
import com.playchess2earn.chess.entity.Game;
import com.playchess2earn.chess.entity.GameMove;
import com.playchess2earn.chess.entity.GameTimers;
import com.playchess2earn.chess.entity.Lobby;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.GameStatus;
import com.playchess2earn.chess.enums.GameTimeLimit;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.exception.GameException;
import com.playchess2earn.chess.mapper.GameMapper;
import com.playchess2earn.chess.repository.GameRepository;
import com.playchess2earn.chess.service.GameService;
import com.playchess2earn.chess.service.MoneyService;
import com.playchess2earn.chess.service.MoveService;
import com.playchess2earn.chess.service.UserService;

@Service
public class GameServiceImpl implements GameService {

    private final String CACHE_CHESS_BOARD_NAME = "boards_cache";
    private final String CACHE_GAMES = "games_cache";
    private final String CACHE_GAME_TIMERS = "timers_cache";
    private final String TOPIC_GAME_ID = "/topic/game/%s";
    private final String TOPIC_GAME_ERROR_ID = "/topic/game/error/%s";

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private GameRepository gameRepository;

    @Autowired
    private GameMapper gameMapper;

    @Autowired
    private Gson gson;

    @Autowired
    private MoneyService moneyService;

    @Autowired
    private MoveService moveService;

    @Lazy
    @Autowired
    private GameService self;

    @Autowired
    private SimpMessagingTemplate socket;

    @Autowired
    private UserService userService;

    @Override
    public void checkGameTimers(String gameId) {
        final long currentTime = System.currentTimeMillis();
        final GameTimers gameTimers = getGameTimersFromCache(gameId);
        final boolean expired = gameTimers.getExpiration() <= currentTime;

        if (expired) {
            final Side winnerSide = gameTimers.getSide().flip();
            final Game game = self.getGame(gameTimers.gameId);

            if (gameTimers.getSide().equals(Side.WHITE)) {
                game.setWhitePlayerTime(0);
            } else {
                game.setBlackPlayerTime(0);
            }

            game.setCurrentSide(null);
            game.setWinnerSide(winnerSide);
            game.setStatus(GameStatus.TIMEOUT);

            incrementScoreForWinner(game, winnerSide);
            clearGameCaches(gameTimers.gameId);

            final GameDto gameDto = self.saveGameAndMemoGameDto(game);

            socket.convertAndSend(String.format(TOPIC_GAME_ID, game.getId()), gameMapper.mapToShort(gameDto));
        }
    }

    @Override
    public void createGame(Lobby lobby) {
        final User whitePlayer = lobby.getWhitePlayer();
        final User blackPlayer = lobby.getBlackPlayer();

        if (whitePlayer == null || blackPlayer == null) {
            throw new ApiException(404, "User not found");
        }

        final Board board = new Board();
        final Game game = new Game();

        game.setWhitePlayerNickname(whitePlayer.getNickname());
        game.setBlackPlayerNickname(blackPlayer.getNickname());
        game.setWhitePlayerTime(lobby.getTime());
        game.setBlackPlayerTime(lobby.getTime());
        game.setTimeLimit(lobby.getTimeLimit());
        game.setStatus(GameStatus.START);
        game.setLobby(lobby);
        game.setCurrentSide(Side.WHITE);
        game.setMoves(new ArrayList<>());
        game.setFen(board.getFen());
        game.setHalfMoves(board.getHalfMoveCounter());
        game.setFullMoves(board.getMoveCounter());

        final GameDto gameDto = self.saveGameAndMemoGameDto(game);

        putBoardToCache(gameDto.getId(), board);

        socket.convertAndSend(String.format(TOPIC_GAME_ID, game.getId()), gameDto);
    }

    @Override
    // @Cacheable(value = CACHE_GAMES, key = "#gameId")
    public Game getGame(String gameId) {
        return gameRepository.findById(gameId).orElseThrow(() -> new ApiException(404, "Game not found"));
    }

    @Override
    // @Cacheable(value = CACHE_GAMES, key = "#gameId")
    public GameDto getGameDto(String gameId) {
        final Game game = self.getGame(gameId);

        return gameMapper.mapToDto(game);
    }

    @Override
    public void interaction(Authentication authentication, String gameId, GameInteractionDto interaction) {
        final User user = userService.getAuthenticationUser(authentication);
        final Game game = self.getGame(gameId);

        checkAccess(user, game);

        switch (interaction.getInteraction()) {
            case DRAW -> draw(interaction, user, game);
            case GIVE_UP -> giveUp(user, game);
            case REVERT_MOVE -> revertMove(interaction, user, game);
            case CANCEL_GAME -> cancelGame(user, game);
            case REMATCH -> rematch(interaction, user, game);
        }

        final GameDto gameDto = self.saveGameAndMemoGameDto(game);

        socket.convertAndSend(String.format(TOPIC_GAME_ID, game.getId()), switch (interaction.getInteraction()) {
            case REMATCH -> gameDto;
            default -> gameMapper.mapToShort(gameDto);
        });
    }

    @Override
    public void move(String gameId, GameMoveDto gameMoveDto, Authentication authentication) {
        final User user = userService.getAuthenticationUser(authentication);
        final Game game = getGame(gameId);

        checkAccess(user, game);

        if (game.getStatus().equals(GameStatus.OFFER_DRAW) || game.getStatus().equals(GameStatus.OFFER_REVERT_MOVE)
                || game.getStatus().equals(GameStatus.REVERT_MOVE)) {
            game.setStatus(GameStatus.PROGRESS);
        }

        if (!game.getStatus().isInProgress()) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), HttpStatus.BAD_REQUEST.value(),
                    "Game not in progress", gameMapper.mapToDto(game));
        }

        final Board board = getBoardFromCache(gameId);
        final Square fromSquare = Square.valueOf(gameMoveDto.getFromSquare().toUpperCase());
        final Square toSquare = Square.valueOf(gameMoveDto.getToSquare().toUpperCase());
        final Piece piece = board.getPiece(fromSquare);
        final Side currentMoveSide = board.getSideToMove();
        final Side userSide = getSideByNickname(game, user);

        final Move move = gameMoveDto.getPromotion() != null
                ? new Move(fromSquare, toSquare, Piece.fromFenSymbol(gameMoveDto.getPromotion()))
                : new Move(fromSquare, toSquare);

        move.setSan(gameMoveDto.getSan());
        validateMove(game, board, move, userSide);
        board.doMove(move, true);
        putBoardToCache(gameId, board);

        final long currentTime = System.currentTimeMillis();

        updateGameTimers(game, currentMoveSide, currentTime);

        final GameMove gameMove = moveService.create(move, piece, currentMoveSide, gameMoveDto.getUci(), currentTime,
                game.getWhitePlayerTime(), game.getBlackPlayerTime());
        final Side nextMoveSide = currentMoveSide.flip();

        game.getMoves().add(gameMove);
        game.setCurrentSide(nextMoveSide);
        game.setFen(board.getFen());
        game.setFullMoves(board.getMoveCounter());
        game.setHalfMoves(board.getHalfMoveCounter());
        game.setLastMove(gameMove);

        if (currentMoveSide.equals(Side.BLACK) && game.getStatus().equals(GameStatus.START)) {
            game.setStatus(GameStatus.PROGRESS);
        }

        if (board.isDraw() || board.isInsufficientMaterial()) {
            declareDraw(game);
        } else if (board.isMated()) {
            declareCheckmate(game, currentMoveSide);
        } else if (game.getLobby().getTimeLimit().equals(GameTimeLimit.LIMITED)
                && game.getStatus().equals(GameStatus.PROGRESS)) {
            updateGameTimersCache(game, nextMoveSide);
        }

        final GameDto gameDto = self.saveGameAndMemoGameDto(game);

        socket.convertAndSend(String.format(TOPIC_GAME_ID, game.getId()), gameMapper.mapToShort(gameDto));
    }

    @Override
    public void rematch(GameInteractionDto interaction, User user, Game game) {
        if (isRematchOfferConfirmed(interaction, user, game)) {
            final Board board = new Board();
            final Lobby lobby = game.getLobby();

            putBoardToCache(game.getId(), board);

            game.setBlackPlayerTime(lobby.getTime());
            game.setCurrentSide(Side.WHITE);
            game.setFen(board.getFen());
            game.setFullMoves(board.getMoveCounter());
            game.setHalfMoves(board.getHalfMoveCounter());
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
    public GameDto saveGameAndMemoGameDto(Game game) {
        return gameMapper.mapToDto(gameRepository.save(game));
    }

    private void cancelGame(User user, Game game) {
        if (!game.getStatus().equals(GameStatus.START) && !game.getStatus().equals(GameStatus.REVERT_MOVE)) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400,
                    "You cannot cancel a game in progress", gameMapper.mapToDto(game));
        }

        moneyService.takeCommission(user);
        game.setStatus(GameStatus.CANCEL);

        clearGameCaches(game.getId());
    }

    private void checkAccess(User user, Game game) {
        if (!game.getWhitePlayerNickname().equals(user.getNickname())
                && !game.getBlackPlayerNickname().equals(user.getNickname())) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400, "User does not have access",
                    gameMapper.mapToDto(game));
        }
    }

    private void clearGameCaches(String gameId) {
        evictBoardFromCache(gameId);
        evictGameTimersFromCache(gameId);
    }

    private void declareCheckmate(Game game, Side side) {
        game.setStatus(GameStatus.FINISH);
        game.setCurrentSide(null);
        game.setWinnerSide(side);

        incrementScoreForWinner(game, side);
        clearGameCaches(game.getId());
    }

    private void declareDraw(Game game) {
        game.setStatus(GameStatus.DRAW);
        game.setCurrentSide(null);
        game.setWinnerSide(null);

        clearGameCaches(game.getId());
    }

    private void draw(GameInteractionDto interaction, User user, Game game) {
        if (isOfferConfirmed(interaction, user, game, GameStatus.OFFER_DRAW)) {
            game.setStatus(GameStatus.DRAW);

            clearGameCaches(game.getId());
        }
    }

    private void evictBoardFromCache(String gameId) {
        cacheManager.getCache(CACHE_CHESS_BOARD_NAME).evict(gameId);
    }

    private void evictGameTimersFromCache(String gameId) {
        cacheManager.getCache(CACHE_GAME_TIMERS).evict(gameId);
    }

    private Board getBoardFromCache(String gameId) {
        return gson.fromJson(cacheManager.getCache(CACHE_CHESS_BOARD_NAME).get(gameId, String.class), Board.class);
    }

    private GameTimers getGameTimersFromCache(String gameId) {
        return Objects.requireNonNullElse(
                gson.fromJson(cacheManager.getCache(CACHE_GAME_TIMERS).get(gameId, String.class), GameTimers.class),
                new GameTimers(gameId));
    }

    private Side getSideByNickname(Game game, User user) {
        return game.getWhitePlayerNickname().equals(user.getNickname()) ? Side.WHITE : Side.BLACK;
    }

    private void giveUp(User user, Game game) {
        if (!game.getStatus().equals(GameStatus.PROGRESS)) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400, "Game not in progress",
                    gameMapper.mapToDto(game));
        }

        final Side side = getSideByNickname(game, user);
        final Side winnerSide = side.flip();

        game.setStatus(GameStatus.GIVE_UP);
        game.setWinnerSide(winnerSide);

        incrementScoreForWinner(game, winnerSide);
        clearGameCaches(game.getId());
    }

    private void incrementScoreForWinner(Game game, Side winnerSide) {
        if (winnerSide.equals(Side.WHITE)) {
            game.setWhitePlayerScore(game.getWhitePlayerScore() + 1);
        } else {
            game.setBlackPlayerScore(game.getBlackPlayerScore() + 1);
        }
    }

    private boolean isOfferConfirmed(GameInteractionDto interaction, User user, Game game, GameStatus status) {
        game.setRematchOffered(null);

        switch (interaction.getAction()) {
            case OFFER -> {
                if (!game.getStatus().isInProgress()) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400,
                            "Game not in progress", gameMapper.mapToDto(game));
                }

                if (game.getOfferNickname() != null) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400,
                            "Offer has been sent", gameMapper.mapToDto(game));
                }

                game.setOfferNickname(user.getNickname());
                game.setStatus(GameStatus.getStatus(interaction.getAction(), interaction.getInteraction()));
            }
            case CONFIRM -> {
                if (!game.getStatus().equals(status)) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400,
                            "Unable to confirm the offer", gameMapper.mapToDto(game));
                }

                if (game.getOfferNickname().equals(user.getNickname())) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400,
                            "Please wait for your opponent to consider your offer", gameMapper.mapToDto(game));
                }

                game.setOfferNickname(null);
                game.setStatus(GameStatus.PROGRESS);

                return true;
            }
            case CANCEL -> {
                if (game.getOfferNickname() == null) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400, "Can't be canceled",
                            gameMapper.mapToDto(game));
                }

                game.setOfferNickname(null);
                game.setStatus(game.getRematchOffered() ? GameStatus.FINISH : GameStatus.PROGRESS);
            }
        }

        return false;
    }

    private boolean isRematchOfferConfirmed(GameInteractionDto interaction, User user, Game game) {
        switch (interaction.getAction()) {
            case OFFER -> {
                if (game.getOfferNickname() != null) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400,
                            "Offer has been sent", gameMapper.mapToDto(game));
                }

                game.setOfferNickname(user.getNickname());
                game.setRematchOffered(true);
            }
            case CONFIRM -> {
                if (!game.getRematchOffered()) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400,
                            "Unable to confirm the offer", gameMapper.mapToDto(game));
                }

                if (game.getOfferNickname().equals(user.getNickname())) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400,
                            "Please wait for your opponent to consider your offer", gameMapper.mapToDto(game));
                }

                game.setOfferNickname(null);

                return true;
            }
            case CANCEL -> {
                if (game.getOfferNickname() == null) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400, "Can't be canceled",
                            gameMapper.mapToDto(game));
                }

                game.setOfferNickname(null);
                game.setRematchOffered(false);
            }
        }

        return false;
    }

    private void putGameTimersToCache(String gameId, GameTimers gameTimers) {
        cacheManager.getCache(CACHE_GAME_TIMERS).put(gameId, gson.toJson(gameTimers));
    }

    private void putBoardToCache(String gameId, Board board) {
        cacheManager.getCache(CACHE_CHESS_BOARD_NAME).put(gameId, gson.toJson(board));
    }

    private void revertMove(GameInteractionDto interaction, User user, Game game) {
        if (isOfferConfirmed(interaction, user, game, GameStatus.OFFER_REVERT_MOVE)) {
            final List<GameMove> moves = game.getMoves();

            if (moves.isEmpty()) {
                throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400, "Impossible revert move",
                        gameMapper.mapToDto(game));
            }

            final Board board = getBoardFromCache(game.getId());

            board.undoMove();
            putBoardToCache(game.getId(), board);

            moves.remove(moves.size() - 1);

            final GameMove gameMove = moves.get(moves.size() - 1);
            final Side currentSide = board.getSideToMove();

            game.setBlackPlayerTime(gameMove.getBlackPlayerTime());
            game.setCurrentSide(currentSide);
            game.setFen(board.getFen());
            game.setFullMoves(board.getMoveCounter());
            game.setHalfMoves(board.getHalfMoveCounter());
            game.setLastMove(gameMove);
            game.setStatus(GameStatus.REVERT_MOVE);
            game.setWhitePlayerTime(gameMove.getWhitePlayerTime());

            if (moves.size() >= 2) {
                updateGameTimersCache(game, currentSide);
            } else {
                evictGameTimersFromCache(game.getId());
            }
        }
    }

    private void updateGameTimers(Game game, Side side, long currentTime) {
        final List<GameMove> moves = game.getMoves();
        final GameTimeLimit gameTime = game.getLobby().getTimeLimit();

        if (gameTime.equals(GameTimeLimit.LIMITED) && game.getStatus().isInProgress()
                && moves.size() >= 2) {
            final GameMove prevMove = game.getLastMove();
            final long timeSpentOnMove = currentTime - prevMove.getTime();

            if (side.equals(Side.WHITE)) {
                final Long timeLeft = game.getWhitePlayerTime() - timeSpentOnMove + game.getLobby().getTimeIncrement();

                game.setWhitePlayerTime(timeLeft.intValue());
            } else {
                final Long timeLeft = game.getBlackPlayerTime() - timeSpentOnMove + game.getLobby().getTimeIncrement();

                game.setBlackPlayerTime(timeLeft.intValue());
            }
        }
    }

    private void updateGameTimersCache(Game game, Side side) {
        final GameTimers gameTimers = new GameTimers(game.getId());
        final long currentTime = System.currentTimeMillis();

        gameTimers.side = side;

        if (side.equals(Side.WHITE)) {
            final long timeExpiration = currentTime + game.getWhitePlayerTime();

            gameTimers.setExpiration(timeExpiration);
        } else {
            final long timeExpiration = currentTime + game.getBlackPlayerTime();

            gameTimers.setExpiration(timeExpiration);
        }

        putGameTimersToCache(game.getId(), gameTimers);
    }

    private void validateMove(Game game, Board board, Move move, Side side) {
        final boolean hasValidMove = board.legalMoves().stream()
                .anyMatch(validMove -> validMove.getFrom().equals(move.getFrom())
                        && validMove.getTo().equals(move.getTo()) && validMove.getPromotion() == move.getPromotion());

        if (!hasValidMove || !board.getSideToMove().equals(side)) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()), 400, "Is not legal move",
                    gameMapper.mapToDto(game));
        }
    }

}
