package com.playchess2earn.chess.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

@Data
public class GoogleTokenDto {

    private String iss;

    private String azp;

    private String aud;

    private String sub;

    private String email;

    @JsonProperty("email_verified")
    private boolean emailVerified;

    @JsonProperty("at_hash")
    private String atHash;

    private String name;

    private String picture;

    @JsonProperty("given_name")
    private String givenName;

    private String locale;

    private long iat;

    private long exp;

    private String alg;

    private String kid;

    private String typ;
}
