package com.bricklayers.projectsservice.controller;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/*
  @author   oleksandr
  @project   F2-diploma-project
  @class  RoleController
  @version  1.0.0 
  @since 02.11.2026 - 22.06
*/
@RestController
@RequestMapping("/api/v1/roles")
public class RoleController {

    @PreAuthorize("hasAuthority('ADMIN')")
    @GetMapping("/admin")
    public ResponseEntity<String> getForAdmin() {
        return new ResponseEntity<>("Admin", HttpStatus.OK);
    }

    @PreAuthorize("hasAnyAuthority('FOREMAN', 'ADMIN')")
    @GetMapping("/foreman")
    public ResponseEntity<String> getForForeman() {
        return new ResponseEntity<>("Foreman", HttpStatus.OK);
    }

    @PreAuthorize("hasAnyAuthority('BUILDER', 'FOREMAN', 'ADMIN')")
    @GetMapping("/builder")
    public ResponseEntity<String> getForBuilder() {
        return new ResponseEntity<>("Builder", HttpStatus.OK);
    }

    @PreAuthorize("hasAuthority('CUSTOMER')")
    @GetMapping("/customer")
    public ResponseEntity<String> getForCustomer() {
        return new ResponseEntity<>("Customer", HttpStatus.OK);
    }

    @PreAuthorize("hasAuthority('SUPPLIER')")
    @GetMapping("/supplier")
    public ResponseEntity<String> getForSupplier() {
        return new ResponseEntity<>("Supplier", HttpStatus.OK);
    }
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/all")
    public ResponseEntity<String> getForAll() {
        return new ResponseEntity<>("All", HttpStatus.OK);
    }

    @PreAuthorize("isAuthenticated()")
    @GetMapping("/me")
    public ResponseEntity<Map<String, Object>> me(Authentication authentication) {
        return ResponseEntity.ok(Map.of(
                "email", authentication.getName(),
                "authorities", authentication.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority).toList()));
    }
}
