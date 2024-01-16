package com.playchess2earn.chess.service.impl;

import com.playchess2earn.chess.dto.LobbyCommissionDto;
import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyDto;
import com.playchess2earn.chess.entity.Lobby;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.enums.LobbyType;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.mapper.LobbyMapper;
import com.playchess2earn.chess.repository.LobbyRepository;
import com.playchess2earn.chess.service.GameService;
import com.playchess2earn.chess.service.LobbyService;
import com.playchess2earn.chess.service.MoneyService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

@Service
public class LobbyServiceImpl implements LobbyService {

    private final String TOPIC_LOBBY = "/topic/lobby";
    private final String TOPIC_LOBBY_CHALLENGE_TO = "/topic/lobby/challenge/%s";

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

    @Autowired
    private GameService gameService;

    @Override
    public Page<LobbyDto> getLobbies(User user, Pageable pageable, LobbyStatus status, String owner) {
        if (Objects.equals(owner, "@me")) {
            return lobbyRepository
                    .findAllByCreatorNicknameAndStatusOrderByCommissionDesc(pageable, user.getNickname(), status)
                    .map(lobby -> {
                        LobbyDto lobbyDto = lobbyMapper.checkOnlinePlayers(lobby);
                        lobbyDto.setPosition(lobbyRepository.findPosition(lobbyDto.getId(), LobbyStatus.WAIT.name()));
                        return lobbyDto;
                    });
        }

        return lobbyRepository.findAllByStatusOrderByCommissionDesc(pageable, status)
                .map(lobby -> {
                    LobbyDto lobbyDto = lobbyMapper.checkOnlinePlayers(lobby);
                    lobbyDto.setPosition(lobbyRepository.findPosition(lobbyDto.getId(), LobbyStatus.WAIT.name()));
                    return lobbyDto;
                });
    }

    @Override
    public LobbyDto getLobby(String id) {
        Lobby lobby = lobbyRepository.findById(id)
                .orElseThrow(() -> new ApiException(404, "Lobby not found"));
        return lobbyMapper.checkOnlinePlayers(lobby);
    }

    @Override
    public LobbyDto create(User user, LobbyCreateDto createDto) {
        Lobby lobby = lobbyMapper.mapToEntity(createDto);

        chooseSide(user, lobby);
        lobby.setStatus(LobbyStatus.WAIT);
        lobby.setCreatorNickname(user.getNickname());
        lobby.setCommission(new BigDecimal(0));

        if (lobby.getType().equals(LobbyType.CHALLENGE)) {
            if (lobbyRepository.existsByCreatorNicknameAndNicknameToChallengeAndStatus(lobby.getCreatorNickname(),
                    lobby.getNicknameToChallenge(), LobbyStatus.WAIT)) {
                throw new ApiException(400, "Challenge is already");
            }
        }

        moneyService.reserve(user, lobby.getId(), lobby.getBet());
        lobbyRepository.save(lobby);
        LobbyDto lobbyDto = lobbyMapper.mapToDto(lobby);
        lobbyDto.setPosition(lobbyRepository.findPosition(lobby.getId() ,LobbyStatus.WAIT.name()));

        if (lobby.getType().equals(LobbyType.CHALLENGE)) {
            socket.convertAndSend(String.format(TOPIC_LOBBY_CHALLENGE_TO, lobby.getNicknameToChallenge()), lobbyDto);
            return lobbyDto;
        }

        socket.convertAndSend(TOPIC_LOBBY, lobbyDto);
        return lobbyDto;
    }

    @Override
    public LobbyDto acceptLobby(User user, String id) {
        Lobby lobby = lobbyRepository.findById(id)
                .orElseThrow(() -> new ApiException(404, "Lobby not found"));

        if (!lobby.getStatus().equals(LobbyStatus.WAIT)) {
            throw new ApiException(400, "Lobby is accepted");
        }

        if (lobby.getCreatorNickname().equals(user.getNickname())) {
            throw new ApiException(400, "Unable to accept game");
        }

        moneyService.reserve(user, lobby.getId(), lobby.getBet());
        lobby.setStatus(LobbyStatus.ACCEPTED);
        chooseFreeSide(user, lobby);
        lobby.setAcceptedNickname(user.getNickname());

        gameService.create(lobby);
        lobbyRepository.save(lobby);

        LobbyDto lobbyDto = lobbyMapper.mapToDto(lobby);

        socket.convertAndSend(TOPIC_LOBBY, lobbyDto);

        return lobbyDto;
    }

    @Override
    public LobbyDto setCommission(User user, LobbyCommissionDto priorityDto) {
        Lobby lobby = lobbyRepository.findById(priorityDto.getId())
                .orElseThrow(() -> new ApiException(404, "Lobby not found"));

        if (!lobby.getStatus().equals(LobbyStatus.WAIT)) {
            throw new ApiException(400, "Lobby not found in the waiting list");
        }

        if (!moneyService.hasMoneyOnBalance(user, priorityDto.getCommission())) {
            throw new ApiException(400, "Not enough money");
        }

        moneyService.reserve(user, lobby.getId(), priorityDto.getCommission());
        lobby.setCommission(lobby.getCommission().add(priorityDto.getCommission()));
        lobbyRepository.save(lobby);

        LobbyDto lobbyDto = lobbyMapper.mapToDto(lobby);
        lobbyDto.setPosition(lobbyRepository.findPosition(lobby.getId() ,LobbyStatus.WAIT.name()));

        socket.convertAndSend(TOPIC_LOBBY, lobbyDto);

        return lobbyDto;
    }

    @Override
    public void cancel(User user, String id) {
        Lobby lobby = lobbyRepository.findById(id)
                .orElseThrow(() -> new ApiException(404, "Lobby not found"));

        if (!lobby.getStatus().equals(LobbyStatus.WAIT)) {
            throw new ApiException(400, "Lobby is accepted");
        }

        if (!(lobby.getCreatorNickname().equals(user.getNickname())
                || lobby.getNicknameToChallenge().equals(user.getNickname()))) {
            throw new ApiException(400, "Lobby cannot be canceled");
        }

        moneyService.cancelReserve(id);

        lobby.setStatus(LobbyStatus.CANCELED);
        lobbyRepository.save(lobby);
        socket.convertAndSend(TOPIC_LOBBY, lobbyMapper.mapToDto(lobby));
    }

    @Override
    public void cancelAllChallenge(User user) {
        List<Lobby> lobbies = lobbyRepository.findByCreatorNicknameAndTypeAndStatus(user.getNickname(),
                LobbyType.CHALLENGE, LobbyStatus.WAIT);

        lobbies.forEach(lobby -> {
            if (!(lobby.getCreatorNickname().equals(user.getNickname())
                    || lobby.getNicknameToChallenge().equals(user.getNickname()))) {
                throw new ApiException(400, "Lobby cannot be canceled");
            }

            moneyService.cancelReserve(lobby.getId());

            lobby.setStatus(LobbyStatus.CANCELED);
            lobbyRepository.save(lobby);
            socket.convertAndSend(TOPIC_LOBBY, lobbyMapper.mapToDto(lobby));
        });
    }

    private void chooseSide(User user, Lobby lobby) {
        switch (lobby.getColor()) {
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

    private void chooseFreeSide(User user, Lobby lobby) {
        if (lobby.getBlackPlayer() == null) {
            lobby.setBlackPlayer(user);
        } else {
            lobby.setWhitePlayer(user);
        }
    }

}
