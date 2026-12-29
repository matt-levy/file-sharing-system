package com.example.filesharing.file;

import com.example.filesharing.platform.scanning.MalwareScanner;
import com.example.filesharing.platform.storage.ObjectStorage;
import com.example.filesharing.platform.storage.OrphanObjectStorage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayOutputStream;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockMultipartFile;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;
import org.mockito.ArgumentCaptor;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@SpringBootTest(properties = { "app.files.scan-interval-ms=3600000", "app.files.scan-initial-delay-ms=3600000",
        "app.files.cleanup-initial-delay-ms=3600000", "app.files.api-enabled=true", "app.files.worker-enabled=true",
        "app.files.cleanup-enabled=true" })
@AutoConfigureMockMvc
@Transactional
@EnabledIfEnvironmentVariable(named = "RUN_POSTGRES_TESTS", matches = "true")
class FileProcessingPostgresTest {
    @Autowired
    JdbcTemplate db;
    @Autowired
    FileProcessingWorker worker;
    @Autowired
    MockMvc mvc;
    @Autowired
    DeletedVersionCleaner cleaner;
    @Autowired
    OrphanReconciler reconciler;
    @MockitoBean
    ObjectStorage storage;
    @MockitoBean
    MalwareScanner scanner;
    @MockitoBean
    OrphanObjectStorage orphanStorage;

    @BeforeEach
    void isolateQueuedFixtures() {
        db.update("UPDATE file_version SET next_attempt_at=now()+interval '1 day' WHERE scan_status='UPLOADED'");
    }

    private byte[] png() throws IOException {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return bytes.toByteArray();
    }

