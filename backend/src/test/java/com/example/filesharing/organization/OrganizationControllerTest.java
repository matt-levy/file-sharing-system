package com.example.filesharing.organization;

import com.example.filesharing.platform.security.SecurityConfiguration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(OrganizationController.class)
@Import(SecurityConfiguration.class)
class OrganizationControllerTest {
    @Autowired
    MockMvc mvc;
    @MockitoBean
    OrganizationService service;
    @MockitoBean
    JwtDecoder decoder;

    @Test
    void anonymousRequestsAreRejected() throws Exception {
        mvc.perform(get("/api/organizations")).andExpect(status().isUnauthorized());
    }

    @Test
    void unknownRoutesRemainDenied() throws Exception {
        mvc.perform(get("/not-implemented").with(jwt())).andExpect(status().isForbidden());
    }

    @Test
    void authenticatedUsersCanListOrganizations() throws Exception {
        UUID id = UUID.randomUUID();
        when(service.list(any()))
                .thenReturn(List.of(new OrganizationController.OrganizationView(id, "Example", "OWNER")));
        mvc.perform(get("/api/organizations").with(jwt())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id.toString()));
    }

    @Test
    void blankNamesAreRejected() throws Exception {
        mvc.perform(post("/api/organizations").with(jwt()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"  \"}"))
                .andExpect(status().isBadRequest());
    }
}
