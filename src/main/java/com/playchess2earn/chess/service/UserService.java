package com.playchess2earn.chess.service;

import com.playchess2earn.chess.dto.SignUpDto;
import com.playchess2earn.chess.dto.UserDto;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.security.oauth2.OAuth2UserInfo;
import org.springframework.security.core.Authentication;

public interface UserService {

    User getUserByEmail(String email);

    UserDto getCurrentUser(Authentication authentication);

    User registerOauth2User(String provider, OAuth2UserInfo oAuth2UserInfo);

    User updateOauth2User(User user, String provider, OAuth2UserInfo oAuth2UserInfo);

    void signUp(SignUpDto signUp);

}
