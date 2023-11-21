package com.playchess2earn.chess.security;

import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.AuthProvider;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
public class UserDetailsServiceImpl implements UserDetailsService {

    @Autowired
    private UserService userService;

    @Autowired
    private JwtProvider jwtProvider;

    @Override
    public UserDetails loadUserByUsername(String email) throws UsernameNotFoundException {
        User user = userService.getUserByEmail(email);

        if (user == null) {
            throw new ApiException(404, "User not found");
        }

        UserPrincipal userPrincipal = new UserPrincipal(user);
        userPrincipal.setToken(jwtProvider.createToken(email, AuthProvider.LOCAL));
        return userPrincipal;
    }
}
