package com.playchess2earn.chess.controller;

import com.playchess2earn.chess.dto.ComplaintCreateDto;
import com.playchess2earn.chess.dto.ComplaintDto;
import com.playchess2earn.chess.dto.ComplaintUpdateDto;
import com.playchess2earn.chess.service.ComplaintService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Slf4j
@RestController
@RequestMapping("/complaint")
public class ComplaintController {

    @Autowired
    private ComplaintService complaintService;

    @GetMapping("/game/{gameId}")
    public List<ComplaintDto> getComplaints(@PathVariable String gameId) {
        return complaintService.getAll(gameId);
    }

    @GetMapping("/{complaintId}")
    public ComplaintDto getComplaint(@PathVariable Long complaintId) {
        return complaintService.getComplaint(complaintId);
    }

    @PostMapping()
    public void createComplaint(Authentication authentication,
                                @RequestBody ComplaintCreateDto createDto) {
        complaintService.create(authentication, createDto);
    }

    @PutMapping()
    public ComplaintDto updateComplaint(Authentication authentication,
                                        @RequestBody ComplaintUpdateDto updateDto) {
        return complaintService.update(authentication, updateDto);
    }

    @DeleteMapping("/{complaintId}")
    public void deleteComplaint(Authentication authentication,
                                @PathVariable Long complaintId) {
        complaintService.delete(authentication, complaintId);
    }

}
