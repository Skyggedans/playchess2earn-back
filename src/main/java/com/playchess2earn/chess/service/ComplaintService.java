package com.playchess2earn.chess.service;

import com.playchess2earn.chess.dto.ComplaintCreateDto;
import com.playchess2earn.chess.dto.ComplaintDto;
import com.playchess2earn.chess.dto.ComplaintUpdateDto;
import org.springframework.security.core.Authentication;

import java.util.List;

public interface ComplaintService {

    List<ComplaintDto> getAll(String gameId);

    ComplaintDto getComplaint(Long complaintId);

    void create(Authentication authentication, ComplaintCreateDto createDto);

    ComplaintDto update(Authentication authentication, ComplaintUpdateDto updateDto);

    void delete(Authentication authentication, Long complaintId);


}
