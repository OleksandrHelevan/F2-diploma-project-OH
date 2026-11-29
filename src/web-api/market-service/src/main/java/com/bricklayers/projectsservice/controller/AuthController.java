package com.bricklayers.projectsservice.controller;

import com.bricklayers.projectsservice.dto.AuthRequest;
import com.bricklayers.projectsservice.dto.AuthResponse;
import com.bricklayers.projectsservice.security.AuthService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/*
  @author   user
  @project   F2-diploma-project
  @class  AuthenticationController
  @version  1.0.0 
  @since 29.11.2026 - 10.00
*/

@RestController
@RequiredArgsConstructor
@RequestMapping("auth")
public class AuthController {

    private final AuthService authService;

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@RequestBody AuthRequest authRequest) {
        return ResponseEntity.ok(authService.authenticate(authRequest));
    }
}
