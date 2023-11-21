package com.playchess2earn.chess.security.oauth2;

import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.AuthProvider;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.security.JwtProvider;
import com.playchess2earn.chess.security.UserPrincipal;
import com.playchess2earn.chess.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CustomOAuth2UserService extends DefaultOAuth2UserService {

    @Autowired
    private UserService userService;

    @Autowired
    private JwtProvider jwtProvider;

    @Override
    public OAuth2User loadUser(OAuth2UserRequest userRequest) throws OAuth2AuthenticationException {
        String googleToken = userRequest.getAdditionalParameters().get("id_token").toString();
        String provider = userRequest.getClientRegistration().getRegistrationId();
        OAuth2User oAuth2User = super.loadUser(userRequest);
        OAuth2UserInfo oAuth2UserInfo = OAuth2UserFactory.getOAuth2UserInfo(provider, oAuth2User.getAttributes());
        User user = userService.getUserByEmail(oAuth2UserInfo.getEmail());

        if (user == null) {
            user = userService.registerOauth2User(provider, oAuth2UserInfo);
        } else {
            if (user.getProvider().equals(AuthProvider.LOCAL)) {
                throw new ApiException(400, "User already");
            }

            user = userService.updateOauth2User(user, provider, oAuth2UserInfo);
        }

        UserPrincipal userPrincipal = new UserPrincipal(user);
        userPrincipal.setAttributes(oAuth2User.getAttributes());

        String token = jwtProvider.createToken(googleToken, AuthProvider.GOOGLE);
        userPrincipal.setToken(token);
        return userPrincipal;
    }
}
