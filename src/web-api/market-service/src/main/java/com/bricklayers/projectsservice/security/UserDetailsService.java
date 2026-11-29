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
        // fixed ids -> restarting the service never duplicates users
        userRepository.saveAll(List.of(
                seed("00000000-0000-0000-0000-000000000001", "Oleksandr", "Helevan",
                        "oleksandrhelevan@gmail.com", "sanya123", Role.ADMIN),
                seed("00000000-0000-0000-0000-000000000002", "Vova", "Kovalenko",
                        "vova@gmail.com", "vova123", Role.FOREMAN),
                seed("00000000-0000-0000-0000-000000000003", "Vasya", "Shevchenko",
                        "vasya@gmail.com", "vasya123", Role.BUILDER),
                seed("00000000-0000-0000-0000-000000000004", "Anton", "Bondarenko",
                        "anton@gmail.com", "anton123", Role.CUSTOMER),
                seed("00000000-0000-0000-0000-000000000005", "Nastya", "Melnyk",
                        "nastya@gmail.com", "nastya123", Role.SUPPLIER)
        ));
    }

    private User seed(String id, String firstName, String lastName,
                      String email, String rawPassword, Role role) {
        return User.builder()
                .id(UUID.fromString(id))
                .firstName(firstName)
                .lastName(lastName)
                .email(email)
                .password(passwordEncoder.encode(rawPassword))
                .enabled(true)
                .accountLocked(false)
                .roles(List.of(role))
                .build();
    }

    @NullMarked
    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        return userRepository.findByEmail(username).orElseThrow(() -> new UsernameNotFoundException(username));
    }
}
