package com.playchess2earn.chess.service.impl;

import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyDto;
import com.playchess2earn.chess.dto.LobbyPriorityDto;
import com.playchess2earn.chess.dto.LobbyUpdateDto;
import com.playchess2earn.chess.entity.Lobby;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.mapper.LobbyMapper;
import com.playchess2earn.chess.repository.LobbyRepository;
import com.playchess2earn.chess.service.LobbyService;
import com.playchess2earn.chess.service.MoneyService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.user.SimpUser;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class LobbyServiceImpl implements LobbyService {

    private final String TOPIC_GAME = "/topic/game";
    private final String TOPIC_GAME_ID = "/topic/game/%s";

    @Autowired
    private LobbyRepository lobbyRepository;

    @Autowired
    private LobbyMapper lobbyMapper;

    @Autowired
    private MoneyService moneyService;

    @Autowired
    private SimpMessagingTemplate socket;

    @Autowired
    private SimpUserRegistry registry;

    public List<LobbyDto> getLobbies(LobbyStatus status) {
        List<Lobby> lobbies = lobbyRepository.findAllByStatusOrderByPriorityDesc(status);
        List<LobbyDto> lobbiesDto = new ArrayList<>();
        for (Lobby lobby : lobbies) {
            LobbyDto lobbyDto = checkOnlinePlayers(lobby);
            lobbiesDto.add(lobbyDto);
        }
        return lobbiesDto;
    }

    public LobbyDto getLobby(Long id) {
        Lobby lobby = lobbyRepository.findById(id)
                .orElseThrow(() -> new ApiException(404, "Lobby not found"));
        return checkOnlinePlayers(lobby);
    }

    @Override
    public LobbyDto create(User user, LobbyCreateDto createDto) {
        Lobby lobby = lobbyMapper.mapToEntity(createDto);

        chooseSide(user, lobby);
        lobby.setStatus(LobbyStatus.WAIT);
        lobby.setCreator(user.getEmail());
        lobby.setPriority(0L);

        moneyService.reserve(user, lobby.getBet());
        lobbyRepository.save(lobby);
        socket.convertAndSend(TOPIC_GAME, lobbyMapper.mapToDto(lobby));
        return lobbyMapper.mapToDto(lobby);
    }

    @Override
    public LobbyDto update(User user, LobbyUpdateDto updateDto) {
        Lobby lobby = lobbyRepository.findById(updateDto.getId())
                .orElseThrow(() -> new ApiException(404, "Lobby not found"));

        if (lobby.getStatus().equals(LobbyStatus.ACCEPTED)) {
            throw new ApiException(400, "Lobby is accepted");
        }

        moneyService.reserve(user, lobby.getBet());
        lobby.setStatus(updateDto.getStatus());
        chooseFreeSide(user, lobby);
        lobbyRepository.save(lobby);

        socket.convertAndSend(TOPIC_GAME, lobbyMapper.mapToDto(lobby));
        socket.convertAndSend(String.format(TOPIC_GAME_ID, lobby.getId()), lobbyMapper.mapToDto(lobby));

        return lobbyMapper.mapToDto(lobby);
    }

    @Override
    public LobbyDto updatePriority(User user, LobbyPriorityDto priorityDto) {
        Lobby lobby = lobbyRepository.findById(priorityDto.getId())
                .orElseThrow(() -> new ApiException(404, "Lobby not found"));

        if (lobby.getStatus().equals(LobbyStatus.ACCEPTED)) {
            throw new ApiException(400, "Lobby is accepted");
        }

        if (!moneyService.hasMoneyOnBalance(user, priorityDto.getCommission())) {
            throw new ApiException(400, "Not enough money");
        }

        moneyService.reserve(user, priorityDto.getCommission());
        lobby.setPriority(lobby.getPriority() + priorityDto.getPriority());
        lobbyRepository.save(lobby);

        socket.convertAndSend(TOPIC_GAME, lobbyMapper.mapToDto(lobby));

        return lobbyMapper.mapToDto(lobby);
    }

    @Override
    public void cancel(User user) {
        Lobby lobby = lobbyRepository.findByCreatorAndStatus(user.getEmail(), LobbyStatus.WAIT)
                .orElseThrow(() -> new ApiException(400, "Lobby is accepted"));
        lobby.setStatus(LobbyStatus.CANCELED);
        lobbyRepository.save(lobby);
        socket.convertAndSend(TOPIC_GAME, lobbyMapper.mapToDto(lobby));
    }

    private void chooseSide(User user, Lobby lobby) {
        switch (lobby.getColor()) {
            case BLACK -> lobby.setBlackPlayer(user.getEmail());
            case WHITE -> lobby.setWhitePlayer(user.getEmail());
            default -> {
                if (Math.random() > 0.5) {
                    lobby.setBlackPlayer(user.getEmail());
                } else {
                    lobby.setWhitePlayer(user.getEmail());
                }
            }
        }
    }

    private void chooseFreeSide(User user, Lobby lobby) {
        if (lobby.getBlackPlayer() == null) {
            lobby.setBlackPlayer(user.getEmail());
        } else {
            lobby.setWhitePlayer(user.getEmail());
        }
    }

    private LobbyDto checkOnlinePlayers(Lobby lobby) {
        LobbyDto lobbyDto = lobbyMapper.mapToDto(lobby);

        SimpUser whiteUser = null;
        SimpUser blackUser = null;

        if (lobby.getWhitePlayer() != null) {
            whiteUser = registry.getUser(lobby.getWhitePlayer());
        }
        if (lobby.getBlackPlayer() != null) {
            blackUser = registry.getUser(lobby.getBlackPlayer());
        }

        lobbyDto.setWhitePlayerOnline(whiteUser != null);
        lobbyDto.setBlackPlayerOnline(blackUser != null);
        return lobbyDto;
    }

}
