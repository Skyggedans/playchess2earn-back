package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.ComplaintStatus;
import lombok.Data;

@Data
public class ComplaintUpdateDto {

    private Long complaintId;

    private ComplaintStatus status;

}
