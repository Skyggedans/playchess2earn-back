package com.playchess2earn.chess.service.impl;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.playchess2earn.chess.dto.LobbyCommissionDto;
import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyFilterDto;
import com.playchess2earn.chess.dto.LobbyGameDto;
import com.playchess2earn.chess.dto.LobbyResponseDto;
import com.playchess2earn.chess.entity.LobbyGame;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.GameLobbyStatus;
import com.playchess2earn.chess.enums.GameType;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.mapper.LobbyMapper;
import com.playchess2earn.chess.repository.LobbyRepository;
import com.playchess2earn.chess.service.GameService;
import com.playchess2earn.chess.service.LobbyService;
import com.playchess2earn.chess.service.MoneyService;
import com.playchess2earn.chess.service.NotificationService;

@Service
public class LobbyServiceImpl implements LobbyService {

    private static final String TOPIC_LOBBY = "/topic/lobby";
    private static final String TOPIC_LOBBY_FILTER_ID = "/topic/lobby/filter/%s";
    private static final String TOPIC_LOBBY_CHALLENGE_TO = "/topic/lobby/challenge/%s";
    private static final String CACHE_FILTER_NAME = "filters";

    @Autowired
    private LobbyRepository lobbyRepository;

    @Autowired
    private LobbyMapper lobbyMapper;

    @Autowired
    private MoneyService moneyService;

    @Autowired
    private SimpMessagingTemplate socket;

    @Autowired
    private GameService gameService;

    @Lazy
    @Autowired
    private NotificationService notificationService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private RedisTemplate<String, Object> redisTemplate;

    @Override
    public LobbyResponseDto getGames(User user, Pageable pageable, LobbyFilterDto filterDto) {
        if (Objects.equals(filterDto.getOwner(), "@me")) {
            filterDto.setOwner(user.getNickname());
        }

        String topicFilterName = null;
        var match = false;
        var filters = redisTemplate.opsForHash().entries(CACHE_FILTER_NAME).entrySet();

        for (var existFilters : filters) {
            var existFilter = objectMapper.convertValue(existFilters.getValue(), LobbyFilterDto.class);
            var resultFilter = createCommonFieldsFilter(existFilter, filterDto);

            topicFilterName = String.format(TOPIC_LOBBY_FILTER_ID, existFilters.getKey());

            if (filterDto.equals(resultFilter)) {
                match = true;
                break;
            }
        }

        if (!match) {
            var filterId = UUID.randomUUID();

            topicFilterName = String.format(TOPIC_LOBBY_FILTER_ID, filterId);
            redisTemplate.opsForHash().put(CACHE_FILTER_NAME, filterId.toString(), filterDto);
            redisTemplate.expire(CACHE_FILTER_NAME, Duration.ofMinutes(10));
        }

        var pageDto = lobbyRepository.filter(pageable, filterDto)
                .map(lobby -> {
                    var lobbyDto = lobbyMapper.checkOnlinePlayers(lobby);
                    var lobbyFilterDto = lobbyMapper.mapToFilter(lobbyDto);

                    lobbyDto.setPosition(lobbyRepository.findFilterPosition(lobbyFilterDto));

                    return lobbyDto;
                });

        return LobbyResponseDto.builder()
                .topicFilterName(topicFilterName)
                .page(pageDto)
                .build();
    }

    @Override
    public LobbyGameDto getGame(String id) {
        var lobby = lobbyRepository.findById(id)
                .orElseThrow(() -> new ApiException(404, "Lobby game not found"));

        return lobbyMapper.checkOnlinePlayers(lobby);
    }

    @Override
    public LobbyGameDto createGame(User user, LobbyCreateDto createDto) {
        var lobby = lobbyMapper.mapToEntity(createDto);

        chooseSide(user, lobby);
        lobby.setStatus(GameLobbyStatus.WAIT);
        lobby.setCreator(user);
        lobby.setCreatorNickname(user.getNickname());
        lobby.setCommission(new BigDecimal(0));

        if (lobby.getType().equals(GameType.CHALLENGE)) {
            if (lobbyRepository.existsByCreatorNicknameAndNicknameToChallengeAndStatus(lobby.getCreatorNickname(),
                    lobby.getNicknameToChallenge(), GameLobbyStatus.WAIT)) {
                throw new ApiException(400, "Challenge is already");
            }
        }

        moneyService.reserve(user, lobby.getId(), lobby.getBet());
        lobbyRepository.save(lobby);

        var lobbyDto = lobbyMapper.mapToDto(lobby);

        lobbyDto.setPosition(lobbyRepository.findPosition(lobby.getId(), GameLobbyStatus.WAIT.name()));

        if (lobby.getType().equals(GameType.CHALLENGE)) {
            socket.convertAndSend(String.format(TOPIC_LOBBY_CHALLENGE_TO, lobby.getNicknameToChallenge()), lobbyDto);

            return lobbyDto;
        }

        findPositionByFilter(lobbyDto);
        socket.convertAndSend(TOPIC_LOBBY, lobbyDto);

        return lobbyDto;
    }

    @Override
    public LobbyGameDto acceptGame(User user, String id) {
        var lobby = lobbyRepository.findById(id)
                .orElseThrow(() -> new ApiException(404, "Lobby not found"));

        if (!lobby.getStatus().equals(GameLobbyStatus.WAIT)) {
            throw new ApiException(400, "Lobby is accepted");
        }

        if (lobby.getCreatorNickname().equals(user.getNickname())) {
            throw new ApiException(400, "Unable to accept game");
        }

        moneyService.reserve(user, lobby.getId(), lobby.getBet());

        chooseFreeSide(user, lobby);
        lobby.setStatus(GameLobbyStatus.ACCEPTED);
        lobby.setAcceptedNickname(user.getNickname());
        lobbyRepository.save(lobby);

        notificationService.sendGameAccepted(user, lobby);
        gameService.createGame(lobby);

        var lobbyDto = lobbyMapper.mapToDto(lobby);

        socket.convertAndSend(TOPIC_LOBBY, lobbyDto);

        return lobbyDto;
    }

