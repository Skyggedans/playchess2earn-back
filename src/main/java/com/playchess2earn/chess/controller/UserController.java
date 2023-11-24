package com.playchess2earn.chess.controller;

import com.playchess2earn.chess.dto.UserChangePasswordDto;
import com.playchess2earn.chess.dto.UserCreateDto;
import com.playchess2earn.chess.dto.UserDto;
import com.playchess2earn.chess.dto.UserUpdateDto;
import com.playchess2earn.chess.service.UserService;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequestMapping("/user")
public class UserController {

    @Autowired
    private UserService userService;

    @GetMapping("/me")
    public UserDto currentUser(Authentication authentication) {
        return userService.getCurrentUser(authentication);
    }

    @PostMapping()
    public void create(@Valid @RequestBody UserCreateDto createDto) {
        userService.create(createDto);
    }

    @PutMapping("/{id}")
    public UserDto update(@PathVariable long id, @Valid @RequestBody UserUpdateDto updateDto) {
        return userService.update(id, updateDto);
    }

    @DeleteMapping("/{id}")
    public void delete(@PathVariable long id) {
        userService.delete(id);
    }

    @DeleteMapping("/confirm")
    public void confirmEmail(@RequestParam String token) {
        userService.confirm(token);
    }

    @GetMapping("/password/reset")
    public void resetPassword(@RequestParam String email) {
        userService.resetPassword(email);
    }

    @PostMapping("/password/change")
    public void changePassword(@RequestParam String token,
                               @RequestBody @Valid UserChangePasswordDto changePasswordDto) {
        userService.changePassword(token, changePasswordDto);
    }

}
