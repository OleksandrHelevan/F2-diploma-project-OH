package com.bricklayers.projectsservice.security;

import com.bricklayers.projectsservice.model.Role;
import com.bricklayers.projectsservice.model.User;
import com.bricklayers.projectsservice.repository.UserRepository;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/*
  @author   user
  @project   F2-diploma-project
  @class  UserDetailsService
  @version  1.0.0 
  @since 29.11.2026 - 10.17
*/
@Service
@RequiredArgsConstructor
public class UserDetailsService implements org.springframework.security.core.userdetails.UserDetailsService {

    private final UserRepository userRepository;

    private final PasswordEncoder passwordEncoder;

    @PostConstruct
    void init() {
        userRepository.deleteAll();

        User user = User.builder()
                .id(UUID.randomUUID())
                .firstName("Oleksandr")
                .lastName("Helevan")
                .email("oleksandrhelevan@gmail.com")
                .password(passwordEncoder.encode("sanya123"))
                .enabled(true)
                .accountLocked(false)
                .roles(List.of(Role.ADMIN))
                .build();
        userRepository.save(user);
    }

    @NullMarked
    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        return userRepository.findByEmail(username).orElseThrow(() -> new UsernameNotFoundException(username));
    }
}
