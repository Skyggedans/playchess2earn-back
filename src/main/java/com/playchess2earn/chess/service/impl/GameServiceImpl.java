package com.playchess2earn.chess.service.impl;

import com.github.bhlangonijr.chesslib.Board;
import com.github.bhlangonijr.chesslib.Piece;
import com.github.bhlangonijr.chesslib.Side;
import com.github.bhlangonijr.chesslib.Square;
import com.github.bhlangonijr.chesslib.move.Move;
import com.google.gson.Gson;
import com.playchess2earn.chess.dto.GameDto;
import com.playchess2earn.chess.dto.GameInteractionDto;
import com.playchess2earn.chess.dto.GameMoveDto;
import com.playchess2earn.chess.dto.UserDto;
import com.playchess2earn.chess.entity.Game;
import com.playchess2earn.chess.entity.GameMove;
import com.playchess2earn.chess.entity.Lobby;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.GameInteraction;
import com.playchess2earn.chess.enums.GameStatus;
import com.playchess2earn.chess.enums.LobbyGameTime;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.exception.GameException;
import com.playchess2earn.chess.mapper.GameMapper;
import com.playchess2earn.chess.mapper.UserMapper;
import com.playchess2earn.chess.repository.GameRepository;
import com.playchess2earn.chess.service.GameService;
import com.playchess2earn.chess.service.MoneyService;
import com.playchess2earn.chess.service.MoveService;
import com.playchess2earn.chess.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

@Service
public class GameServiceImpl implements GameService {

    private final String TOPIC_GAME_ID = "/topic/game/%s";
    private final String TOPIC_GAME_ERROR_ID = "/topic/game/error/%s";
    private final String CACHE_CHESS_BOARD_NAME = "boards_cache";

    @Autowired
    private SimpMessagingTemplate socket;

    @Autowired
    private GameRepository gameRepository;

    @Autowired
    private GameMapper gameMapper;

    @Autowired
    private MoveService moveService;

    @Autowired
    private UserService userService;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private Gson gson;

    @Autowired
    private MoneyService moneyService;

    @Override
    public List<Game> findAllStartedGame() {
        return gameRepository.findAllByStatusIn(List.of(GameStatus.PROGRESS, GameStatus.OFFER_DRAW, GameStatus.OFFER_REVERT_MOVE));
    }

    @Lazy
    @Autowired
    private GameService self;

    @Cacheable(value = "games_cache", key = "#gameId")
    @Override
    public GameDto getGame(String gameId) {
        Game game = gameRepository.findById(gameId)
                .orElseThrow(() -> new ApiException(404, "Game not found"));
        return gameMapper.mapToDto(game);
    }

    @Override
    public void create(Lobby lobby) {
        UserDto whitePlayer = userMapper.mapToDto(lobby.getWhitePlayer());
        UserDto blackPlayer = userMapper.mapToDto(lobby.getBlackPlayer());
        
        if (whitePlayer == null || blackPlayer == null) {
            throw new ApiException(404, "User not found");
        }
        
        Board board = new Board();
        Game game = new Game();

        game.setCreatedAt(new Date());
        game.setWhitePlayerNickname(whitePlayer.getNickname());
        game.setBlackPlayerNickname(blackPlayer.getNickname());
        game.setTimeWhitePlayer(lobby.getTime());
        game.setTimeBlackPlayer(lobby.getTime());
        game.setTime(lobby.getTime());
        game.setTimeIncrement(lobby.getTimeIncrement());
        game.setGameTime(lobby.getGameTime());
        game.setStatus(GameStatus.START);
        game.setLobby(lobby);
        game.setCurrentSide(Side.WHITE);
        game.setMoves(new ArrayList<>());
        game.setFen(board.getFen());
        game.setHalfMoves(board.getHalfMoveCounter());
        game.setFullMoves(board.getMoveCounter());
        gameRepository.save(game);

        cacheManager.getCache(CACHE_CHESS_BOARD_NAME).put(game.getId(), gson.toJson(board));
        socket.convertAndSend(String.format(TOPIC_GAME_ID, game.getId()), gameMapper.mapToDto(game));
    }

