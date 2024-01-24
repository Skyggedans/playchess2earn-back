package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.ComplaintStatus;
import lombok.Data;

import java.util.Date;

@Data
public class ComplaintDto {

    private Long id;

    private String gameId;

    private String nickname;

    private String reason;

    private ComplaintStatus status;

    private String createdBy;

    private Date createdAt;

    private Date updatedAt;

    private boolean active;

}