    @Override
    public LobbyGameDto setCommission(User user, LobbyCommissionDto priorityDto) {
        var lobby = lobbyRepository.findById(priorityDto.getId())
                .orElseThrow(() -> new ApiException(404, "Lobby not found"));

        if (!lobby.getStatus().equals(GameLobbyStatus.WAIT)) {
            throw new ApiException(400, "Lobby not found in the waiting list");
        }

        if (!moneyService.hasMoneyOnBalance(user, priorityDto.getCommission())) {
            throw new ApiException(400, "Not enough money");
        }

        moneyService.reserve(user, lobby.getId(), priorityDto.getCommission());
        lobby.setCommission(lobby.getCommission().add(priorityDto.getCommission()));
        lobbyRepository.save(lobby);

        var lobbyDto = lobbyMapper.mapToDto(lobby);

        lobbyDto.setPosition(lobbyRepository.findPosition(lobby.getId(), GameLobbyStatus.WAIT.name()));
        findPositionByFilter(lobbyDto);

        socket.convertAndSend(TOPIC_LOBBY, lobbyDto);

        return lobbyDto;
    }

    @Override
    public void cancelGame(User user, String id) {
        var lobby = lobbyRepository.findById(id)
                .orElseThrow(() -> new ApiException(404, "Lobby not found"));

        if (!lobby.getStatus().equals(GameLobbyStatus.WAIT)) {
            throw new ApiException(400, "Lobby is accepted");
        }

        if (!(lobby.getCreatorNickname().equals(user.getNickname())
                || lobby.getNicknameToChallenge().equals(user.getNickname()))) {
            throw new ApiException(400, "Lobby cannot be canceled");
        }

        moneyService.cancelReserve(id);

        lobby.setStatus(GameLobbyStatus.CANCELED);
        lobbyRepository.save(lobby);

        socket.convertAndSend(TOPIC_LOBBY, lobbyMapper.mapToDto(lobby));
    }

    @Override
    public void cancelAllChallenges(User user) {
        var lobbyGames = lobbyRepository.findByCreatorNicknameAndTypeAndStatus(user.getNickname(),
                GameType.CHALLENGE, GameLobbyStatus.WAIT);

        lobbyGames.forEach(lobby -> {
            if (!(lobby.getCreatorNickname().equals(user.getNickname())
                    || lobby.getNicknameToChallenge().equals(user.getNickname()))) {
                throw new ApiException(400, "Lobby cannot be canceled");
            }

            moneyService.cancelReserve(lobby.getId());

            lobby.setStatus(GameLobbyStatus.CANCELED);
            lobbyRepository.save(lobby);

            socket.convertAndSend(TOPIC_LOBBY, lobbyMapper.mapToDto(lobby));
        });
    }

    private void chooseSide(User user, LobbyGame lobby) {
        switch (lobby.getSide()) {
            case BLACK -> lobby.setBlackPlayer(user);
            case WHITE -> lobby.setWhitePlayer(user);
            default -> {
                if (Math.random() > 0.5) {
                    lobby.setBlackPlayer(user);
                } else {
                    lobby.setWhitePlayer(user);
                }
            }
        }
    }

    private void chooseFreeSide(User user, LobbyGame lobby) {
        if (lobby.getBlackPlayer() == null) {
            lobby.setBlackPlayer(user);
        } else {
            lobby.setWhitePlayer(user);
        }
    }

    private void findPositionByFilter(LobbyGameDto lobbyDto) {
        var lobbyFilterDto = lobbyMapper.mapToFilter(lobbyDto);

        redisTemplate.opsForHash().entries(CACHE_FILTER_NAME).forEach((filterId, dto) -> {
            var filterDto = objectMapper.convertValue(dto, LobbyFilterDto.class);
            var resultFilter = createCommonFieldsFilter(filterDto, lobbyFilterDto);

            if (filterDto.equals(resultFilter)) {
                resultFilter.setId(lobbyDto.getId());
                lobbyDto.setPosition(lobbyRepository.findFilterPosition(resultFilter));

                socket.convertAndSend(String.format(TOPIC_LOBBY_FILTER_ID, filterId), lobbyDto);
            }
        });
    }

    private LobbyFilterDto createCommonFieldsFilter(LobbyFilterDto firstFilter, LobbyFilterDto secondFilter) {
        try {
            var firstFilterJson = objectMapper.writeValueAsString(firstFilter);
            var secondFilterJson = objectMapper.writeValueAsString(secondFilter);
            var firstFilterNode = objectMapper.readTree(firstFilterJson);
            var secondFilterJsonNode = objectMapper.readTree(secondFilterJson);
            var resultNode = objectMapper.createObjectNode();

            firstFilterNode.fieldNames().forEachRemaining(fieldName -> {
                var childNode1 = firstFilterNode.get(fieldName);
                var childNode2 = secondFilterJsonNode.get(fieldName);

                if (childNode1 != null && childNode2 != null && !childNode1.isNull() && !childNode2.isNull()) {
                    if (childNode1.equals(childNode2)) {
                        resultNode.set(fieldName, childNode1);
                    }
                }
            });

            return objectMapper.treeToValue(resultNode, LobbyFilterDto.class);
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

}