    @CachePut(value = "games_cache", key = "#game.id")
    @Override
    public GameDto update(Game game) {
        return gameMapper.mapToDto(gameRepository.save(game));
    }

    @Override
    public void move(String gameId, GameMoveDto gameMoveDto, Authentication authentication) {
        User user = userService.getAuthenticationUser(authentication);
        Game game = gameMapper.mapToGame(self.getGame(gameId));

        hasAccess(user, game);

        if (game.getStatus() == GameStatus.OFFER_DRAW || game.getStatus() == GameStatus.OFFER_REVERT_MOVE) {
            game.setStatus(GameStatus.PROGRESS);
        }

        if (!game.getStatus().isProgress()) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    HttpStatus.BAD_REQUEST.value(), "Game not in progress", gameMapper.mapToDto(game));
        }

        Board board = getBoard(game);
        Square fromSquare = Square.valueOf(gameMoveDto.getFromSquare().toUpperCase());
        Square toSquare = Square.valueOf(gameMoveDto.getToSquare().toUpperCase());
        Piece piece = board.getPiece(fromSquare);
        Side side = board.getSideToMove();
        Side userSide = getSideByNickname(game, user);
        long currentTime = System.currentTimeMillis();
        List<GameMove> moves = game.getMoves();
        
        Move move = gameMoveDto.getPromotion() != null 
            ? new Move(fromSquare, toSquare, Piece.fromFenSymbol(gameMoveDto.getPromotion())) 
            : new Move(fromSquare, toSquare);
        
        move.setSan(gameMoveDto.getSan());

        timeIsOver(game, currentTime);
        validGame(game, board, move, userSide);

        if (side.equals(Side.BLACK) && game.getStatus().equals(GameStatus.START)) {
            game.setStatus(GameStatus.PROGRESS);
        }
        
        board.doMove(move, true);

        String fen = board.getFen();
        GameMove gameMove = moveService.create(move, piece, side, currentTime);

        gameMove.setUci(gameMoveDto.getUci());

        moves.add(gameMove);
        game.setFen(fen);
        game.setHalfMoves(board.getHalfMoveCounter());
        game.setFullMoves(board.getMoveCounter());
        game.setCurrentSide(side.flip());
        game.setLastMove(gameMove);
        game.setStatus(GameStatus.PROGRESS);
        
        if (board.isDraw()) {
            game.setStatus(GameStatus.DRAW);
            game.setCurrentSide(null);
            game.setWinnerSide(null);
        } else if (board.isMated()) {
            game.setStatus(GameStatus.FINISH);
            game.setCurrentSide(null);
            game.setWinnerSide(side);
            
            if (side == Side.WHITE) {
                game.setWhitePlayerScore(game.getWhitePlayerScore() + 1);
            } else {
                game.setBlackPlayerScore(game.getBlackPlayerScore() + 1);
            }
        }

        GameDto gameDto = self.update(game);
        cacheManager.getCache(CACHE_CHESS_BOARD_NAME).put(game.getId(), gson.toJson(board));

        socket.convertAndSend(String.format(TOPIC_GAME_ID, game.getId()), gameMapper.mapToShort(gameDto));
    }

    @Override
    public void interaction(Authentication authentication, String gameId, GameInteractionDto interaction) {
        User user = userService.getAuthenticationUser(authentication);
        Game game = gameMapper.mapToGame(self.getGame(gameId));

        hasAccess(user, game);

        switch (interaction.getInteraction()) {
            case DRAW -> draw(interaction, user, game);
            case GIVE_UP -> giveUp(user, game);
            case REVERT_MOVE -> revertMove(interaction, user, game);
            case CANCEL_GAME -> cancelGame(user, game);
            case REMATCH -> rematch(interaction, user, game);
        }

        GameDto gameDto = self.update(game);

        socket.convertAndSend(String.format(TOPIC_GAME_ID, game.getId()), switch (interaction.getInteraction()) {
            case REMATCH -> gameDto;
            default -> gameMapper.mapToShort(gameDto);
        });
    }

    @Override
    public void timeIsOver(Game game, long currentTime) {
        Side side = game.getCurrentSide();
        List<GameMove> moves = game.getMoves();
        if (game.getStatus().isProgress() && moves.size() >= 2 && game.getGameTime().equals(LobbyGameTime.LIMITED)) {
            GameMove lastMove = moves.get(moves.size() - 1);
            int difference = (int) ((currentTime - lastMove.getTime()) / 1000);

            if (side.equals(Side.WHITE)) {
                int time = (game.getTimeWhitePlayer() - difference) + game.getTimeIncrement();
                game.setTimeWhitePlayer(time);
            }

            if (side.equals(Side.BLACK)) {
                int time = (game.getTimeBlackPlayer() - difference) + game.getTimeIncrement();
                game.setTimeBlackPlayer(time);
            }

            if (game.getTimeWhitePlayer() <= 0 || game.getTimeBlackPlayer() <= 0) {
                Side winnerSide = side.flip();

                game.setWinnerSide(winnerSide);
                game.setStatus(GameStatus.TIMEOUT);

                if (winnerSide == Side.WHITE) {
                    game.setWhitePlayerScore(game.getWhitePlayerScore() + 1);
                } else {
                    game.setBlackPlayerScore(game.getBlackPlayerScore() + 1);
                }
    
                GameDto gameDto = self.update(game);
                socket.convertAndSend(String.format(TOPIC_GAME_ID, game.getId()), gameMapper.mapToShort(gameDto));
            }
        }
    }

    private void validGame(Game game, Board board, Move move, Side userSide) {
        final boolean hasValidMove = board.legalMoves().stream().anyMatch(validMove -> 
            validMove.getFrom().equals(move.getFrom()) && 
            validMove.getTo().equals(move.getTo()) && 
            validMove.getPromotion() == move.getPromotion()
        );

        if (!hasValidMove || !board.getSideToMove().equals(userSide)) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    400, "Is not legal move", gameMapper.mapToDto(game));
        }
    }

    private void hasAccess(User user, Game game) {
        if (!game.getWhitePlayerNickname().equals(user.getNickname())
                && !game.getBlackPlayerNickname().equals(user.getNickname())) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    400, "User does not have access", gameMapper.mapToDto(game));
        }
    }

    private Board getBoard(Game game) {
        return gson.fromJson(cacheManager.getCache(CACHE_CHESS_BOARD_NAME).get(game.getId(), String.class), Board.class);
    }

    private Side getSideByNickname(Game game, User user) {
        return game.getWhitePlayerNickname().equals(user.getNickname()) ? Side.WHITE : Side.BLACK;
    }

    private boolean isOfferConfirmed(GameInteractionDto interaction, User user, Game game, GameStatus status) {
        switch (interaction.getAction()) {
            case OFFER -> {
                if (!(game.getStatus().isProgress() || interaction.getInteraction().equals(GameInteraction.REMATCH))) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            400, "Game not in progress", gameMapper.mapToDto(game));
                }
                if (game.getOfferNickname() != null) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            400, "Offer has been sent", gameMapper.mapToDto(game));
                }
                game.setOfferNickname(user.getNickname());
                game.setStatus(GameStatus.getStatus(interaction.getAction(), interaction.getInteraction()));
            }
            case CONFIRM -> {
                if (!game.getStatus().equals(status)) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            400, "Unable to confirm the offer", gameMapper.mapToDto(game));
                }

                if (game.getOfferNickname().equals(user.getNickname())) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            400, "Please wait for your opponent to consider your offer", gameMapper.mapToDto(game));
                }
                game.setOfferNickname(null);
                game.setStatus(GameStatus.PROGRESS);
                return true;
            }
            case CANCEL -> {
                if (game.getOfferNickname() == null) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            400, "Can't be canceled", gameMapper.mapToDto(game));
                }
                
                game.setStatus(game.getRematchOffered() ? GameStatus.FINISH : GameStatus.PROGRESS);
                game.setOfferNickname(null);
            }
        }
        return false;
    }

    private boolean isRematchOfferConfirmed(GameInteractionDto interaction, User user, Game game) {
        switch (interaction.getAction()) {
            case OFFER -> {
                if (game.getOfferNickname() != null) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                            400, "Offer has been sent", gameMapper.mapToDto(game));
                }
                game.setOfferNickname(user.getNickname());
                game.setRematchOffered(true);
            }
            case CONFIRM -> {
                if (!game.getRematchOffered()) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    400, "Unable to confirm the offer", gameMapper.mapToDto(game));
                }
                
                if (game.getOfferNickname().equals(user.getNickname())) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    400, "Please wait for your opponent to consider your offer", gameMapper.mapToDto(game));
                }
                game.setOfferNickname(null);
                return true;
            }
            case CANCEL -> {
                if (game.getOfferNickname() == null) {
                    throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    400, "Can't be canceled", gameMapper.mapToDto(game));
                }
                
                game.setOfferNickname(null);
                game.setRematchOffered(false);
            }
        }
        
        return false;
    }

    private void draw(GameInteractionDto interaction, User user, Game game) {
        if (isOfferConfirmed(interaction, user, game, GameStatus.OFFER_DRAW)) {
            game.setStatus(GameStatus.DRAW);
        }
    }

    private void giveUp(User user, Game game) {
        if (!game.getStatus().equals(GameStatus.PROGRESS)) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    400, "Game not in progress", gameMapper.mapToDto(game));
        }

        Side side = getSideByNickname(game, user);
        Side winnerSide = side.flip();

        game.setStatus(GameStatus.GIVE_UP);
        game.setWinnerSide(winnerSide);

        if (winnerSide == Side.WHITE) {
            game.setWhitePlayerScore(game.getWhitePlayerScore() + 1);
        } else {
            game.setBlackPlayerScore(game.getBlackPlayerScore() + 1);
        }
    }

    private void revertMove(GameInteractionDto interaction, User user, Game game) {
        if (isOfferConfirmed(interaction, user, game, GameStatus.OFFER_REVERT_MOVE)) {
            if (game.getMoves().isEmpty()) {
                throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                        400, "Impossible revert move", gameMapper.mapToDto(game));
            }
            
            Board board = getBoard(game);
            board.undoMove();

            game.getMoves().remove(game.getMoves().size() - 1);
            
            GameMove gameMove = game.getMoves().get(game.getMoves().size() - 1);
            game.setFen(board.getFen());
            game.setHalfMoves(board.getHalfMoveCounter());
            game.setFullMoves(board.getMoveCounter());
            game.setCurrentSide(board.getSideToMove());
            game.setLastMove(gameMove);
            game.setStatus(GameStatus.REVERT_MOVE);

            cacheManager.getCache(CACHE_CHESS_BOARD_NAME).put(game.getId(), gson.toJson(board));
        }
    }

    private void cancelGame(User user, Game game) {
        if (!game.getStatus().equals(GameStatus.START) && !game.getStatus().equals(GameStatus.REVERT_MOVE)) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    400, "You cannot cancel a game in progress", gameMapper.mapToDto(game));
        }

        moneyService.takeCommission(user);
        game.setStatus(GameStatus.CANCEL);
    }

    @Override
    public void rematch(GameInteractionDto interaction, User user, Game game) {
        if (isRematchOfferConfirmed(interaction, user, game)) {
            Board board = new Board();
            Lobby lobby = game.getLobby();
            
            game.setTimeWhitePlayer(lobby.getTime());
            game.setTimeBlackPlayer(lobby.getTime());
            game.setStatus(GameStatus.START);
            game.setCurrentSide(Side.WHITE);
            game.setMoves(new ArrayList<>());
            game.setFen(board.getFen());
            game.setHalfMoves(board.getHalfMoveCounter());
            game.setFullMoves(board.getMoveCounter());
            game.setTimesPlayed(game.getTimesPlayed() + 1);
            game.setLastMove(null);
            game.setWinnerSide(null);
            gameRepository.save(game);

            cacheManager.getCache(CACHE_CHESS_BOARD_NAME).put(game.getId(), gson.toJson(board));
        }
    }
}
