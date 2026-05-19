package com.playchess2earn.chess.service.impl

import com.playchess2earn.chess.dto.ComplaintCreateDto
import com.playchess2earn.chess.dto.ComplaintDto
import com.playchess2earn.chess.dto.ComplaintUpdateDto
import com.playchess2earn.chess.dto.stomp.StompGameDto
import com.playchess2earn.chess.entity.Complaint
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.entity.copy
import com.playchess2earn.chess.enums.ComplaintStatus
import com.playchess2earn.chess.exception.ApiException
import com.playchess2earn.chess.mapper.ComplaintMapper
import com.playchess2earn.chess.repository.ComplaintRepository
import com.playchess2earn.chess.service.ComplaintService
import com.playchess2earn.chess.service.GameService
import com.playchess2earn.chess.service.UserService
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class ComplaintServiceImpl(
    private val complaintRepository: ComplaintRepository,
    private val complaintMapper: ComplaintMapper,
    private val gameService: GameService,
    private val userService: UserService
) : ComplaintService {
    override fun getAll(gameId: String): List<ComplaintDto> =
        complaintRepository.findAllByGameIdAndActiveTrue(gameId).map { complaint: Complaint ->
            complaintMapper.mapToDto(
                complaint
            )
        }

    override fun getComplaint(complaintId: Long): ComplaintDto {
        return complaintMapper.mapToDto(complaintRepository.findById(complaintId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "Complaint not found")
        })
    }

    @Transactional
    override fun create(authentication: Authentication, createDto: ComplaintCreateDto) {
        val gameDto = gameService.getGame(createDto.gameId)
        val user = userService.getAuthenticatedUser(authentication)
        val nicknameOpponent = getOpponentNickname(user, gameDto)

        hasAccess(user.nickname, gameDto)
        hasAccess(nicknameOpponent, gameDto)

        val complaint = Complaint(
            gameId = gameDto.id,
            nickname = nicknameOpponent,
            reason = createDto.reason,
            createdBy = user.nickname,
            status = ComplaintStatus.PENDING,
            active = true
        )

        complaintRepository.save(complaint)
    }

    @Transactional
    override fun update(
        authentication: Authentication,
        updateDto: ComplaintUpdateDto,
    ): ComplaintDto {
        val complaint = complaintRepository
            .findById(updateDto.complaintId)
            .orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "Complaint not found")
            }
            .let {
                complaintRepository.save(it.copy(status = updateDto.status))
            }

        return complaintMapper.mapToDto(complaint)
    }

    @Transactional
    override fun delete(authentication: Authentication, complaintId: Long) {
        val complaint = complaintRepository
            .findById(complaintId)
            .orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "Complaint not found")
            }

        if (complaint.status != ComplaintStatus.PENDING) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "The complaint is reviewed or already reviewed"
            )
        }

        val gameDto = gameService.getGame(complaint.gameId)
        val user = userService.getAuthenticatedUser(authentication)

        hasAccess(user.nickname, gameDto)

        if (complaint.createdBy != user.nickname) {
            throw ApiException(HttpStatus.BAD_REQUEST, "No access to delete complaint")
        }

        complaintRepository.save(
            complaint.copy(
                active = false
            )
        )
    }

    private fun hasAccess(nickname: String, gameDto: StompGameDto) {
        if (gameDto.whitePlayerNickname != nickname && gameDto.blackPlayerNickname != nickname) {
            throw ApiException(HttpStatus.BAD_REQUEST, "User does not have access")
        }
    }

    private fun getOpponentNickname(user: User, gameDto: StompGameDto): String =
        if (gameDto.whitePlayerNickname == user.nickname) {
            gameDto.blackPlayerNickname!!
        } else {
            gameDto.whitePlayerNickname!!
        }
}