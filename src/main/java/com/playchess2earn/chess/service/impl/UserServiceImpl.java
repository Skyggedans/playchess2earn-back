package com.playchess2earn.chess.service.impl;

import com.playchess2earn.chess.dto.Email;
import com.playchess2earn.chess.dto.TokenDto;
import com.playchess2earn.chess.dto.UserAvatarDto;
import com.playchess2earn.chess.dto.UserChangePasswordDto;
import com.playchess2earn.chess.dto.UserCreateDto;
import com.playchess2earn.chess.dto.UserDto;
import com.playchess2earn.chess.dto.UserUpdateDto;
import com.playchess2earn.chess.entity.Token;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.AuthProvider;
import com.playchess2earn.chess.enums.Role;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.mapper.UserMapper;
import com.playchess2earn.chess.repository.TokenRepository;
import com.playchess2earn.chess.repository.UserRepository;
import com.playchess2earn.chess.security.UserPrincipal;
import com.playchess2earn.chess.security.jwt.JwtProvider;
import com.playchess2earn.chess.security.oauth2.OAuth2UserInfo;
import com.playchess2earn.chess.service.EmailService;
import com.playchess2earn.chess.service.FileService;
import com.playchess2earn.chess.service.UserService;
import com.playchess2earn.chess.util.FileUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
//@Configuration
public class UserServiceImpl implements UserService {

    @Value("${urls.web-client}")
    private String webClientUrl;

    @Value("${urls.server}")
    private String serverUrl;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TokenRepository tokenRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private EmailService emailService;

    @Autowired
    private FileService fileService;

    @Autowired
    private JwtProvider jwtProvider;

    @Lazy
    @Autowired
    private UserService self;

    @Override
    public User loadUserByEmail(String email) {
        return userRepository.findByEmail(email);
    }

    @Cacheable(value = "users_cache", key = "#email")
    @Override
    public UserDto getByEmail(String email) {
        User user = userRepository.findByEmail(email);
        if (user == null) {
            throw new ApiException(404, "User not found");
        }
        return userMapper.mapToDto(user);
    }

    @Override
    public UserDto getUser(String nickname) {
        return userMapper.mapToDto(userRepository.findByNickname(nickname)
                .orElseThrow(() -> new ApiException(404, "User not found")));
    }


    @Override
    public UserDto getCurrentUser(Authentication authentication) {
        if (authentication.getPrincipal() instanceof String authName) {
            UserDto userDto = new UserDto();
            userDto.setEmail(authName);
            userDto.setNickname(authName);
            List<Role> roles = new ArrayList<>();
            for (GrantedAuthority authority : authentication.getAuthorities()) {
                roles.add(Role.valueOf(authority.getAuthority()));
            }
            userDto.setRoles(roles);
            return userDto;
        }

        User user = getAuthenticationUser(authentication);
        UserDto userDto = userMapper.mapToDto(user);
        userDto.setRoles(user.getRoles());
        return userDto;
    }

    @Override
    public User createOauth2User(OAuth2UserInfo oAuth2UserInfo) {
        Map<String, Object> attributes = oAuth2UserInfo.getAttributes();
        User user = new User();
        user.setEmail(oAuth2UserInfo.getEmail());
        user.setNickname(oAuth2UserInfo.getName());
        user.setProvider(AuthProvider.GOOGLE);
        user.setRoles(List.of(Role.USER));

        if (attributes.containsKey("picture")) {
            String picture = attributes.get("picture").toString();
            user.setAvatarUrl(picture);
        }

        return userRepository.save(user);
    }

    @Override
    public User updateOauth2User(User user, OAuth2UserInfo oAuth2UserInfo) {
        return userRepository.save(user);
    }

    @Override
    public void create(UserCreateDto createDto) {
        User user = new User();
        user.setEmail(createDto.getEmail());
        user.setNickname(createDto.getNickname());
        user.setPassword(passwordEncoder.encode(createDto.getPassword()));
        user.setProvider(AuthProvider.LOCAL);
        user.setRoles(List.of(Role.USER));
        userRepository.save(user);

        Token token = new Token(user);
        tokenRepository.save(token);

        Email email = new Email();
        email.setRecipient(user.getEmail());
        email.setSubject("Confirm your account on PlayChess2earn");
        email.setUrl(webClientUrl + "/user/confirm?token=" + token.getToken());
        email.setTemplateName("registration");
        emailService.sendHtml(email);
    }

    @Override
    public UserDto update(Authentication authentication, UserUpdateDto updateDto) {
        User user = getAuthenticationUser(authentication);

        user.setNickname(updateDto.getNickname());
        user.setCountry(updateDto.getCountry());
        user.setBio(updateDto.getBio());
        user.setFirstName(updateDto.getFirstName());
        user.setLastName(updateDto.getLastName());
        userRepository.save(user);
        return userMapper.mapToDto(user);
    }

