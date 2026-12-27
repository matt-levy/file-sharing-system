package com.example.filesharing.organization;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.mockito.ArgumentCaptor;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;

@SpringBootTest(properties = "management.health.mail.enabled=false")
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "RUN_POSTGRES_TESTS", matches = "true")
class OrganizationPostgresTest {
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    JdbcTemplate db;
    @MockitoBean
    JavaMailSender mail;

    @Test
    void otherIdentityCannotReadCreatedOrganization() throws Exception {
        String owner = UUID.randomUUID().toString();
        String outsider = UUID.randomUUID().toString();
        String response = mvc.perform(post("/api/organizations")
                .with(jwt().jwt(token -> token.issuer("https://identity.example.test").subject(owner)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Test Organization\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = mapper.readTree(response).get("id").asText();
        mvc.perform(get("/api/organizations/" + id)
                .with(jwt().jwt(token -> token.issuer("https://identity.example.test").subject(owner))))
                .andExpect(status().isOk());
        mvc.perform(get("/api/organizations/" + id)
                .with(jwt().jwt(token -> token.issuer("https://identity.example.test").subject(outsider))))
                .andExpect(status().isNotFound());
    }

    @Test
    void membershipManagementEnforcesRolesAndLastOwner() throws Exception {
        String issuer = "https://identity.example.test";
        String owner = UUID.randomUUID().toString();
        String memberSubject = UUID.randomUUID().toString();
        String adminSubject = UUID.randomUUID().toString();
        String response = mvc.perform(post("/api/organizations").with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Role Test\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID org = UUID.fromString(mapper.readTree(response).get("id").asText());
        UUID ownerId = db.queryForObject("SELECT user_id FROM organization_membership WHERE organization_id=?",
                UUID.class, org);
        UUID member = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?),(?,?,?)", member, issuer, memberSubject,
                admin, issuer, adminSubject);
        db.update(
                "INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'MEMBER'),(?,?,'ADMINISTRATOR')",
                org, member, org, admin);
        String base = "/api/organizations/" + org + "/members/";
        mvc.perform(delete(base + ownerId).with(jwt().jwt(t -> t.issuer(issuer).subject(owner))))
                .andExpect(status().isConflict());
        mvc.perform(put(base + member + "/role").with(jwt().jwt(t -> t.issuer(issuer).subject(memberSubject)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"OWNER\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/organizations/" + org + "/invitations")
                .with(jwt().jwt(t -> t.issuer(issuer).subject(memberSubject)))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"target@example.test\",\"role\":\"MEMBER\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/organizations/" + org + "/invitations")
                .with(jwt().jwt(t -> t.issuer(issuer).subject(adminSubject)))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"target@example.test\",\"role\":\"ADMINISTRATOR\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put(base + member + "/role").with(jwt().jwt(t -> t.issuer(issuer).subject(adminSubject)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ADMINISTRATOR\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put(base + member + "/role").with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ADMINISTRATOR\"}"))
                .andExpect(status().isOk());
        mvc.perform(delete(base + member).with(jwt().jwt(t -> t.issuer(issuer).subject(adminSubject))))
                .andExpect(status().isForbidden());
        mvc.perform(delete(base + member).with(jwt().jwt(t -> t.issuer(issuer).subject(owner))))
                .andExpect(status().isNoContent());
    }

    @Test
    void removingMemberPreservesHistoricalFileAndRevokesAccess() throws Exception {
        String issuer = "https://identity.example.test";
        String owner = UUID.randomUUID().toString();
        String subject = UUID.randomUUID().toString();
        String response = mvc.perform(post("/api/organizations").with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"History Test\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID org = UUID.fromString(mapper.readTree(response).get("id").asText());
        UUID member = UUID.randomUUID();
        UUID file = UUID.randomUUID();
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?)", member, issuer, subject);
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'MEMBER')", org,
                member);
        db.update("INSERT INTO stored_file(id,organization_id,name,created_by) VALUES (?,?,?,?)", file, org,
                "historical", member);
        mvc.perform(delete("/api/organizations/" + org + "/members/" + member)
                .with(jwt().jwt(t -> t.issuer(issuer).subject(owner))))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/organizations/" + org).with(jwt().jwt(t -> t.issuer(issuer).subject(subject))))
                .andExpect(status().isNotFound());
        assertThat(db.queryForObject("SELECT count(*) FROM stored_file WHERE id=? AND created_by=?", Long.class, file,
                member)).isEqualTo(1);
        assertThat(db.queryForObject(
                "SELECT count(*) FROM audit_event WHERE organization_id=? AND resource_id=? AND event_type='MEMBERSHIP_REMOVED'",
                Long.class, org, member)).isEqualTo(1);
    }

    @Test
    void invitationRequiresVerifiedMatchingEmailAndIsSingleUse() throws Exception {
        String issuer = "https://identity.example.test", owner = UUID.randomUUID().toString(),
                guest = UUID.randomUUID().toString();
        String response = mvc.perform(post("/api/organizations").with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Invitation Test\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String org = mapper.readTree(response).get("id").asText();
        mvc.perform(
                post("/api/organizations/" + org + "/invitations").with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"guest@example.test\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated());
        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(sent.capture());
        String text = sent.getValue().getText();
        String token = text.substring(text.indexOf("#invite=") + 8);
        String body = mapper.writeValueAsString(java.util.Map.of("token", token));
        mvc.perform(post("/api/invitations/accept")
                .with(jwt().jwt(t -> t.issuer(issuer).subject(guest).claim("email", "guest@example.test")
                        .claim("email_verified", false)))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/invitations/accept")
                .with(jwt().jwt(t -> t.issuer(issuer).subject(guest).claim("email", "wrong@example.test")
                        .claim("email_verified", true)))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/invitations/accept")
                .with(jwt().jwt(t -> t.issuer(issuer).subject(guest).claim("email", "guest@example.test")
                        .claim("email_verified", true)))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isNoContent());
        mvc.perform(get("/api/organizations/" + org).with(jwt().jwt(t -> t.issuer(issuer).subject(guest))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/invitations/accept")
                .with(jwt().jwt(t -> t.issuer(issuer).subject(guest).claim("email", "guest@example.test")
                        .claim("email_verified", true)))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isNotFound());
    }

    @Test
    void revokedAndExpiredInvitationsCannotBeAccepted() throws Exception {
        String issuer = "https://identity.example.test", owner = UUID.randomUUID().toString(),
                guest = UUID.randomUUID().toString();
        String response = mvc.perform(post("/api/organizations").with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Expiry Test\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String org = mapper.readTree(response).get("id").asText();
        String revoked = mvc
                .perform(post("/api/organizations/" + org + "/invitations")
                        .with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"guest@example.test\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String expired = mvc
                .perform(post("/api/organizations/" + org + "/invitations")
                        .with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"guest@example.test\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String revokedId = mapper.readTree(revoked).get("id").asText();
        UUID expiredId = UUID.fromString(mapper.readTree(expired).get("id").asText());
        mvc.perform(delete("/api/organizations/" + org + "/invitations/" + revokedId)
                .with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))).andExpect(status().isNoContent());
        db.update(
                "UPDATE membership_invitation SET created_at=now()-interval '2 days', expires_at=now()-interval '1 day' WHERE id=?",
                expiredId);
        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail, times(2)).send(sent.capture());
        for (SimpleMailMessage message : sent.getAllValues()) {
            String text = message.getText();
            String token = text.substring(text.indexOf("#invite=") + 8);
            mvc.perform(post("/api/invitations/accept")
                    .with(jwt().jwt(t -> t.issuer(issuer).subject(guest).claim("email", "guest@example.test")
                            .claim("email_verified", true)))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(java.util.Map.of("token", token))))
                    .andExpect(status().isNotFound());
        }
    }
}
