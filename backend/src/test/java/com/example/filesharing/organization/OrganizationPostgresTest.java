package com.example.filesharing.organization;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import com.example.filesharing.platform.mail.InvitationDeliveryWorker;
import org.junit.jupiter.api.BeforeEach;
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
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doNothing;
import static org.mockito.ArgumentMatchers.any;

@SpringBootTest(properties = {"management.health.mail.enabled=false", "app.invitation.delivery-initial-delay-ms=3600000"})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "RUN_POSTGRES_TESTS", matches = "true")
class OrganizationPostgresTest {
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    JdbcTemplate db;
    @Autowired InvitationDeliveryWorker deliveryWorker;
    @MockitoBean
    JavaMailSender mail;

    @BeforeEach
    void isolateDeliveryQueue() { db.update("UPDATE invitation_delivery SET next_attempt_at=now()+interval '1 day' WHERE status='PENDING'"); }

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
        deliveryWorker.processNext();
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
        deliveryWorker.processNext();
        String expired = mvc
                .perform(post("/api/organizations/" + org + "/invitations")
                        .with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"guest@example.test\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        deliveryWorker.processNext();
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

    @Test
    void deliveryRetriesAfterMailFailureAndRecoversExpiredLease() throws Exception {
        String issuer="https://identity.example.test", owner=UUID.randomUUID().toString();
        String response=mvc.perform(post("/api/organizations").with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Delivery Test\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String org=mapper.readTree(response).get("id").asText();
        String invitation=mvc.perform(post("/api/organizations/"+org+"/invitations").with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"delivery@example.test\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID id=UUID.fromString(mapper.readTree(invitation).get("id").asText());
        assertThat(mapper.readTree(invitation).get("deliveryStatus").asText()).isEqualTo("PENDING");
        doThrow(new org.springframework.mail.MailSendException("unavailable")).doNothing().when(mail).send(any(SimpleMailMessage.class));
        deliveryWorker.processNext();
        assertThat(db.queryForObject("SELECT status FROM invitation_delivery WHERE invitation_id=?",String.class,id)).isEqualTo("PENDING");
        byte[] firstHash=db.queryForObject("SELECT token_hash FROM membership_invitation WHERE id=?",byte[].class,id);
        db.update("UPDATE invitation_delivery SET status='SENDING',lease_id=?,lease_expires_at=now()-interval '1 second' WHERE invitation_id=?",UUID.randomUUID(),id);
        deliveryWorker.processNext();
        assertThat(db.queryForObject("SELECT status FROM invitation_delivery WHERE invitation_id=?",String.class,id)).isEqualTo("SENT");
        assertThat(db.queryForObject("SELECT token_hash FROM membership_invitation WHERE id=?",byte[].class,id)).isNotEqualTo(firstHash);
        verify(mail,times(2)).send(any(SimpleMailMessage.class));
    }

    @Test
    void revokedQueuedInvitationIsNotDelivered() throws Exception {
        String issuer="https://identity.example.test", owner=UUID.randomUUID().toString();
        String response=mvc.perform(post("/api/organizations").with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Revoked delivery\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String org=mapper.readTree(response).get("id").asText();
        String invitation=mvc.perform(post("/api/organizations/"+org+"/invitations").with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"delivery@example.test\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID id=UUID.fromString(mapper.readTree(invitation).get("id").asText());
        mvc.perform(delete("/api/organizations/"+org+"/invitations/"+id).with(jwt().jwt(t -> t.issuer(issuer).subject(owner))))
                .andExpect(status().isNoContent());
        deliveryWorker.processNext();
        assertThat(db.queryForObject("SELECT status FROM invitation_delivery WHERE invitation_id=?",String.class,id)).isEqualTo("CANCELLED");
        verify(mail,times(0)).send(any(SimpleMailMessage.class));
    }

    @Test
    void exhaustedDeliveryCanBeRetriedOnlyByAuthorizedManager() throws Exception {
        String issuer="https://identity.example.test", owner=UUID.randomUUID().toString(), outsider=UUID.randomUUID().toString();
        String response=mvc.perform(post("/api/organizations").with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Retry Test\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String org=mapper.readTree(response).get("id").asText();
        String invitation=mvc.perform(post("/api/organizations/"+org+"/invitations").with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"retry@example.test\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID id=UUID.fromString(mapper.readTree(invitation).get("id").asText());
        doThrow(new org.springframework.mail.MailSendException("unavailable")).when(mail).send(any(SimpleMailMessage.class));
        for (int attempt=0;attempt<5;attempt++) {
            db.update("UPDATE invitation_delivery SET next_attempt_at=now() WHERE invitation_id=?",id);
            deliveryWorker.processNext();
        }
        assertThat(db.queryForObject("SELECT status FROM invitation_delivery WHERE invitation_id=?",String.class,id)).isEqualTo("FAILED");
        String path="/api/organizations/"+org+"/invitations/"+id+"/retry";
        mvc.perform(post(path).with(jwt().jwt(t -> t.issuer(issuer).subject(outsider)))).andExpect(status().isNotFound());
        mvc.perform(post(path).with(jwt().jwt(t -> t.issuer(issuer).subject(owner)))).andExpect(status().isNoContent());
        assertThat(db.queryForObject("SELECT status FROM invitation_delivery WHERE invitation_id=?",String.class,id)).isEqualTo("PENDING");
        assertThat(db.queryForObject("SELECT attempts FROM invitation_delivery WHERE invitation_id=?",Integer.class,id)).isZero();
    }
}
