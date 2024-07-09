package com.playchess2earn.chess.service

import com.playchess2earn.chess.dto.ComplaintCreateDto
import com.playchess2earn.chess.dto.ComplaintDto
import com.playchess2earn.chess.dto.ComplaintUpdateDto
import org.springframework.security.core.Authentication

interface ComplaintService {
    fun getAll(gameId: String): List<ComplaintDto>
    fun getComplaint(complaintId: Long): ComplaintDto
    fun create(authentication: Authentication, createDto: ComplaintCreateDto)
    fun update(authentication: Authentication, updateDto: ComplaintUpdateDto): ComplaintDto
    fun delete(authentication: Authentication, complaintId: Long)
}