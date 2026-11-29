package com.bricklayers.projectsservice.repository;

import com.bricklayers.projectsservice.model.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

/*
  @author   user
  @project   F2-diploma-project
  @class  UserRepository
  @version  1.0.0 
  @since 29.11.2026 - 10.15
*/
public interface UserRepository extends JpaRepository<User, UUID> {

    Optional<User> findByEmail(String email);
}