    @Override
    public void delete(Authentication authentication) {
        User user = getAuthenticationUser(authentication);
        user.setEnabled(false);
        SecurityContextHolder.getContext().getAuthentication().setAuthenticated(false);
    }

    @Override
    public void confirm(String token) {
        Token existsToken = tokenRepository.findByToken(token)
                .orElseThrow(() -> new ApiException(404, "Token not found"));

        User user = userRepository.findById(existsToken.getUserId())
                .orElseThrow(() -> new ApiException(404, "User not found"));
        user.setEnabled(true);
        userRepository.save(user);
        tokenRepository.deleteById(existsToken.getId());
    }

    @Override
    public void resetPassword(String email) {
        User user = userRepository.findByEmail(email);

        if (user == null) {
            throw new ApiException(404, "User not found");
        }

        Token token = new Token(user);
        tokenRepository.save(token);

        Email mail = new Email();
        mail.setRecipient(user.getEmail());
        mail.setSubject("Change password your account on PlayChess2earn");
        mail.setUrl(webClientUrl + "/user/password/change?token=" + token.getToken());
        mail.setTemplateName("reset-password");
        emailService.sendHtml(mail);
    }

    @Override
    public void changePassword(String token, UserChangePasswordDto changePasswordDto) {
        Token existsToken = tokenRepository.findByToken(token)
                .orElseThrow(() -> new ApiException(404, "Token not found"));

        if (!new Date(System.currentTimeMillis() - 3600 * 1000).before(existsToken.getCreatedAt())) {
            throw new ApiException(400, "Token expired");
        }

        User user = userRepository.findById(existsToken.getUserId())
                .orElseThrow(() -> new ApiException(404, "User not found"));

        user.setPassword(passwordEncoder.encode(changePasswordDto.getPassword()));
        userRepository.save(user);
        tokenRepository.deleteById(existsToken.getId());
    }

    @Override
    public UserAvatarDto getAvatar(String nickname) {
        UserDto user = userMapper.mapToDto(userRepository.findByNickname(nickname)
                .orElseThrow(() -> new ApiException(404, "User not found")));
        return new UserAvatarDto(user.getAvatarUrl());
    }

    @Override
    public UserAvatarDto getCurrentAvatar(Authentication authentication) {
        User user = getAuthenticationUser(authentication);
        return new UserAvatarDto(user.getAvatarUrl());
    }

    @Override
    public UserAvatarDto uploadAvatar(Authentication authentication, MultipartFile file) {
        User user = getAuthenticationUser(authentication);

        if (user.getAvatarUrl() != null) {
            String fileName = FileUtil.fileNameFromUrl(user.getAvatarUrl());
            fileService.deleteFile(fileName);
        }

        String fileName = fileService.uploadFile(file);
        String fileUrl = fileService.getFileUrl(fileName);

        user.setAvatarUrl(fileUrl);
        userRepository.save(user);

        return new UserAvatarDto(fileUrl);
    }

    @Override
    public void deleteAvatar(Authentication authentication) {
        User user = getAuthenticationUser(authentication);

        if (user.getAvatarUrl() != null) {
            String fileName = FileUtil.fileNameFromUrl(user.getAvatarUrl());
            fileService.deleteFile(fileName);
        }

        user.setAvatarUrl(null);
        userRepository.save(user);
    }

    @Override
    public User getAuthenticationUser(Authentication authentication) {
        if (!authentication.isAuthenticated()) {
            throw new ApiException(403, "User must be authenticated");
        }

        User user = null;
        Object principal = authentication.getPrincipal();
        if (authentication.getPrincipal() instanceof String authName) {
            user = new User();
            user.setEmail(authName);
            user.setNickname(authName);
            List<Role> roles = new ArrayList<>();
            for (GrantedAuthority authority : authentication.getAuthorities()) {
                roles.add(Role.valueOf(authority.getAuthority()));
            }
            user.setRoles(roles);
        }
        if (principal instanceof UserPrincipal userPrincipal) {
            user = userMapper.mapToUser(self.getByEmail(userPrincipal.getEmail()));
        }

        if (user == null) {
            throw new ApiException(404, "User not found");
        }
        return user;
    }

    @Override
    public TokenDto updateRefreshToken(TokenDto tokenDto) {
        String oldAccessToken = tokenDto.getAccessToken();
        String oldRefreshToken = tokenDto.getRefreshToken();

        if (oldAccessToken == null) {
            throw new ApiException(400, "Access token is empty");
        }

        if (!jwtProvider.validateToken(oldRefreshToken)) {
            throw new ApiException(400, "Not validated refresh token");
        }

        Authentication authentication = jwtProvider.getAuthenticationExpiredToken(oldAccessToken);

        String accessToken = jwtProvider.createAccessToken(authentication);
        String refreshToken = jwtProvider.createRefreshToken();
        return new TokenDto(accessToken, refreshToken);
    }
}
