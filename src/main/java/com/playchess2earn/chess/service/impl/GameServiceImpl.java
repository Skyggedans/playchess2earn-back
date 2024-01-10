package com.playchess2earn.chess.service.impl;

import com.github.bhlangonijr.chesslib.Board;
import com.github.bhlangonijr.chesslib.Side;
import com.github.bhlangonijr.chesslib.Square;
import com.github.bhlangonijr.chesslib.move.Move;
import com.google.gson.Gson;
import com.playchess2earn.chess.dto.GameDto;
import com.playchess2earn.chess.dto.GameMoveDto;
import com.playchess2earn.chess.dto.UserDto;
import com.playchess2earn.chess.entity.Game;
import com.playchess2earn.chess.entity.GameMove;
import com.playchess2earn.chess.entity.Lobby;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.LobbyGameTime;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.exception.GameException;
import com.playchess2earn.chess.mapper.GameMapper;
import com.playchess2earn.chess.mapper.UserMapper;
import com.playchess2earn.chess.repository.GameRepository;
import com.playchess2earn.chess.service.GameService;
import com.playchess2earn.chess.service.MoveService;
import com.playchess2earn.chess.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class GameServiceImpl implements GameService {

    private final String TOPIC_GAME_ID = "/topic/game/%s";
    private final String TOPIC_GAME_MOVE_ID = "/topic/game/move/%s";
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

    @Override
    public List<Game> findAllStartedGame() {
        return gameRepository.findAllByStartTrueAndFinishFalse();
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
        Game game = new Game();
        game.setWhitePlayerNickname(whitePlayer.getNickname());
        game.setBlackPlayerNickname(blackPlayer.getNickname());
        game.setTimeWhitePlayer(lobby.getTime());
        game.setTimeBlackPlayer(lobby.getTime());
        game.setTime(lobby.getTime());
        game.setTimeIncrement(lobby.getTimeIncrement());
        game.setGameTime(lobby.getGameTime());
        game.setLobby(lobby);
        game.setCurrentSide(Side.WHITE);
        game.setMoves(new ArrayList<>());
        gameRepository.save(game);

        Board board = new Board();
        cacheManager.getCache(CACHE_CHESS_BOARD_NAME).put(game.getId(), gson.toJson(board));
        socket.convertAndSend(String.format(TOPIC_GAME_ID, game.getId()), gameMapper.mapToDto(game));
    }

    @CachePut(value = "games_cache", key = "#gameId")
    @Override
    public GameDto move(String gameId, GameMoveDto gameMoveDto, Authentication authentication) {
        User user = userService.getAuthenticationUser(authentication);
        Game game = gameMapper.mapToGame(self.getGame(gameId));

        Board board = gson.fromJson(cacheManager.getCache(CACHE_CHESS_BOARD_NAME).get(game.getId(), String.class), Board.class);
        Square fromSquare = Square.valueOf(gameMoveDto.getFromSquare().toUpperCase());
        Square toSquare = Square.valueOf(gameMoveDto.getToSquare().toUpperCase());
        Side side = board.getSideToMove();
        long currentTime = System.currentTimeMillis();
        List<GameMove> moves = game.getMoves();
        Move move = new Move(fromSquare, toSquare);

        timeIsOver(game, currentTime);
        validGame(user, game, board, move);

        if (side.equals(Side.BLACK) && !game.isStart()) {
            game.setStart(true);
        }

        board.doMove(move, true);

        GameMove gameMove = moveService.create(move, side, currentTime);
        moves.add(gameMove);

        game.setCurrentSide(side.flip());
        gameRepository.save(game);
        cacheManager.getCache(CACHE_CHESS_BOARD_NAME).put(game.getId(), gson.toJson(board));

        socket.convertAndSend(String.format(TOPIC_GAME_MOVE_ID, game.getId()), gameMove);
        socket.convertAndSend(String.format(TOPIC_GAME_ID, game.getId()), gameMapper.mapToDto(game));

        return gameMapper.mapToDto(game);
    }

    @Override
    public void timeIsOver(Game game, long currentTime) {
        Side side = game.getCurrentSide();
        List<GameMove> moves = game.getMoves();
        if (game.isStart() && !moves.isEmpty() && game.getGameTime().equals(LobbyGameTime.LIMITED)) {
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
                game.setWinnerSide(side.flip());
                game.setFinish(true);
                gameRepository.save(game);
                socket.convertAndSend(String.format(TOPIC_GAME_ID, game.getId()), game);
            }
        }
    }

    private void validGame(User user, Game game, Board board, Move move) {
        if (game.isFinish()) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    400, "Game is finish", gameMapper.mapToDto(game));
        }

        if (!game.getWhitePlayerNickname().equals(user.getNickname())
                && !game.getBlackPlayerNickname().equals(user.getNickname())) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    400, "User does not have access", gameMapper.mapToDto(game));
        }

        if (!board.legalMoves().contains(move)) {
            throw new GameException(String.format(TOPIC_GAME_ERROR_ID, game.getId()),
                    400, "Is not legal move", gameMapper.mapToDto(game));
        }
    }

}
