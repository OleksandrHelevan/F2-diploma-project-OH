package com.bricklayers.siteservice.controller;

import com.bricklayers.siteservice.client.UserDirectoryUnavailableException;
import com.bricklayers.siteservice.client.UserNotFoundException;
import com.bricklayers.siteservice.config.SecurityConfig;
import com.bricklayers.siteservice.domain.ConstructionSite;
import com.bricklayers.siteservice.domain.SiteStatus;
import com.bricklayers.siteservice.idempotency.IdempotencyStore;
import com.bricklayers.siteservice.service.ForemanRejectedException;
import com.bricklayers.siteservice.service.InvalidStatusTransitionException;
import com.bricklayers.siteservice.service.SiteNotFoundException;
import com.bricklayers.siteservice.service.SiteService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(SiteController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class, HealthController.class})
class SiteControllerTest {
    @Autowired private MockMvc mvc;
    @MockitoBean private SiteService sites;
    @MockitoBean private JwtDecoder jwtDecoder;
    @MockitoBean private IdempotencyStore idempotencyStore;

    private final UUID foremanId = UUID.randomUUID();

    private static RequestPostProcessor as(String role) {
        return jwt().jwt(token -> token.tokenValue("tok")).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private ConstructionSite site(SiteStatus status) {
        return ConstructionSite.builder().id(UUID.randomUUID()).name("Block A").address("Kyiv").status(status)
                .foremanId(foremanId).foremanName("Ivan Petrenko").foremanEmail("ivan@example.com").build();
    }

    private String createBody() {
        return "{\"name\":\"Block A\",\"address\":\"Kyiv\",\"foremanId\":\"" + foremanId + "\"}";
    }

    @Test
    void healthIsPublic() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void apiRequiresAToken() throws Exception {
        mvc.perform(get("/api/v1/sites")).andExpect(status().isUnauthorized());
        verifyNoInteractions(sites);
    }

    @Test
    void anyAuthenticatedUserCanReadSites() throws Exception {
        ConstructionSite site = site(SiteStatus.PLANNED);
        when(sites.list(any(), anyInt())).thenReturn(List.of(site));
        when(sites.get(site.getId())).thenReturn(site);

        mvc.perform(get("/api/v1/sites").with(as("BUILDER"))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Block A"));
        mvc.perform(get("/api/v1/sites/" + site.getId()).with(as("BUILDER"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.foremanEmail").value("ivan@example.com"));
    }

    @Test
    void foremanRegistersASiteAndTheCallersTokenIsForwarded() throws Exception {
        ConstructionSite site = site(SiteStatus.PLANNED);
        when(sites.register(any(), eq("tok"))).thenReturn(site);

        mvc.perform(post("/api/v1/sites").with(as("FOREMAN")).contentType(MediaType.APPLICATION_JSON).content(createBody()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PLANNED"));
    }

    @Test
    void buildersCannotModifySites() throws Exception {
        mvc.perform(post("/api/v1/sites").with(as("BUILDER")).contentType(MediaType.APPLICATION_JSON).content(createBody()))
                .andExpect(status().isForbidden());
        verifyNoInteractions(sites);
    }

    @Test
    void invalidBodyIsBadRequest() throws Exception {
        mvc.perform(post("/api/v1/sites").with(as("FOREMAN")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\",\"address\":\"Kyiv\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void changeStatusAndReassignGoThroughTheService() throws Exception {
        ConstructionSite site = site(SiteStatus.IN_PROGRESS);
        when(sites.changeStatus(site.getId(), SiteStatus.IN_PROGRESS)).thenReturn(site);
        when(sites.reassignForeman(site.getId(), foremanId, "tok")).thenReturn(site);

        mvc.perform(post("/api/v1/sites/" + site.getId() + "/status").with(as("COMPANY"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        mvc.perform(post("/api/v1/sites/" + site.getId() + "/foreman").with(as("SUPERADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"foremanId\":\"" + foremanId + "\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void domainFailuresMapToHttpStatuses() throws Exception {
        UUID id = UUID.randomUUID();
        when(sites.get(id)).thenThrow(new SiteNotFoundException(id));
        when(sites.register(any(), any()))
                .thenThrow(new UserNotFoundException(foremanId))
                .thenThrow(new ForemanRejectedException("not a foreman"))
                .thenThrow(new UserDirectoryUnavailableException("test", new RuntimeException("down")));
        when(sites.changeStatus(id, SiteStatus.PLANNED))
                .thenThrow(new InvalidStatusTransitionException(SiteStatus.COMPLETED, SiteStatus.PLANNED));

        mvc.perform(get("/api/v1/sites/" + id).with(as("BUILDER"))).andExpect(status().isNotFound());
        for (int expected : new int[]{422, 422, 503}) {
            mvc.perform(post("/api/v1/sites").with(as("FOREMAN")).contentType(MediaType.APPLICATION_JSON).content(createBody()))
                    .andExpect(status().is(expected));
        }
        mvc.perform(post("/api/v1/sites/" + id + "/status").with(as("FOREMAN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"PLANNED\"}"))
                .andExpect(status().isConflict());
    }
}
