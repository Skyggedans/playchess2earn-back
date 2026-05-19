package com.playchess2earn.chess.complaint

import com.playchess2earn.chess.complaint.dto.ComplaintDto
import org.mapstruct.Mapper
import org.mapstruct.MappingConstants
import org.mapstruct.ReportingPolicy


@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE)
interface ComplaintMapper {
    fun mapToDto(complaint: Complaint): ComplaintDto
    fun mapToEntity(dto: ComplaintDto): Complaint
}