package com.bricklayers.projectsservice.security;

import com.bricklayers.projectsservice.dto.AuthRequest;
import com.bricklayers.projectsservice.dto.AuthResponse;
import com.bricklayers.projectsservice.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Service;

import java.util.HashMap;

/*
  @author   user
  @project   F2-diploma-project
  @class  AuthService
  @version  1.0.0 
  @since 29.11.2026 - 10.04
*/

@Service
@RequiredArgsConstructor
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;


    public AuthResponse authenticate(AuthRequest authRequest){
        var auth = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(
                        authRequest.email(),
                        authRequest.password()
                )
        );
        var claims = new HashMap<String, Object>();
        var user = (User) auth.getPrincipal();
        claims.put("fullName", user.getFullName());

        var token = jwtService.generateToken(claims, user);

        return AuthResponse.builder()
                .token(token)
                .build();
    }
}
