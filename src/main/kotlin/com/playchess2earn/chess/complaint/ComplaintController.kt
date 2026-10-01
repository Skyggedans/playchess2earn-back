package com.playchess2earn.chess.complaint

import com.playchess2earn.chess.complaint.dto.ComplaintCreateDto
import com.playchess2earn.chess.complaint.dto.ComplaintDto
import com.playchess2earn.chess.complaint.dto.ComplaintUpdateDto
import jakarta.validation.Valid
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*


@RestController
@RequestMapping("/complaint")
class ComplaintController(
    private val complaintService: ComplaintService
) {
    @GetMapping("/game/{gameId}")
    fun getComplaints(@PathVariable gameId: String): List<ComplaintDto> = complaintService.getAll(gameId)

    @GetMapping("/{complaintId}")
    fun getComplaint(@PathVariable complaintId: Long): ComplaintDto = complaintService.getComplaint(complaintId)

    @PostMapping
    fun createComplaint(
        authentication: Authentication, @Valid @RequestBody createDto: ComplaintCreateDto
    ) {
        complaintService.create(authentication, createDto)
    }

    @PutMapping
    fun updateComplaint(
        authentication: Authentication, @RequestBody updateDto: ComplaintUpdateDto
    ): ComplaintDto = complaintService.update(authentication, updateDto)

    @DeleteMapping("/{complaintId}")
    fun deleteComplaint(
        authentication: Authentication, @PathVariable complaintId: Long
    ) {
        complaintService.delete(authentication, complaintId)
    }
}