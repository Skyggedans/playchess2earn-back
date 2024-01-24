package com.playchess2earn.chess.mapper;

import com.playchess2earn.chess.dto.ComplaintDto;
import com.playchess2earn.chess.entity.Complaint;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(
        componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.IGNORE
)
public interface ComplaintMapper {

    ComplaintDto mapToDto(Complaint complaint);

    Complaint mapToComplaint(ComplaintDto dto);

}
