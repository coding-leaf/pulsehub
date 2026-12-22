package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.result.UpdateResult;
import com.pulsehub.api.api.dto.AdminAuditLogItem;
import com.pulsehub.api.api.dto.AdminAuditLogPageResponse;
import com.pulsehub.api.api.dto.AdminEventBlockPayload;
import com.pulsehub.api.api.dto.AdminEventBlockRequest;
import com.pulsehub.api.api.dto.AdminUserItem;
import com.pulsehub.api.api.dto.AdminUserPageResponse;
import com.pulsehub.api.api.dto.AdminUserPatchRequest;
import com.pulsehub.api.api.dto.AdminUserRevokeSessionsPayload;
import com.pulsehub.api.api.dto.AdminUserRevokeSessionsRequest;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.OpsCommandPublisher;
import com.pulsehub.api.messaging.OpsCommandPublisher.PublishedOpsCommand;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthSessionService;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class AdminGovernanceAndAuditTest {

    private MongoTemplate mongoTemplate;
    private UserRepository userRepository;
    private RadarRuleRepository radarRuleRepository;
    private AuthSessionService authSessionService;
    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private OpsCommandPublisher opsCommandPublisher;
    private AdminAuditLogService auditLogService;
    private AdminGovernanceService governanceService;

    private final AuthenticatedUser adminPrincipal =
            new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro", 1L);
    private final AdminGovernanceService.AdminActor adminActor =
            new AdminGovernanceService.AdminActor(adminPrincipal, "198.51.100.1", "tr_gov_1");

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        mongoTemplate = mock(MongoTemplate.class);
        userRepository = mock(UserRepository.class);
        radarRuleRepository = mock(RadarRuleRepository.class);
        authSessionService = mock(AuthSessionService.class);
        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        opsCommandPublisher = mock(OpsCommandPublisher.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        auditLogService = new AdminAuditLogService(mongoTemplate);
        governanceService = new AdminGovernanceService(
                mongoTemplate,
                userRepository,
                radarRuleRepository,
                authSessionService,
                redisTemplate,
                opsCommandPublisher,
                auditLogService
        );
    }

    @Test
    void blockEventUpdatesAllThreeCollectionsBumpsCachePublishesOpsAndAuditsWithoutTitleLeakage() {
        Document clusterDoc = new Document()
                .append("cluster_id", "evt_block_1")
                .append("channel_key", "ai_tech")
                .append("representative_title", "TOP_SECRET_BLOCKED_TITLE")
                .append("safety_status", "passed");
        Document eventDoc = new Document()
                .append("event_id", "evt_block_1")
                .append("cluster_id", "evt_block_1")
                .append("channel_key", "ai_tech")
                .append("title", "TOP_SECRET_BLOCKED_TITLE")
                .append("safety_status", "passed");

        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("event_clusters"))).thenReturn(clusterDoc);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("events"))).thenReturn(eventDoc);
        when(mongoTemplate.updateMulti(any(Query.class), any(Update.class), eq("event_clusters")))
                .thenReturn(UpdateResult.acknowledged(1L, 1L, null));
        when(mongoTemplate.updateMulti(any(Query.class), any(Update.class), eq("events")))
                .thenReturn(UpdateResult.acknowledged(1L, 1L, null));
        when(mongoTemplate.updateMulti(any(Query.class), any(Update.class), eq("raw_articles")))
                .thenReturn(UpdateResult.acknowledged(4L, 4L, null));
        when(opsCommandPublisher.publishContentBlockSync("evt_block_1", "sensitive_topic", "usr_admin", "tr_gov_1"))
                .thenReturn(new PublishedOpsCommand("cmd_blk_001", OpsCommandPublisher.EVENT_CONTENT_BLOCK_SYNC,
                        "evt_block_1", RecordId.of("1732548000-0")));

        AdminEventBlockPayload result = governanceService.blockEvent(
                "evt_block_1",
                new AdminEventBlockRequest("sensitive_topic", "compliance review"),
                adminActor
        );

        assertThat(result.eventId()).isEqualTo("evt_block_1");
        assertThat(result.clusterId()).isEqualTo("evt_block_1");
        assertThat(result.safetyStatus()).isEqualTo("blocked");
        assertThat(result.safetyReason()).isEqualTo("sensitive_topic");
        assertThat(result.articlesBlocked()).isEqualTo(4L);
        assertThat(result.qdrantSyncQueued()).isTrue();
        assertThat(result.commandId()).isEqualTo("cmd_blk_001");
        assertThat(result.alreadyBlocked()).isFalse();

        verify(mongoTemplate).updateMulti(any(Query.class), any(Update.class), eq("event_clusters"));
        verify(mongoTemplate).updateMulti(any(Query.class), any(Update.class), eq("events"));
        verify(mongoTemplate).updateMulti(any(Query.class), any(Update.class), eq("raw_articles"));

        // Cache invalidated via version INCR + 24h TTL (never KEYS *)
        verify(valueOps).increment(StreamTopics.CACHE_EVENTS_VER_PREFIX + "all");
        verify(redisTemplate).expire(StreamTopics.CACHE_EVENTS_VER_PREFIX + "all", Duration.ofHours(24));
        verify(valueOps).increment(StreamTopics.CACHE_EVENTS_VER_PREFIX + "ai_tech");
        verify(redisTemplate).expire(StreamTopics.CACHE_EVENTS_VER_PREFIX + "ai_tech", Duration.ofHours(24));
        verify(redisTemplate, never()).keys(anyString());

        verify(opsCommandPublisher).publishContentBlockSync("evt_block_1", "sensitive_topic", "usr_admin", "tr_gov_1");

        ArgumentCaptor<Document> auditCaptor = ArgumentCaptor.forClass(Document.class);
        verify(mongoTemplate).insert(auditCaptor.capture(), eq("admin_audit_logs"));
        Document auditDoc = auditCaptor.getValue();
        assertThat(auditDoc.getString("action")).isEqualTo("event.block");
        assertThat(auditDoc.getString("target_type")).isEqualTo("event");
        assertThat(auditDoc.getString("target_id")).isEqualTo("evt_block_1");
        assertThat(auditDoc.getString("schema_version")).isEqualTo("1.0");
        assertThat(auditDoc.get("created_at")).isInstanceOf(Date.class);
        assertThat(auditDoc.toJson()).doesNotContain("TOP_SECRET_BLOCKED_TITLE");
    }

    @Test
    void blockEventValidatesReasonHandlesMissing404AndAlreadyBlockedIdempotently() {
        assertThatThrownBy(() -> governanceService.blockEvent(
                "evt_1", new AdminEventBlockRequest("not_a_real_reason", null), adminActor
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("event_clusters"))).thenReturn(null);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("events"))).thenReturn(null);
        assertThatThrownBy(() -> governanceService.blockEvent("evt_missing", null, adminActor))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.EVENT_NOT_FOUND);

        Document blockedCluster = new Document()
                .append("cluster_id", "evt_already")
                .append("channel_key", "policy_macro")
                .append("safety_status", "blocked");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("event_clusters")))
                .thenReturn(blockedCluster);
        when(mongoTemplate.updateMulti(any(Query.class), any(Update.class), anyString()))
                .thenReturn(UpdateResult.acknowledged(2L, 0L, null));
        when(opsCommandPublisher.publishContentBlockSync("evt_already", "manual_block", "usr_admin", "tr_gov_1"))
                .thenReturn(new PublishedOpsCommand("cmd_blk_002", OpsCommandPublisher.EVENT_CONTENT_BLOCK_SYNC,
                        "evt_already", RecordId.of("1732548001-0")));

        AdminEventBlockPayload idempotent = governanceService.blockEvent("evt_already", null, adminActor);
        assertThat(idempotent.alreadyBlocked()).isTrue();
        assertThat(idempotent.safetyReason()).isEqualTo("manual_block");
        assertThat(idempotent.articlesBlocked()).isEqualTo(2L);
    }

    @Test
    void listUsersComputesRadarCountsClampsPaginationAndRejectsInvalidFilters() {
        UserDocument user = sampleUser("usr_1", "alice@example.com", "user", "beta_free", "active", 2L);
        when(mongoTemplate.count(any(Query.class), eq(UserDocument.class), eq("users"))).thenReturn(1L);
        when(mongoTemplate.find(any(Query.class), eq(UserDocument.class), eq("users"))).thenReturn(List.of(user));
        when(radarRuleRepository.countByUserId("usr_1")).thenReturn(3L);

        AdminUserPageResponse page = governanceService.listUsers(
                new AdminGovernanceService.AdminUserQuery("alice.*", "active", "user", "beta_free", 0, 200)
        );
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.pageSize()).isEqualTo(50);
        assertThat(page.total()).isEqualTo(1L);
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).radarCount()).isEqualTo(3L);
        assertThat(page.items().get(0).tokenVersion()).isEqualTo(2L);

        assertThatThrownBy(() -> governanceService.listUsers(
                new AdminGovernanceService.AdminUserQuery(null, "banned", null, null, 1, 20)
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void updateUserEnforcesSelfAndLastAdminGuardsAndBumpsTokenVersionOnDisableOrRoleChange() {
        UserDocument selfAdmin = sampleUser("usr_admin", "admin@pulsehub.local", "admin", "pro", "active", 1L);
        UserDocument otherAdmin = sampleUser("usr_admin_2", "admin2@pulsehub.local", "admin", "pro", "active", 1L);
        UserDocument normalUser = sampleUser("usr_bob", "bob@example.com", "user", "beta_free", "active", 3L);

        when(userRepository.findByUserId("usr_admin")).thenReturn(Optional.of(selfAdmin));
        when(userRepository.findByUserId("usr_admin_2")).thenReturn(Optional.of(otherAdmin));
        when(userRepository.findByUserId("usr_bob")).thenReturn(Optional.of(normalUser));
        when(userRepository.save(any(UserDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        when(radarRuleRepository.countByUserId(anyString())).thenReturn(1L);

        // Self-disable forbidden
        assertThatThrownBy(() -> governanceService.updateUser(
                "usr_admin", new AdminUserPatchRequest("disabled", null, null, "mistake"), adminActor
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Self-demote forbidden
        assertThatThrownBy(() -> governanceService.updateUser(
                "usr_admin", new AdminUserPatchRequest(null, "user", null, "mistake"), adminActor
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Last active admin protection
        when(userRepository.countByRoleAndStatus("admin", "active")).thenReturn(1L);
        assertThatThrownBy(() -> governanceService.updateUser(
                "usr_admin_2", new AdminUserPatchRequest("disabled", null, null, "cleanup"), adminActor
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Empty update rejected
        assertThatThrownBy(() -> governanceService.updateUser(
                "usr_bob", new AdminUserPatchRequest(null, null, null, "noop"), adminActor
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Disabling normal user bumps token_version immediately and refreshes AuthSessionService cache
        AdminUserItem disabled = governanceService.updateUser(
                "usr_bob", new AdminUserPatchRequest("disabled", null, "pro", "abuse"), adminActor
        );
        assertThat(disabled.status()).isEqualTo("disabled");
        assertThat(disabled.planTier()).isEqualTo("pro");
        assertThat(disabled.tokenVersion()).isEqualTo(4L);
        verify(authSessionService).cacheTokenVersion("usr_bob", 4L);

        // Demoting second admin succeeds when >= 2 active admins exist and bumps token_version
        when(userRepository.countByRoleAndStatus("admin", "active")).thenReturn(2L);
        AdminUserItem demoted = governanceService.updateUser(
                "usr_admin_2", new AdminUserPatchRequest(null, "user", null, "rotation"), adminActor
        );
        assertThat(demoted.role()).isEqualTo("user");
        assertThat(demoted.tokenVersion()).isEqualTo(2L);
        verify(authSessionService).cacheTokenVersion("usr_admin_2", 2L);
    }

    @Test
    void revokeUserSessionsBumpsTokenVersionRefreshesCacheAndWritesAuditLog() {
        UserDocument normalUser = sampleUser("usr_bob", "bob@example.com", "user", "beta_free", "active", 5L);
        when(userRepository.findByUserId("usr_bob")).thenReturn(Optional.of(normalUser));
        when(userRepository.save(any(UserDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        AdminUserRevokeSessionsPayload payload = governanceService.revokeUserSessions(
                "usr_bob",
                new AdminUserRevokeSessionsRequest("suspected credential leak"),
                adminActor
        );
        assertThat(payload.userId()).isEqualTo("usr_bob");
        assertThat(payload.tokenVersion()).isEqualTo(6L);
        assertThat(payload.revoked()).isTrue();
        verify(authSessionService).cacheTokenVersion("usr_bob", 6L);

        ArgumentCaptor<Document> auditCaptor = ArgumentCaptor.forClass(Document.class);
        verify(mongoTemplate).insert(auditCaptor.capture(), eq("admin_audit_logs"));
        assertThat(auditCaptor.getValue().getString("action")).isEqualTo("user.revoke_sessions");

        when(userRepository.findByUserId("usr_missing")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> governanceService.revokeUserSessions("usr_missing", null, adminActor))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void auditLogServiceStripsForbiddenKeysAndQueriesPaginatedLogs() {
        AdminAuditLogItem saved = auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                adminPrincipal,
                "198.51.100.1",
                "event.block",
                "event",
                "evt_123",
                "manual_block",
                Map.of("title", "LEAKED_TITLE", "url", "https://secret.example", "safety_status", "passed"),
                Map.of("password_hash", "pbkdf2$secret", "rss_token", "tok_secret", "safety_status", "blocked")
        ));

        assertThat(saved.auditId()).startsWith("aud_");
        assertThat(saved.before()).containsOnlyKeys("safety_status");
        assertThat(saved.after()).containsOnlyKeys("safety_status");

        Document storedDoc = new Document()
                .append("audit_id", saved.auditId())
                .append("actor_user_id", "usr_admin")
                .append("actor_email", "admin@pulsehub.local")
                .append("actor_ip", "198.51.100.1")
                .append("action", "event.block")
                .append("target_type", "event")
                .append("target_id", "evt_123")
                .append("reason", "manual_block")
                .append("before", new Document("safety_status", "passed"))
                .append("after", new Document("safety_status", "blocked"))
                .append("created_at", Date.from(Instant.parse("2026-12-22T12:00:00Z")));

        when(mongoTemplate.count(any(Query.class), eq("admin_audit_logs"))).thenReturn(1L);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("admin_audit_logs")))
                .thenReturn(List.of(storedDoc));

        AdminAuditLogPageResponse page = auditLogService.listAuditLogs(
                new AdminAuditLogService.AdminAuditLogQuery("event.block", "usr_admin", "event", 1, 20)
        );
        assertThat(page.total()).isEqualTo(1L);
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).action()).isEqualTo("event.block");
    }

    @Test
    @SuppressWarnings("unchecked")
    void opsCommandPublisherPublishesContentBlockSyncEnvelope() throws Exception {
        StringRedisTemplate streamRedis = mock(StringRedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        when(streamRedis.opsForStream()).thenReturn(streamOps);
        when(streamOps.add(any(MapRecord.class), any(RedisStreamCommands.XAddOptions.class)))
                .thenReturn(RecordId.of("1732549000-0"));

        ObjectMapper objectMapper = new ObjectMapper();
        OpsCommandPublisher publisher = new OpsCommandPublisher(streamRedis, objectMapper);
        PublishedOpsCommand published = publisher.publishContentBlockSync(
                "evt_sync_9",
                "financial_advice",
                "usr_admin",
                "tr_sync_1"
        );

        assertThat(published.eventType()).isEqualTo("content.block_sync");
        assertThat(published.commandId()).startsWith("cmd_");

        ArgumentCaptor<MapRecord<String, String, String>> captor = ArgumentCaptor.forClass(MapRecord.class);
        verify(streamOps).add(captor.capture(), any(RedisStreamCommands.XAddOptions.class));
        Map<String, String> fields = captor.getValue().getValue();
        assertThat(fields.get("event_type")).isEqualTo("content.block_sync");
        JsonNode payload = objectMapper.readTree(fields.get("payload"));
        assertThat(payload.get("cluster_id").asText()).isEqualTo("evt_sync_9");
        assertThat(payload.get("reason").asText()).isEqualTo("financial_advice");
        assertThat(payload.get("operator_id").asText()).isEqualTo("usr_admin");
        assertThat(payload.get("command_id").asText()).isEqualTo(published.commandId());
    }

    private static UserDocument sampleUser(
            String userId,
            String email,
            String role,
            String planTier,
            String status,
            long tokenVersion
    ) {
        Instant now = Instant.parse("2026-12-22T10:00:00Z");
        return new UserDocument(
                "mongo_" + userId,
                userId,
                userId,
                email,
                "User " + userId,
                "pbkdf2_sha256$120000$secret",
                role,
                planTier,
                List.of(),
                "rss_secret_" + userId,
                status,
                now,
                now,
                "0.7",
                Boolean.TRUE,
                tokenVersion,
                now
        );
    }
}
