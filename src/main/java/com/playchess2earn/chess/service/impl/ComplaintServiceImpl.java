package com.playchess2earn.chess.service.impl;

import com.playchess2earn.chess.dto.ComplaintCreateDto;
import com.playchess2earn.chess.dto.ComplaintDto;
import com.playchess2earn.chess.dto.ComplaintUpdateDto;
import com.playchess2earn.chess.dto.stomp.StompGameDto;
import com.playchess2earn.chess.entity.Complaint;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.ComplaintStatus;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.mapper.ComplaintMapper;
import com.playchess2earn.chess.repository.ComplaintRepository;
import com.playchess2earn.chess.service.ComplaintService;
import com.playchess2earn.chess.service.GameService;
import com.playchess2earn.chess.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

@Service
public class ComplaintServiceImpl implements ComplaintService {

    @Autowired
    private ComplaintRepository complaintRepository;

    @Autowired
    private ComplaintMapper complaintMapper;

    @Autowired
    private GameService gameService;

    @Autowired
    private UserService userService;

    @Override
    public List<ComplaintDto> getAll(String gameId) {
        return complaintRepository.findAllByGameIdAndActiveTrue(gameId)
                .stream()
                .map(complaintMapper::mapToDto)
                .collect(Collectors.toList());
    }

    @Override
    public ComplaintDto getComplaint(Long complaintId) {
        return complaintMapper.mapToDto(complaintRepository.findById(complaintId)
                .orElseThrow(() -> new ApiException(404, "Complaint not found")));
    }

    @Override
    public void create(Authentication authentication, ComplaintCreateDto createDto) {
        StompGameDto gameDto = gameService.getGameDto(createDto.getGameId());
        User user = userService.getAuthenticatedUser(authentication);
        String nicknameOpponent = getNicknameOpponent(user, gameDto);

        hasAccess(user.getNickname(), gameDto);
        hasAccess(nicknameOpponent, gameDto);

        Complaint complaint = new Complaint();
        complaint.setGameId(gameDto.getId());
        complaint.setNickname(nicknameOpponent);
        complaint.setReason(createDto.getReason());
        complaint.setCreatedBy(user.getNickname());
        complaint.setStatus(ComplaintStatus.PENDING);
        complaint.setActive(true);

        complaintRepository.save(complaint);
    }

    @Override
    public ComplaintDto update(Authentication authentication, ComplaintUpdateDto updateDto) {
        Complaint complaint = complaintRepository.findById(updateDto.getComplaintId())
                .orElseThrow(() -> new ApiException(404, "Complaint not found"));

        complaint.setStatus(updateDto.getStatus());
        complaintRepository.save(complaint);

        return complaintMapper.mapToDto(complaint);
    }

    @Override
    public void delete(Authentication authentication, Long complaintId) {
        Complaint complaint = complaintRepository.findById(complaintId)
                .orElseThrow(() -> new ApiException(404, "Complaint not found"));

        if (!complaint.getStatus().equals(ComplaintStatus.PENDING)) {
            throw new ApiException(400, "The complaint is reviewed or already reviewed");
        }

        StompGameDto gameDto = gameService.getGameDto(complaint.getGameId());
        User user = userService.getAuthenticatedUser(authentication);
        hasAccess(user.getNickname(), gameDto);

        if (!complaint.getCreatedBy().equals(user.getNickname())) {
            throw new ApiException(400, "No access to delete complaint");
        }

        complaint.setActive(false);

        complaintRepository.save(complaint);
    }

    private void hasAccess(String nickname, StompGameDto gameDto) {
        if (!gameDto.getWhitePlayerNickname().equals(nickname)
                && !gameDto.getBlackPlayerNickname().equals(nickname)) {
            throw new ApiException(400, "User does not have access");
        }
    }

    private String getNicknameOpponent(User user, StompGameDto gameDto) {
        return gameDto.getWhitePlayerNickname().equals(user.getNickname())
                ? gameDto.getBlackPlayerNickname()
                : gameDto.getWhitePlayerNickname();
    }


}
