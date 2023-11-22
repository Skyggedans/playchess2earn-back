package com.playchess2earn.chess.service.impl;

import com.playchess2earn.chess.dto.SignUpDto;
import com.playchess2earn.chess.dto.UserDto;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.AuthProvider;
import com.playchess2earn.chess.enums.Role;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.mapper.UserMapper;
import com.playchess2earn.chess.repository.UserRepository;
import com.playchess2earn.chess.security.UserPrincipal;
import com.playchess2earn.chess.security.oauth2.OAuth2UserInfo;
import com.playchess2earn.chess.service.UserService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
public class UserServiceImpl implements UserService {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private UserMapper userMapper;

    @Override
    public User getUserByEmail(String email) {
        return userRepository.findByEmail(email);
    }

    @Override
    public UserDto getCurrentUser(Authentication authentication) {
        if (!authentication.isAuthenticated()) {
            return null;
        }

        String email = null;
        Object principal = authentication.getPrincipal();
        if (principal instanceof UserPrincipal userPrincipal) {
            email = userPrincipal.getEmail();
        }

        if (principal instanceof String authName) {
            UserDto userDto = new UserDto();
            userDto.setEmail(authName);
            userDto.setUsername(authName);
            List<Role> roles = new ArrayList<>();
            for (GrantedAuthority authority : authentication.getAuthorities()) {
                roles.add(Role.valueOf(authority.getAuthority()));
            }
            userDto.setRoles(roles);
            return userDto;
        }

        User user = userRepository.findByEmail(email);
        UserDto userDto = userMapper.mapToDto(user);
        userDto.setRoles(user.getRoles());
        return userDto;
    }

    @Override
    public User registerOauth2User(String provider, OAuth2UserInfo oAuth2UserInfo) {
        User user = new User();
        user.setEmail(oAuth2UserInfo.getEmail());
        user.setUsername(oAuth2UserInfo.getName());
        user.setProvider(AuthProvider.GOOGLE);
        user.setRoles(List.of(Role.USER));
        return userRepository.save(user);
    }

    @Override
    public User updateOauth2User(User user, String provider, OAuth2UserInfo oAuth2UserInfo) {
        user.setUsername(oAuth2UserInfo.getName());
        return userRepository.save(user);
    }

    @Override
    public void signUp(SignUpDto signUp) {
        try {
            User user = new User();
            user.setEmail(signUp.getEmail());
            user.setUsername(signUp.getUsername());
            user.setPassword(passwordEncoder.encode(signUp.getPassword()));
            user.setProvider(AuthProvider.LOCAL);
            user.setRoles(List.of(Role.USER));
            userRepository.save(user);
        } catch (Exception e) {
            throw new ApiException(400, e.getMessage());
        }
    }


}
