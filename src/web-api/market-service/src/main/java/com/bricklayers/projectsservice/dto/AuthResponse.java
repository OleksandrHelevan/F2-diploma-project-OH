package com.bricklayers.projectsservice.dto;

import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

/*
  @author   user
  @project   F2-diploma-project
  @class  AuthResponse
  @version  1.0.0 
  @since 29.11.2026 - 10.01
*/
@Builder
public record AuthResponse(String token) {
}
