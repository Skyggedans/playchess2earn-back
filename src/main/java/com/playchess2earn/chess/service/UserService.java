package com.playchess2earn.chess.service;

import com.playchess2earn.chess.dto.TokenDto;
import com.playchess2earn.chess.dto.UserAvatarDto;
import com.playchess2earn.chess.dto.UserChangePasswordDto;
import com.playchess2earn.chess.dto.UserCreateDto;
import com.playchess2earn.chess.dto.UserDto;
import com.playchess2earn.chess.dto.UserUpdateDto;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.security.oauth2.OAuth2UserInfo;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.web.multipart.MultipartFile;

public interface UserService {

    User getUserByEmail(String email);

    UserDto getUser(String nickname);

    UserDto getCurrentUser(Authentication authentication);

    User createOauth2User(OAuth2UserInfo oAuth2UserInfo);

    User updateOauth2User(User user, OAuth2UserInfo oAuth2UserInfo);

    void create(UserCreateDto createDto);

    UserDto update(Authentication authentication, UserUpdateDto updateDto);

    void delete(Authentication authentication);

    void confirm(String token);

    void resetPassword(String email);

    void changePassword(String token, UserChangePasswordDto changePasswordDto);

    UserAvatarDto getCurrentAvatar(Authentication authentication);

    UserAvatarDto uploadAvatar(Authentication authentication, MultipartFile file);

    void deleteAvatar(Authentication authentication);

    User getAuthenticationUser(Authentication authentication);

    TokenDto updateRefreshToken(HttpServletRequest request, HttpServletResponse response);

}