    private UUID uploaded() throws IOException {
        UUID org = UUID.randomUUID(), user = UUID.randomUUID(), file = UUID.randomUUID(), version = UUID.randomUUID();
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?)", user, "https://example.test",
                user.toString());
        db.update("INSERT INTO organization(id,name) VALUES (?,?)", org, "Processing test");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'OWNER')", org,
                user);
        db.update("INSERT INTO stored_file(id,organization_id,name,created_by) VALUES (?,?,?,?)", file, org, "test.pdf",
                user);
        db.update(
                "INSERT INTO file_version(id,organization_id,file_id,version_number,object_key,size_bytes,media_type,scan_status,uploaded_by,storage_version_id) VALUES (?,?,?,1,?,?,'application/octet-stream','UPLOADED',?,?)",
                version, org, file, version.toString(), png().length, user, "immutable-version");
        return version;
    }

    private String scanStatus(UUID id) {
        return db.queryForObject("SELECT scan_status FROM file_version WHERE id=?", String.class, id);
    }

    @Test
    void favoritesArePersonalTenantScopedAndHiddenAfterDeletion() throws Exception {
        UUID org=UUID.randomUUID(), otherOrg=UUID.randomUUID(), first=UUID.randomUUID(), second=UUID.randomUUID(), outsider=UUID.randomUUID();
        UUID file=UUID.randomUUID(), otherFile=UUID.randomUUID();
        String issuer="https://example.test", a=UUID.randomUUID().toString(), b=UUID.randomUUID().toString(), c=UUID.randomUUID().toString();
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?),(?,?,?),(?,?,?)",first,issuer,a,second,issuer,b,outsider,issuer,c);
        db.update("INSERT INTO organization(id,name) VALUES (?,?),(?,?)",org,"Favorites",otherOrg,"Other");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'MEMBER'),(?,?,'MEMBER'),(?,?,'OWNER')",org,first,org,second,otherOrg,outsider);
        db.update("INSERT INTO stored_file(id,organization_id,name,created_by) VALUES (?,?,?,?),(?,?,?,?)",file,org,"test.png",first,otherFile,otherOrg,"other.png",outsider);
        String base="/api/organizations/"+org+"/files", endpoint=base+"/"+file+"/favorite";
        mvc.perform(put(endpoint).with(jwt().jwt(t -> t.issuer(issuer).subject(a)))).andExpect(status().isNoContent());
        mvc.perform(put(endpoint).with(jwt().jwt(t -> t.issuer(issuer).subject(a)))).andExpect(status().isNoContent());
        mvc.perform(get(base).with(jwt().jwt(t -> t.issuer(issuer).subject(a)))).andExpect(status().isOk()).andExpect(jsonPath("$[0].favorited").value(true));
        mvc.perform(get(base).with(jwt().jwt(t -> t.issuer(issuer).subject(b)))).andExpect(status().isOk()).andExpect(jsonPath("$[0].favorited").value(false));
        mvc.perform(get(base+"/favorites").with(jwt().jwt(t -> t.issuer(issuer).subject(a)))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get(base+"/favorites").with(jwt().jwt(t -> t.issuer(issuer).subject(b)))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(put(endpoint).with(jwt().jwt(t -> t.issuer(issuer).subject(c)))).andExpect(status().isNotFound());
        mvc.perform(put(base+"/"+otherFile+"/favorite").with(jwt().jwt(t -> t.issuer(issuer).subject(a)))).andExpect(status().isNotFound());
        mvc.perform(delete(endpoint).with(jwt().jwt(t -> t.issuer(issuer).subject(b)))).andExpect(status().isNoContent());
        mvc.perform(get(base+"/favorites").with(jwt().jwt(t -> t.issuer(issuer).subject(a)))).andExpect(jsonPath("$.length()").value(1));
        db.update("UPDATE stored_file SET deleted_at=now() WHERE id=?",file);
        mvc.perform(get(base+"/favorites").with(jwt().jwt(t -> t.issuer(issuer).subject(a)))).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void onlyAuthorizedUsersCanRetryFailedStoredVersionsAndRejectedVersionsStayBlocked() throws Exception {
        UUID version=uploaded();
        UUID org=db.queryForObject("SELECT organization_id FROM file_version WHERE id=?",UUID.class,version);
        UUID file=db.queryForObject("SELECT file_id FROM file_version WHERE id=?",UUID.class,version);
        String subject=db.queryForObject("SELECT u.subject FROM app_user u JOIN file_version v ON v.uploaded_by=u.id WHERE v.id=?",String.class,version);
        String path="/api/organizations/"+org+"/files/"+file+"/versions/"+version+"/retry";
        db.update("UPDATE file_version SET scan_status='FAILED',scan_attempts=3 WHERE id=?",version);
        mvc.perform(post(path).with(jwt().jwt(t -> t.issuer("https://example.test").subject("outsider")))).andExpect(status().isNotFound());
        mvc.perform(post(path).with(jwt().jwt(t -> t.issuer("https://example.test").subject(subject)))).andExpect(status().isAccepted());
        assertThat(scanStatus(version)).isEqualTo("UPLOADED");
        assertThat(db.queryForObject("SELECT scan_attempts FROM file_version WHERE id=?",Integer.class,version)).isZero();
        mvc.perform(post(path).with(jwt().jwt(t -> t.issuer("https://example.test").subject(subject)))).andExpect(status().isConflict());
        db.update("UPDATE file_version SET scan_status='REJECTED' WHERE id=?",version);
        mvc.perform(post(path).with(jwt().jwt(t -> t.issuer("https://example.test").subject(subject)))).andExpect(status().isConflict());
        assertThat(scanStatus(version)).isEqualTo("REJECTED");
    }

    @Test
    void foldersAndMovesAreTenantScopedAndPreserveFileVersions() throws Exception {
        UUID org=UUID.randomUUID(), otherOrg=UUID.randomUUID(), user=UUID.randomUUID(), otherUser=UUID.randomUUID();
        String issuer="https://example.test", subject=UUID.randomUUID().toString(), other=UUID.randomUUID().toString();
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?),(?,?,?)",user,issuer,subject,otherUser,issuer,other);
        db.update("INSERT INTO organization(id,name) VALUES (?,?),(?,?)",org,"Folder test",otherOrg,"Other organization");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'MEMBER'),(?,?,'OWNER')",org,user,otherOrg,otherUser);
        String base="/api/organizations/"+org;
        String folderJson=mvc.perform(post(base+"/folders").with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))
                .contentType("application/json").content("{\"name\":\"Projects\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String folder=new com.fasterxml.jackson.databind.ObjectMapper().readTree(folderJson).get("id").asText();
        mvc.perform(post(base+"/folders").with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))
                .contentType("application/json").content("{\"name\":\"Subfolder\",\"parentId\":\""+folder+"\"}"))
                .andExpect(status().isCreated());
        mvc.perform(get(base+"/folders").with(jwt().jwt(t -> t.issuer(issuer).subject(other))))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/organizations/"+otherOrg+"/folders").with(jwt().jwt(t -> t.issuer(issuer).subject(other)))
                .contentType("application/json").content("{\"name\":\"Forbidden\",\"parentId\":\""+folder+"\"}"))
                .andExpect(status().isNotFound());
        when(storage.put(any(String.class),any(),anyLong(),any()))
                .thenAnswer(inv -> new ObjectStorage.StoredObject(inv.getArgument(0),"immutable"));
        mvc.perform(multipart("/api/organizations/"+otherOrg+"/files?folderId="+folder)
                .file(new MockMultipartFile("file","forbidden.png","image/png",png()))
                .with(jwt().jwt(t -> t.issuer(issuer).subject(other))))
                .andExpect(status().isNotFound());
        mvc.perform(multipart(base+"/files?folderId="+folder)
                .file(new MockMultipartFile("file","in-folder.png","image/png",png()))
                .with(jwt().jwt(t -> t.issuer(issuer).subject(subject))))
                .andExpect(status().isAccepted());
        String uploaded=mvc.perform(multipart(base+"/files").file(new MockMultipartFile("file","report.png","image/png",png()))
                .with(jwt().jwt(t -> t.issuer(issuer).subject(subject))))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String file=new com.fasterxml.jackson.databind.ObjectMapper().readTree(uploaded).get("fileId").asText();
        mvc.perform(put(base+"/files/"+file+"/folder").with(jwt().jwt(t -> t.issuer(issuer).subject(other)))
                .contentType("application/json").content("{\"folderId\":\""+folder+"\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(put(base+"/files/"+file+"/folder").with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))
                .contentType("application/json").content("{\"folderId\":\""+folder+"\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get(base+"/files?folder=root").with(jwt().jwt(t -> t.issuer(issuer).subject(subject))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(base+"/files?folder="+folder).with(jwt().jwt(t -> t.issuer(issuer).subject(subject))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get(base+"/files/"+file+"/versions").with(jwt().jwt(t -> t.issuer(issuer).subject(subject))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void folderDeletionAndReparentingPreserveIsolationAndHistory() throws Exception {
        UUID org=UUID.randomUUID(), otherOrg=UUID.randomUUID(), user=UUID.randomUUID(), otherUser=UUID.randomUUID();
        UUID parent=UUID.randomUUID(), child=UUID.randomUUID(), target=UUID.randomUUID(), otherFolder=UUID.randomUUID(), file=UUID.randomUUID();
        String issuer="https://example.test", subject=UUID.randomUUID().toString(), other=UUID.randomUUID().toString();
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?),(?,?,?)",user,issuer,subject,otherUser,issuer,other);
        db.update("INSERT INTO organization(id,name) VALUES (?,?),(?,?)",org,"Folder test",otherOrg,"Other org");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'OWNER'),(?,?,'OWNER')",org,user,otherOrg,otherUser);
        db.update("INSERT INTO file_folder(id,organization_id,name,created_by) VALUES (?,?,?,?),(?,?,?,?),(?,?,?,?)",
                parent,org,"Parent",user,target,org,"Target",user,otherFolder,otherOrg,"Other",otherUser);
        db.update("INSERT INTO file_folder(id,organization_id,parent_id,name,created_by) VALUES (?,?,?,?,?)",child,org,parent,"Child",user);
        String base="/api/organizations/"+org+"/folders/";
        mvc.perform(delete(base+parent).with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))).andExpect(status().isConflict());
        mvc.perform(put(base+parent+"/parent").with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))
                .contentType("application/json").content("{\"parentId\":\""+child+"\"}")).andExpect(status().isConflict());
        mvc.perform(put(base+child+"/parent").with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))
                .contentType("application/json").content("{\"parentId\":\""+otherFolder+"\"}")).andExpect(status().isNotFound());
        mvc.perform(delete(base+child).with(jwt().jwt(t -> t.issuer(issuer).subject(other)))).andExpect(status().isNotFound());
        mvc.perform(put(base+child+"/parent").with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))
                .contentType("application/json").content("{\"parentId\":\""+target+"\"}")).andExpect(status().isNoContent());
        db.update("INSERT INTO stored_file(id,organization_id,name,created_by,folder_id) VALUES (?,?,?,?,?)",file,org,"report.png",user,child);
        mvc.perform(delete(base+child).with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))).andExpect(status().isConflict());
        db.update("UPDATE stored_file SET deleted_at=now() WHERE id=?",file);
        mvc.perform(delete(base+child).with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))).andExpect(status().isNoContent());
        assertThat(db.queryForObject("SELECT folder_id FROM stored_file WHERE id=?",UUID.class,file)).isEqualTo(child);
        assertThat(db.queryForObject("SELECT deleted_at IS NOT NULL FROM file_folder WHERE id=?",Boolean.class,child)).isTrue();
        mvc.perform(post("/api/organizations/"+org+"/folders").with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))
                .contentType("application/json").content("{\"name\":\"Child\",\"parentId\":\""+target+"\"}"))
                .andExpect(status().isCreated());
    }

    @Test
    void renameSortAndQuotaEnforceTenantPermissions() throws Exception {
        UUID org=UUID.randomUUID(), user=UUID.randomUUID(), other=UUID.randomUUID(), folder=UUID.randomUUID(), duplicate=UUID.randomUUID();
        String issuer="https://example.test", subject=UUID.randomUUID().toString(), outsider=UUID.randomUUID().toString();
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?),(?,?,?)",user,issuer,subject,other,issuer,outsider);
        db.update("INSERT INTO organization(id,name,storage_quota_bytes) VALUES (?,?,?)",org,"Test",1000);
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'MEMBER')",org,user);
        db.update("INSERT INTO file_folder(id,organization_id,name,created_by) VALUES (?,?,?,?),(?,?,?,?)",folder,org,"First",user,duplicate,org,"Existing",user);
        String base="/api/organizations/"+org;
        mvc.perform(put(base+"/folders/"+folder+"/name").with(jwt().jwt(t -> t.issuer(issuer).subject(outsider)))
                .contentType("application/json").content("{\"name\":\"Changed\"}")).andExpect(status().isNotFound());
        mvc.perform(put(base+"/folders/"+folder+"/name").with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))
                .contentType("application/json").content("{\"name\":\"Existing\"}")).andExpect(status().isConflict());
        mvc.perform(put(base+"/folders/"+folder+"/name").with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))
                .contentType("application/json").content("{\"name\":\"  Changed  \"}")).andExpect(status().isNoContent());
        assertThat(db.queryForObject("SELECT name FROM file_folder WHERE id=?",String.class,folder)).isEqualTo("Changed");
        assertThat(db.queryForObject("SELECT count(*) FROM audit_event WHERE organization_id=? AND resource_id=? AND event_type='FOLDER_RENAMED'",Integer.class,org,folder)).isEqualTo(1);
        db.update("INSERT INTO stored_file(id,organization_id,name,created_by) VALUES (?,?,?,?),(?,?,?,?)",UUID.randomUUID(),org,"zeta.png",user,UUID.randomUUID(),org,"alpha.png",user);
        mvc.perform(get(base+"/files?sort=name").with(jwt().jwt(t -> t.issuer(issuer).subject(subject))))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("alpha.png"));
        mvc.perform(get(base+"/files?sort=invalid").with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))).andExpect(status().isBadRequest());
        mvc.perform(get(base+"/files/quota").with(jwt().jwt(t -> t.issuer(issuer).subject(subject))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.quotaBytes").value(1000)).andExpect(jsonPath("$.usedBytes").value(0));
        mvc.perform(get(base+"/files/quota").with(jwt().jwt(t -> t.issuer(issuer).subject(outsider)))).andExpect(status().isNotFound());
    }

    @Test
    void cleanScannedObjectBecomesAvailable() throws Exception {
        UUID id = uploaded();
        when(storage.read(any())).thenAnswer(inv -> new ByteArrayInputStream(png()));
        when(scanner.scan(any(), anyLong())).thenReturn(MalwareScanner.Result.CLEAN);
        worker.processNext();
        assertThat(scanStatus(id)).isEqualTo("AVAILABLE");
        var reads = ArgumentCaptor.forClass(ObjectStorage.StoredObject.class);
        verify(storage, times(2)).read(reads.capture());
        assertThat(reads.getAllValues()).containsExactly(
                new ObjectStorage.StoredObject(id.toString(), "immutable-version"),
                new ObjectStorage.StoredObject(id.toString(), "immutable-version"));
    }

    @Test
    void validPdfMustBeScannedBeforeBecomingAvailable() throws Exception {
        byte[] pdf;
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream()) {
            document.addPage(new PDPage());
            document.save(output);
            pdf = output.toByteArray();
        }
        UUID id = uploaded();
        db.update("UPDATE file_version SET size_bytes=? WHERE id=?", pdf.length, id);
        when(storage.read(any())).thenAnswer(inv -> new ByteArrayInputStream(pdf));
        when(scanner.scan(any(), anyLong())).thenReturn(MalwareScanner.Result.CLEAN);
        worker.processNext();
        assertThat(scanStatus(id)).isEqualTo("AVAILABLE");
        assertThat(db.queryForObject("SELECT media_type FROM file_version WHERE id=?", String.class, id))
                .isEqualTo("application/pdf");
        verify(scanner).scan(any(), org.mockito.ArgumentMatchers.eq((long) pdf.length));
    }

    @Test
    void malformedPdfNeverBecomesAvailable() throws Exception {
        byte[] pdf = "%PDF-1.7\nnot a valid PDF\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        UUID id = uploaded();
        db.update("UPDATE file_version SET size_bytes=? WHERE id=?", pdf.length, id);
        when(storage.read(any())).thenAnswer(inv -> new ByteArrayInputStream(pdf));
        worker.processNext();
        assertThat(scanStatus(id)).isEqualTo("REJECTED");
        assertThat(db.queryForObject("SELECT processing_reason FROM file_version WHERE id=?",String.class,id)).isEqualTo("UNSUPPORTED_CONTENT");
    }

    @Test
    void scannerFailureNeverMakesObjectAvailable() throws Exception {
        UUID id = uploaded();
        when(storage.read(any())).thenAnswer(inv -> new ByteArrayInputStream(png()));
        when(scanner.scan(any(), anyLong())).thenThrow(new IOException("unavailable"));
        worker.processNext();
        assertThat(scanStatus(id)).isEqualTo("UPLOADED");
        assertThat(db.queryForObject("SELECT processing_reason FROM file_version WHERE id=?",String.class,id)).isEqualTo("PROCESSING_ERROR");
        db.update(
                "UPDATE file_version SET scan_attempts=3, scan_status='SCANNING', lease_id=?, lease_expires_at=now()-interval '1 second' WHERE id=?",
                UUID.randomUUID(), id);
        worker.processNext();
        assertThat(scanStatus(id)).isEqualTo("FAILED");
    }

    @Test
    void staleOrUnavailableScannerCannotMakeVersionAvailable() throws Exception {
        UUID id = uploaded();
        when(storage.read(any())).thenAnswer(inv -> new ByteArrayInputStream(png()));
        when(scanner.scan(any(), anyLong())).thenReturn(MalwareScanner.Result.CLEAN);
        doNothing().doThrow(new IOException("signatures became stale")).when(scanner).assertReady();
        worker.processNext();
        assertThat(scanStatus(id)).isEqualTo("UPLOADED");
    }

    @Test
    void expiredLeaseCanBeRecoveredWithoutTrustingOldWorker() throws Exception {
        UUID id = uploaded();
        UUID staleLease = UUID.randomUUID();
        db.update(
                "UPDATE file_version SET scan_attempts=1,scan_status='SCANNING',lease_id=?,lease_expires_at=now()-interval '1 second' WHERE id=?",
                staleLease, id);
        when(storage.read(any())).thenAnswer(inv -> new ByteArrayInputStream(png()));
        when(scanner.scan(any(), anyLong())).thenReturn(MalwareScanner.Result.CLEAN);
        worker.processNext();
        assertThat(scanStatus(id)).isEqualTo("AVAILABLE");
        assertThat(db.update(
                "UPDATE file_version SET scan_status='FAILED' WHERE id=? AND lease_id=? AND scan_status='SCANNING'", id,
                staleLease)).isZero();
    }

    @Test
    void unsupportedContentIsRejected() throws Exception {
        UUID id = uploaded();
        byte[] invalid = new byte[png().length];
        when(storage.read(any())).thenAnswer(inv -> new ByteArrayInputStream(invalid));
        worker.processNext();
        assertThat(scanStatus(id)).isEqualTo("REJECTED");
    }

    @Test
    void infectedContentIsRejected() throws Exception {
        UUID id = uploaded();
        when(storage.read(any())).thenAnswer(inv -> new ByteArrayInputStream(png()));
        when(scanner.scan(any(), anyLong())).thenReturn(MalwareScanner.Result.INFECTED);
        worker.processNext();
        assertThat(scanStatus(id)).isEqualTo("REJECTED");
        assertThat(db.queryForObject("SELECT processing_reason FROM file_version WHERE id=?",String.class,id)).isEqualTo("MALWARE_DETECTED");
    }

    @Test
    void uploadScanAndDownloadAreTenantScoped() throws Exception {
        UUID org = UUID.randomUUID(), user = UUID.randomUUID();
        String subject = UUID.randomUUID().toString();
        String issuer = "https://example.test";
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?)", user, issuer, subject);
        db.update("INSERT INTO organization(id,name) VALUES (?,?)", org, "Files test");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'MEMBER')", org,
                user);
        when(storage.put(any(String.class), any(), anyLong(), any()))
                .thenAnswer(inv -> new ObjectStorage.StoredObject(inv.getArgument(0), "version-1"));
        when(storage.read(any())).thenAnswer(inv -> new ByteArrayInputStream(png()));
        when(scanner.scan(any(), anyLong())).thenReturn(MalwareScanner.Result.CLEAN);
        MockMultipartFile data = new MockMultipartFile("file", "report.png", "image/png", png());
        String response = mvc
                .perform(multipart("/api/organizations/" + org + "/files").file(data)
                        .with(jwt().jwt(t -> t.issuer(issuer).subject(subject))))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response);
        String file = json.get("fileId").asText(), version = json.get("versionId").asText();
        String url = "/api/organizations/" + org + "/files/" + file + "/versions/" + version + "/download";
        mvc.perform(get(url).with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))).andExpect(status().isNotFound());
        worker.processNext();
        mvc.perform(get(url).with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))).andExpect(status().isOk());
        mvc.perform(get(url).with(jwt().jwt(t -> t.issuer(issuer).subject("outsider"))))
                .andExpect(status().isNotFound());
        UUID otherOrg = UUID.randomUUID(), otherUser = UUID.randomUUID();
        String otherSubject = UUID.randomUUID().toString();
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?)", otherUser, issuer, otherSubject);
        db.update("INSERT INTO organization(id,name) VALUES (?,?)", otherOrg, "Other tenant");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'OWNER')",
                otherOrg, otherUser);
        mvc.perform(get("/api/organizations/" + otherOrg + "/files/" + file + "/versions/" + version + "/download")
                .with(jwt().jwt(t -> t.issuer(issuer).subject(otherSubject)))).andExpect(status().isNotFound());
        mvc.perform(delete("/api/organizations/" + org + "/files/" + file)
                .with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))).andExpect(status().isNoContent());
        mvc.perform(get(url).with(jwt().jwt(t -> t.issuer(issuer).subject(subject)))).andExpect(status().isNotFound());
    }

    @Test
    void quotaAndEmptyUploadAreEnforced() throws Exception {
        UUID org = UUID.randomUUID(), user = UUID.randomUUID();
        String subject = UUID.randomUUID().toString();
        String issuer = "https://example.test";
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?)", user, issuer, subject);
        db.update("INSERT INTO organization(id,name,storage_quota_bytes) VALUES (?,?,?)", org, "Small quota", 4);
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'MEMBER')", org,
                user);
        MockMultipartFile tooLarge = new MockMultipartFile("file", "report.pdf", "application/pdf",
                "%PDF-test".getBytes(StandardCharsets.US_ASCII));
        mvc.perform(multipart("/api/organizations/" + org + "/files").file(tooLarge)
                .with(jwt().jwt(t -> t.issuer(issuer).subject(subject))))
                .andExpect(status().isPayloadTooLarge());
        MockMultipartFile empty = new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0]);
        mvc.perform(multipart("/api/organizations/" + org + "/files").file(empty)
                .with(jwt().jwt(t -> t.issuer(issuer).subject(subject))))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test
    void deletedVersionCleanupRetriesAndOnlyReclaimsQuotaAfterSuccess() throws Exception {
        UUID version = uploaded();
        UUID file = db.queryForObject("SELECT file_id FROM file_version WHERE id=?", UUID.class, version);
        db.update("UPDATE stored_file SET deleted_at='1970-01-01' WHERE id=?", file);
        doThrow(new IllegalStateException("storage unavailable")).doNothing().when(storage).delete(any());
        cleaner.cleanOne();
        assertThat(db.queryForObject("SELECT purged_at IS NULL FROM file_version WHERE id=?", Boolean.class, version))
                .isTrue();
        cleaner.cleanOne();
        assertThat(
                db.queryForObject("SELECT purged_at IS NOT NULL FROM file_version WHERE id=?", Boolean.class, version))
                .isTrue();
        assertThat(db.queryForObject("SELECT count(*) FROM audit_event WHERE resource_id=?", Long.class, version))
                .isEqualTo(0);
    }

    @Test
    void cleanupDoesNotDeleteAnActivelyScanningVersion() throws Exception {
        UUID version = uploaded();
        UUID file = db.queryForObject("SELECT file_id FROM file_version WHERE id=?", UUID.class, version);
        db.update("UPDATE stored_file SET deleted_at='1970-01-01' WHERE id=?", file);
        db.update(
                "UPDATE file_version SET scan_status='SCANNING',lease_id=?,lease_expires_at=now()+interval '5 minutes' WHERE id=?",
                UUID.randomUUID(), version);
        cleaner.cleanOne();
        verify(storage, never()).delete(new ObjectStorage.StoredObject(version.toString(), "immutable-version"));
        assertThat(db.queryForObject("SELECT purged_at IS NULL FROM file_version WHERE id=?", Boolean.class, version))
                .isTrue();
    }

    @Test
    void expiredDeletedScanIsRecoveredAndPurged() throws Exception {
        UUID version=uploaded();
        UUID file=db.queryForObject("SELECT file_id FROM file_version WHERE id=?",UUID.class,version);
        db.update("UPDATE stored_file SET deleted_at='1970-01-01' WHERE id=?",file);
        db.update("UPDATE file_version SET scan_status='SCANNING',lease_id=?,lease_expires_at=now()-interval '1 minute' WHERE id=?",UUID.randomUUID(),version);
        cleaner.cleanOne();
        assertThat(scanStatus(version)).isEqualTo("FAILED");
        assertThat(db.queryForObject("SELECT purged_at IS NOT NULL FROM file_version WHERE id=?",Boolean.class,version)).isTrue();
        verify(storage).delete(new ObjectStorage.StoredObject(version.toString(),"immutable-version"));
    }

    @Test
    void orphanCleanupRetriesAndReleasesQuotaOnlyAfterConfirmation() throws Exception {
        UUID version=uploaded();
        UUID org=db.queryForObject("SELECT organization_id FROM file_version WHERE id=?",UUID.class,version);
        db.update("UPDATE file_version SET scan_status='FAILED',storage_version_id=NULL,updated_at='1970-01-01' WHERE id=?",version);
        doThrow(new IllegalStateException("unavailable")).doNothing().when(orphanStorage).deleteAllVersionsOfExactKey(version.toString());
        reconciler.reconcileOne();
        assertThat(db.queryForObject("SELECT purged_at IS NULL FROM file_version WHERE id=?",Boolean.class,version)).isTrue();
        assertThat(db.queryForObject("SELECT COALESCE(sum(size_bytes),0) FROM file_version WHERE organization_id=? AND purged_at IS NULL",Long.class,org)).isPositive();
        reconciler.reconcileOne();
        assertThat(db.queryForObject("SELECT purged_at IS NOT NULL FROM file_version WHERE id=?",Boolean.class,version)).isTrue();
        assertThat(db.queryForObject("SELECT COALESCE(sum(size_bytes),0) FROM file_version WHERE organization_id=? AND purged_at IS NULL",Long.class,org)).isZero();
        verify(orphanStorage,times(2)).deleteAllVersionsOfExactKey(version.toString());
    }
}
