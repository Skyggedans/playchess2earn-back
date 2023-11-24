package com.playchess2earn.chess.service;

import com.playchess2earn.chess.dto.UserChangePasswordDto;
import com.playchess2earn.chess.dto.UserCreateDto;
import com.playchess2earn.chess.dto.UserDto;
import com.playchess2earn.chess.dto.UserUpdateDto;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.security.oauth2.OAuth2UserInfo;
import org.springframework.security.core.Authentication;

public interface UserService {

    User getUserByEmail(String email);

    UserDto getUserById(long id);

    UserDto getCurrentUser(Authentication authentication);

    User createOauth2User(OAuth2UserInfo oAuth2UserInfo);

    User updateOauth2User(User user, OAuth2UserInfo oAuth2UserInfo);

    void create(UserCreateDto createDto);

    UserDto update(Authentication authentication, UserUpdateDto updateDto);

    void delete(Authentication authentication);

    void confirm(String token);

    void resetPassword(String email);

    void changePassword(String token, UserChangePasswordDto changePasswordDto);

}
