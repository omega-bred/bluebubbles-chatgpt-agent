package io.breland.bbagent.server.agent.memory;

import static io.breland.bbagent.server.agent.memory.ConversationMemoryModels.ArtifactKind.GROUP_DECISION;
import static io.breland.bbagent.server.agent.memory.ConversationMemoryModels.ArtifactSensitivity.NORMAL;
import static io.breland.bbagent.server.agent.memory.ConversationMemoryModels.ArtifactStatus.CONFIRMED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.account.AgentAccountResolver;
import io.breland.bbagent.server.agent.memory.ConversationMemoryModels.AuthorizedGroup;
import io.breland.bbagent.server.agent.memory.ConversationMemoryModels.ConversationRecord;
import io.breland.bbagent.server.agent.memory.ConversationMemoryModels.DigestBatch;
import io.breland.bbagent.server.agent.memory.ConversationMemoryModels.DigestWorkClaim;
import io.breland.bbagent.server.agent.memory.ConversationMemoryModels.ExtractionBatch;
import io.breland.bbagent.server.agent.memory.ConversationMemoryModels.ExtractionCandidate;
import io.breland.bbagent.server.agent.memory.ConversationMemoryModels.JournalMessage;
import io.breland.bbagent.server.agent.memory.ConversationMemoryModels.WorkClaim;
import io.breland.bbagent.server.agent.memory.ConversationQuestionAnsweringModels.MembershipInterval;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class ConversationMemoryStoreTest {
  private static final Instant OBSERVED_AT = Instant.parse("2026-08-08T17:03:00Z");

  @Autowired private ConversationMemoryStore store;
  @Autowired private HindsightMemoryStore memories;
  @Autowired private AgentAccountResolver accountResolver;
  @Autowired private DataSource dataSource;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void conversationQueriesPreserveAllFieldsAndNullableMemoryMetadata(boolean enabled) {
    String displayName = enabled ? "Trip planning" : null;
    String accountId = enabled ? createAccount("memory-enabler@example.com") : null;
    Instant enabledAt = enabled ? OBSERVED_AT.plusSeconds(30) : null;
    String conversationId =
        store.upsertConversation(
            "bluebubbles", "iMessage;+;record-mapping", true, displayName, OBSERVED_AT);
    if (enabled) {
      store.enableMemory(conversationId, accountId, enabledAt);
    }
    ConversationRecord expected =
        new ConversationRecord(
            conversationId,
            "bluebubbles",
            "iMessage;+;record-mapping",
            true,
            displayName,
            enabledAt,
            accountId,
            OBSERVED_AT);

    assertThat(store.findConversation(conversationId)).contains(expected);
    assertThat(store.findConversation("bluebubbles", "iMessage;+;record-mapping"))
        .contains(expected);
    assertThat(store.findMemoryEnabledConversations())
        .containsExactlyElementsOf(enabled ? List.of(expected) : List.of());
    assertThat(store.findConversation("missing-conversation")).isEmpty();
  }

  @Test
  void authorizedGroupQueriesPreserveFieldsOrderAndMissingResults() {
    String accountId = createAccount("authorized-group-mapping@example.com");
    Instant olderActivity = OBSERVED_AT.minusSeconds(1);
    Instant newerActivity = OBSERVED_AT.plusMillis(123);
    Instant membershipStart = OBSERVED_AT.minusSeconds(60);
    Instant now = OBSERVED_AT.plusSeconds(60);
    String unnamedId =
        store.upsertConversation(
            "bluebubbles", "iMessage;+;unnamed-authorized-group", true, null, olderActivity);
    String namedId =
        store.upsertConversation(
            "lxmf", "named-authorized-group", true, "Trip planning 🌍", newerActivity);
    for (String conversationId : List.of(unnamedId, namedId)) {
      store.recordMembership(conversationId, accountId, membershipStart);
      store.enableMemory(conversationId, accountId, membershipStart);
    }
    AuthorizedGroup unnamed = new AuthorizedGroup(unnamedId, null, olderActivity);
    AuthorizedGroup named = new AuthorizedGroup(namedId, "Trip planning 🌍", newerActivity);

    assertThat(store.findAuthorizedGroups(accountId, membershipStart, now))
        .containsExactly(named, unnamed);
    assertThat(store.findCurrentlyAuthorizedGroups(accountId, now)).containsExactly(named, unnamed);
    assertThat(
            store.findCurrentlyAuthorizedGroup(
                accountId, "bluebubbles", "iMessage;+;unnamed-authorized-group", now))
        .contains(unnamed);
    assertThat(store.findCurrentlyAuthorizedGroup(accountId, "lxmf", "named-authorized-group", now))
        .contains(named);
    assertThat(store.findAuthorizedGroups("missing-account", membershipStart, now)).isEmpty();
    assertThat(store.findCurrentlyAuthorizedGroups("missing-account", now)).isEmpty();
    assertThat(
            store.findCurrentlyAuthorizedGroup(
                "missing-account", "lxmf", "named-authorized-group", now))
        .isEmpty();
    assertThat(
            store.findCurrentlyAuthorizedGroup(
                accountId, "bluebubbles", "named-authorized-group", now))
        .isEmpty();
    assertThat(store.findCurrentlyAuthorizedGroup(accountId, "lxmf", "missing-group", now))
        .isEmpty();
  }

  @Test
  void digestWorkSeedKeepsTheRowInsertedByAnotherReconciler() {
    String conversationId =
        store.upsertConversation("bluebubbles", "iMessage;+;digest-seed", true, null, OBSERVED_AT);
    Instant periodStart = OBSERVED_AT.minus(Duration.ofDays(1));
    Instant availableAt = OBSERVED_AT.plusSeconds(60);
    ConversationMemoryStore competingStore =
        new ConversationMemoryStore(
            new JdbcTemplate(dataSource) {
              @Override
              public int update(String sql, Object... args) {
                // Interleave the other reconciler's seed immediately before the write.
                store.seedDigestWork(conversationId, periodStart, OBSERVED_AT, availableAt);
                return super.update(sql, args);
              }
            });

    competingStore.seedDigestWork(conversationId, periodStart, OBSERVED_AT, OBSERVED_AT);

    assertThat(store.claimDueDigestWork("worker", OBSERVED_AT, 10)).isEmpty();
    assertThat(store.claimDueDigestWork("worker", availableAt, 10))
        .extracting(DigestWorkClaim::conversationId)
        .containsExactly(conversationId);
  }

  @Test
  void extractionWorkUsesPostgresCompatibleTimestampArguments() {
    String conversationId =
        store.upsertConversation(
            "bluebubbles", "iMessage;+;postgres-time", true, "Postgres", OBSERVED_AT);
    ConversationMemoryStore postgresStrictStore =
        new ConversationMemoryStore(
            new JdbcTemplate(dataSource) {
              @Override
              protected PreparedStatementSetter newArgPreparedStatementSetter(Object[] args) {
                for (Object argument : args) {
                  if (argument instanceof Instant) {
                    throw new IllegalArgumentException(
                        "PostgreSQL cannot infer the JDBC type for java.time.Instant");
                  }
                }
                return super.newArgPreparedStatementSetter(args);
              }
            });

    postgresStrictStore.scheduleExtraction(conversationId, OBSERVED_AT);

    assertThat(postgresStrictStore.claimDueExtractionWork("postgres-worker", OBSERVED_AT, 1))
        .singleElement()
        .extracting(WorkClaim::conversationId)
        .isEqualTo(conversationId);
  }

  @Test
  void persistsConversationMembershipAndMessage() {
    String accountId = createAccount("alex@example.com");
    String conversationId =
        store.upsertConversation(
            "bluebubbles", "iMessage;+;group-1", true, "Trip planning", OBSERVED_AT);
    verifiedMembership(conversationId, accountId, OBSERVED_AT);
    store.recordMessage(
        message("message-1", conversationId, accountId, "Let's meet Saturday at 6"));

    assertThat(
            store.findMessages(
                conversationId, OBSERVED_AT.minusSeconds(1), OBSERVED_AT.plusSeconds(1)))
        .extracting(JournalMessage::messageGuid)
        .containsExactly("message-1");
    assertThat(store.activeMembershipAccountIds(conversationId, OBSERVED_AT))
        .containsExactly(accountId);
  }

  @Test
  void pagesJournalMessagesNewestFirstWithExclusiveUpperBoundAndOlderCursor() {
    String accountId = createAccount("journal-descending@example.com");
    String conversationId =
        store.upsertConversation(
            "bluebubbles",
            "iMessage;+;journal-descending",
            true,
            "Journal descending",
            OBSERVED_AT);
    store.recordMessage(
        new JournalMessage(
            "message-a", conversationId, accountId, "first", OBSERVED_AT, false, false, "hash-a"));
    store.recordMessage(
        new JournalMessage(
            "message-b", conversationId, accountId, "second", OBSERVED_AT, false, false, "hash-b"));
    store.recordMessage(
        new JournalMessage(
            "message-start",
            conversationId,
            accountId,
            "inclusive start",
            OBSERVED_AT.minusSeconds(1),
            false,
            false,
            "hash-start"));
    store.recordMessage(
        new JournalMessage(
            "message-end",
            conversationId,
            accountId,
            "exclusive end",
            OBSERVED_AT.plusSeconds(1),
            false,
            false,
            "hash-end"));

    List<JournalMessage> newest =
        store.findMessagePageDescending(
            conversationId,
            OBSERVED_AT.minusSeconds(1),
            OBSERVED_AT.plusSeconds(1),
            null,
            null,
            1,
            Duration.ofSeconds(5));
    List<JournalMessage> older =
        store.findMessagePageDescending(
            conversationId,
            OBSERVED_AT.minusSeconds(1),
            OBSERVED_AT.plusSeconds(1),
            newest.getFirst().sourceTimestamp(),
            newest.getFirst().messageGuid(),
            10,
            Duration.ofSeconds(5));

    assertThat(newest).extracting(JournalMessage::messageGuid).containsExactly("message-b");
    assertThat(older)
        .extracting(JournalMessage::messageGuid)
        .containsExactly("message-a", "message-start");
  }

  @Test
  void rejectsInvalidDescendingJournalPageArguments() {
    assertThatThrownBy(
            () ->
                store.findMessagePageDescending(
                    "conversation", OBSERVED_AT, OBSERVED_AT, null, null, 1, Duration.ofSeconds(1)))
        .hasRootCauseInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                store.findMessagePageDescending(
                    "conversation",
                    OBSERVED_AT.minusSeconds(1),
                    OBSERVED_AT.plusSeconds(1),
                    OBSERVED_AT,
                    null,
                    1,
                    Duration.ofSeconds(1)))
        .hasRootCauseInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                store.findMessagePageDescending(
                    "conversation",
                    OBSERVED_AT.minusSeconds(1),
                    OBSERVED_AT.plusSeconds(1),
                    null,
                    null,
                    501,
                    Duration.ofSeconds(1)))
        .hasRootCauseInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                store.findMessagePageDescending(
                    "conversation",
                    OBSERVED_AT.minusSeconds(1),
                    OBSERVED_AT.plusSeconds(1),
                    null,
                    null,
                    1,
                    Duration.ZERO))
        .hasRootCauseInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void appliesSmallerPerRequestTimeoutAfterHigherSharedStatementSettings() {
    AtomicInteger statementTimeout = new AtomicInteger();
    JdbcTemplate inspectingTemplate =
        new JdbcTemplate(dataSource) {
          @Override
          public <T> List<T> query(
              String sql, PreparedStatementSetter preparedStatementSetter, RowMapper<T> rowMapper) {
            return super.query(
                sql,
                statement -> {
                  preparedStatementSetter.setValues(statement);
                  statementTimeout.set(statement.getQueryTimeout());
                },
                rowMapper);
          }
        };
    inspectingTemplate.setQueryTimeout(10);
    int sharedTimeout = inspectingTemplate.getQueryTimeout();
    ConversationMemoryStore timeoutStore = new ConversationMemoryStore(inspectingTemplate);

    timeoutStore.findMessagePageDescending(
        "missing-conversation",
        OBSERVED_AT.minusSeconds(1),
        OBSERVED_AT.plusSeconds(1),
        null,
        null,
        10,
        Duration.ofMillis(1_001));

    assertThat(statementTimeout.get()).isEqualTo(2);
    assertThat(inspectingTemplate.getQueryTimeout()).isEqualTo(sharedTimeout);
  }

  @Test
  void journalPageTimeoutHonorsALowerPreconfiguredJdbcTemplateLimit() {
    AtomicInteger statementTimeout = new AtomicInteger();
    JdbcTemplate inspectingTemplate =
        new JdbcTemplate(dataSource) {
          @Override
          public <T> List<T> query(
              String sql, PreparedStatementSetter preparedStatementSetter, RowMapper<T> rowMapper) {
            return super.query(
                sql,
                statement -> {
                  preparedStatementSetter.setValues(statement);
                  statementTimeout.set(statement.getQueryTimeout());
                },
                rowMapper);
          }
        };
    inspectingTemplate.setQueryTimeout(1);
    ConversationMemoryStore timeoutStore = new ConversationMemoryStore(inspectingTemplate);

    timeoutStore.findMessagePageDescending(
        "missing-conversation",
        OBSERVED_AT.minusSeconds(1),
        OBSERVED_AT.plusSeconds(1),
        null,
        null,
        10,
        Duration.ofSeconds(5));

    assertThat(statementTimeout.get()).isEqualTo(1);
    assertThat(inspectingTemplate.getQueryTimeout()).isEqualTo(1);
  }

  @Test
  void findsOnlyOverlappingMembershipIntervalsForAccount() {
    String accountId = createAccount("interval-account@example.com");
    String otherAccountId = createAccount("interval-other@example.com");
    String conversationId =
        store.upsertConversation(
            "bluebubbles", "iMessage;+;intervals", true, "Intervals", OBSERVED_AT);
    Instant firstStart = OBSERVED_AT.minusSeconds(180);
    Instant firstEnd = OBSERVED_AT.minusSeconds(120);
    Instant secondStart = OBSERVED_AT.minusSeconds(60);

    verifiedMembership(conversationId, accountId, firstStart);
    store.replaceActiveMemberships(conversationId, java.util.Set.of(), firstEnd);
    verifiedMembership(conversationId, accountId, secondStart);
    verifiedMembership(conversationId, otherAccountId, OBSERVED_AT.minusSeconds(240));

    assertThat(
            store.findMembershipIntervals(
                conversationId,
                accountId,
                OBSERVED_AT.minusSeconds(150),
                OBSERVED_AT.minusSeconds(30)))
        .extracting(MembershipInterval::startedAt)
        .containsExactly(firstStart, secondStart);
  }

  @Test
  void membershipIntervalIncludesStartAndExcludesEnd() {
    Instant start = OBSERVED_AT.minusSeconds(60);
    Instant end = OBSERVED_AT.minusSeconds(30);
    MembershipInterval interval = new MembershipInterval(start, end);

    assertThat(interval.contains(start)).isTrue();
    assertThat(interval.contains(end.minusMillis(1))).isTrue();
    assertThat(interval.contains(end)).isFalse();
    assertThat(interval.contains(start.minusMillis(1))).isFalse();
    assertThat(new MembershipInterval(start, null).contains(OBSERVED_AT)).isTrue();
  }

  @Test
  void repeatedAndEditedMessageGuidUsesOneJournalRowWithLatestContent() {
    String accountId = createAccount("casey@example.com");
    String conversationId =
        store.upsertConversation("bluebubbles", "iMessage;+;group-2", true, "Dinner", OBSERVED_AT);
    store.recordMessage(message("message-edit", conversationId, accountId, "Friday at six"));
    store.recordMessage(message("message-edit", conversationId, accountId, "Saturday at six"));

    assertThat(
            store.findMessages(
                conversationId, OBSERVED_AT.minusSeconds(1), OBSERVED_AT.plusSeconds(1)))
        .singleElement()
        .satisfies(
            journalMessage -> {
              assertThat(journalMessage.text()).isEqualTo("Saturday at six");
              assertThat(journalMessage.contentHash()).isEqualTo("hash-Saturday-at-six");
            });
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "GROUP_FACT,0.96,1",
    "GROUP_FACT,0.50,2",
    "GROUP_DECISION,0.96,2"
  })
  void repeatedFactsDoNotCreateNewProjectionsJustBecauseTheSourceDateChanges(
      ConversationMemoryModels.ArtifactKind kind, double firstConfidence, int expectedArtifacts) {
    String accountId = createAccount("repeat-fact@example.com");
    String laterAccountId = createAccount("later-repeat@example.com");
    String conversationId =
        store.upsertConversation(
            "bluebubbles", "iMessage;+;repeat-fact", true, "Meetup", OBSERVED_AT);
    verifiedMembership(conversationId, accountId, OBSERVED_AT.minusSeconds(1));
    java.util.ArrayList<String> ids = new java.util.ArrayList<>();
    for (int i = 0; i < 2; i++) {
      Instant at = OBSERVED_AT.plusSeconds(i * 86400L);
      if (i == 1) {
        verifiedMembership(conversationId, laterAccountId, at);
      }
      JournalMessage source =
          new JournalMessage(
              "repeat-" + i,
              conversationId,
              accountId,
              "Our meeting room is upstairs.",
              at,
              false,
              false,
              "source-" + i);
      store.recordMessage(source);
      store.scheduleExtraction(conversationId, at);
      WorkClaim claim = store.claimDueExtractionWork("repeat-worker", at, 1).getFirst();
      ids.addAll(
          store.saveExtraction(
              claim,
              new ExtractionBatch(
                  conversationId,
                  List.of(source),
                  List.of(
                      new ExtractionCandidate(
                          kind,
                          i == 0
                              ? "Our meeting room is upstairs."
                              : " our meeting room is upstairs. ",
                          CONFIRMED,
                          NORMAL,
                          i == 0 ? firstConfidence : 0.96,
                          at,
                          null,
                          List.of(source.messageGuid()),
                          null,
                          "hash-" + i)),
                  "Meeting room discussed.",
                  "[]",
                  "corpus-" + i,
                  at)));
    }
    if (expectedArtifacts == 1) {
      assertThat(ids.get(1)).isEqualTo(ids.getFirst());
      assertThat(store.findActiveArtifacts(conversationId)).hasSize(1);
      assertThat(store.isInArtifactAudience(ids.getFirst(), laterAccountId)).isFalse();
      assertThat(memories.claim("projection-worker", OBSERVED_AT.plusSeconds(86400), 10, true))
          .hasSize(1);
    } else {
      assertThat(ids.get(1)).isNotEqualTo(ids.getFirst());
      assertThat(store.findActiveArtifacts(conversationId)).hasSize(2);
    }
  }

  @Test
  void artifactAudienceExcludesAccountsThatJoinLater() {
    String originalAccountId = createAccount("original@example.com");
    String laterAccountId = createAccount("later@example.com");
    String conversationId =
        store.upsertConversation("bluebubbles", "iMessage;+;group-3", true, "Launch", OBSERVED_AT);
    verifiedMembership(conversationId, originalAccountId, OBSERVED_AT.minusSeconds(30));
    JournalMessage source =
        message("message-decision", conversationId, originalAccountId, "Ship on Monday");
    store.recordMessage(source);
    store.scheduleExtraction(conversationId, OBSERVED_AT);
    WorkClaim claim = store.claimDueExtractionWork("worker-1", OBSERVED_AT, 10).getFirst();

    List<String> artifactIds =
        store.saveExtraction(
            claim,
            new ExtractionBatch(
                conversationId,
                List.of(source),
                List.of(
                    new ExtractionCandidate(
                        GROUP_DECISION,
                        "The group decided to ship on Monday.",
                        CONFIRMED,
                        NORMAL,
                        0.96,
                        OBSERVED_AT,
                        null,
                        List.of(source.messageGuid()),
                        null,
                        "artifact-hash")),
                "The group settled on a Monday launch.",
                "[]",
                "corpus-hash",
                OBSERVED_AT));
    String artifactId = artifactIds.getFirst();
    verifiedMembership(conversationId, laterAccountId, OBSERVED_AT.plusSeconds(1));

    assertThat(store.isInArtifactAudience(artifactId, originalAccountId)).isTrue();
    assertThat(store.isInArtifactAudience(artifactId, laterAccountId)).isFalse();
  }

  @Test
  void digestAudienceIsIntersectionOfSourceSegmentAudiences() {
    String originalAccountId = createAccount("digest-original@example.com");
    String laterAccountId = createAccount("digest-later@example.com");
    String conversationId =
        store.upsertConversation(
            "bluebubbles", "iMessage;+;digest-audience", true, "Digest", OBSERVED_AT);
    verifiedMembership(conversationId, originalAccountId, OBSERVED_AT.minusSeconds(30));

    JournalMessage firstSource =
        new JournalMessage(
            "digest-source-1",
            conversationId,
            originalAccountId,
            "First development",
            OBSERVED_AT,
            false,
            false,
            "digest-source-hash-1");
    store.recordMessage(firstSource);
    store.scheduleExtraction(conversationId, OBSERVED_AT);
    WorkClaim firstClaim =
        store.claimDueExtractionWork("digest-worker-1", OBSERVED_AT, 10).getFirst();
    store.saveExtraction(
        firstClaim,
        new ExtractionBatch(
            conversationId,
            List.of(firstSource),
            List.of(),
            "First development.",
            "[]",
            "digest-corpus-1",
            OBSERVED_AT));

    Instant laterAt = OBSERVED_AT.plusSeconds(120);
    verifiedMembership(conversationId, laterAccountId, laterAt);
    JournalMessage secondSource =
        new JournalMessage(
            "digest-source-2",
            conversationId,
            originalAccountId,
            "Second development",
            laterAt.plusSeconds(1),
            false,
            false,
            "digest-source-hash-2");
    store.recordMessage(secondSource);
    store.scheduleExtraction(conversationId, laterAt.plusSeconds(1));
    WorkClaim secondClaim =
        store.claimDueExtractionWork("digest-worker-2", laterAt.plusSeconds(1), 10).getFirst();
    store.saveExtraction(
        secondClaim,
        new ExtractionBatch(
            conversationId,
            List.of(secondSource),
            List.of(),
            "Second development.",
            "[]",
            "digest-corpus-2",
            laterAt.plusSeconds(1)));

    Instant periodStart = OBSERVED_AT.minusSeconds(60);
    Instant periodEnd = laterAt.plusSeconds(60);
    var segments = store.findSegments(conversationId, periodStart, periodEnd);
    store.seedDigestWork(conversationId, periodStart, periodEnd, periodEnd);
    var digestClaim = store.claimDueDigestWork("digest-worker", periodEnd, 10).getFirst();
    store.saveDigest(
        digestClaim,
        new DigestBatch(
            conversationId,
            periodStart,
            periodEnd,
            "Both developments.",
            "[]",
            "daily-corpus-hash",
            laterAt.plusSeconds(1),
            segments.stream().map(ConversationMemoryModels.SummaryMaterial::summaryId).toList(),
            periodEnd));

    assertThat(
            store.findAuthorizedDigests(conversationId, originalAccountId, periodStart, periodEnd))
        .hasSize(1);
    assertThat(store.findAuthorizedDigests(conversationId, laterAccountId, periodStart, periodEnd))
        .isEmpty();
  }

  @Test
  void cleanupClearsRawTextDeletesCoveredSegmentsAndQueuesExpiredArtifactDeletion() {
    String accountId = createAccount("retention@example.com");
    String conversationId =
        store.upsertConversation(
            "bluebubbles", "iMessage;+;retention", true, "Retention", OBSERVED_AT);
    Instant oldAt = OBSERVED_AT.minus(Duration.ofDays(100));
    verifiedMembership(conversationId, accountId, oldAt.minusSeconds(1));
    JournalMessage oldSource =
        new JournalMessage(
            "retention-old",
            conversationId,
            accountId,
            "Old source text",
            oldAt,
            false,
            false,
            "retention-old-hash");
    store.recordMessage(oldSource);
    store.scheduleExtraction(conversationId, oldAt);
    WorkClaim extractionClaim =
        store.claimDueExtractionWork("retention-extract", oldAt, 10).getFirst();
    String artifactId =
        store
            .saveExtraction(
                extractionClaim,
                new ExtractionBatch(
                    conversationId,
                    List.of(oldSource),
                    List.of(
                        new ExtractionCandidate(
                            GROUP_DECISION,
                            "The old decision expired.",
                            CONFIRMED,
                            NORMAL,
                            0.95,
                            oldAt,
                            OBSERVED_AT.minusSeconds(1),
                            List.of(oldSource.messageGuid()),
                            null,
                            "retention-artifact-hash")),
                    "An old summary.",
                    "[]",
                    "retention-segment-hash",
                    oldAt))
            .getFirst();
    store.recordMessage(
        new JournalMessage(
            "retention-new",
            conversationId,
            accountId,
            "Recent source text",
            OBSERVED_AT,
            false,
            false,
            "retention-new-hash"));

    Instant periodStart = oldAt.minusSeconds(60);
    Instant periodEnd = oldAt.plusSeconds(60);
    var oldSegments = store.findSegments(conversationId, periodStart, periodEnd);
    store.seedDigestWork(conversationId, periodStart, periodEnd, OBSERVED_AT);
    var digestClaim = store.claimDueDigestWork("retention-digest", OBSERVED_AT, 10).getFirst();
    store.saveDigest(
        digestClaim,
        new DigestBatch(
            conversationId,
            periodStart,
            periodEnd,
            "Preserved daily digest.",
            "[]",
            "retention-digest-hash",
            oldAt,
            oldSegments.stream().map(ConversationMemoryModels.SummaryMaterial::summaryId).toList(),
            OBSERVED_AT));

    var result =
        store.cleanupMemory(
            OBSERVED_AT,
            OBSERVED_AT.minus(Duration.ofDays(30)),
            OBSERVED_AT.minus(Duration.ofDays(90)));

    assertThat(result.rawMessagesCleared()).isEqualTo(1);
    assertThat(result.segmentsDeleted()).isEqualTo(1);
    assertThat(result.artifactsExpired()).isEqualTo(1);
    assertThat(store.findMessages(conversationId, oldAt.minusSeconds(1), oldAt.plusSeconds(1)))
        .singleElement()
        .extracting(JournalMessage::text)
        .isNull();
    assertThat(
            store.findMessages(
                conversationId, OBSERVED_AT.minusSeconds(1), OBSERVED_AT.plusSeconds(1)))
        .singleElement()
        .extracting(JournalMessage::text)
        .isEqualTo("Recent source text");
    assertThat(store.findSegments(conversationId, periodStart, periodEnd)).isEmpty();
    assertThat(store.findProjectionArtifact(artifactId))
        .hasValueSatisfying(
            artifact ->
                assertThat(artifact.status())
                    .isEqualTo(ConversationMemoryModels.ArtifactStatus.DELETED));
    assertThat(memories.claim("retention-project", OBSERVED_AT, 10, true))
        .singleElement()
        .satisfies(
            claim -> {
              assertThat(claim.artifactId()).isEqualTo(artifactId);
              assertThat(claim.operation()).isEqualTo("DELETE");
            });
  }

  @Test
  void onlyOneWorkerCanClaimDueConversation() {
    String conversationId =
        store.upsertConversation("bluebubbles", "iMessage;+;group-4", true, "Claim", OBSERVED_AT);
    store.scheduleExtraction(conversationId, OBSERVED_AT);

    List<WorkClaim> firstClaims = store.claimDueExtractionWork("worker-1", OBSERVED_AT, 10);
    List<WorkClaim> secondClaims = store.claimDueExtractionWork("worker-2", OBSERVED_AT, 10);

    assertThat(firstClaims)
        .singleElement()
        .extracting(WorkClaim::conversationId)
        .isEqualTo(conversationId);
    assertThat(firstClaims.getFirst().claimedUntil())
        .isAfter(OBSERVED_AT.plus(Duration.ofMinutes(1)));
    assertThat(secondClaims).isEmpty();
  }

  @Test
  void proactiveCatchupsAreDefaultOffPreferLatestDirectRouteAndDeduplicateDaily() {
    String accountId = createAccount("proactive@example.com");
    String groupConversationId =
        store.upsertConversation(
            "bluebubbles", "iMessage;+;proactive-group", true, "Project", OBSERVED_AT);
    verifiedMembership(groupConversationId, accountId, OBSERVED_AT.minusSeconds(60));
    store.enableMemory(groupConversationId, accountId, OBSERVED_AT.minusSeconds(30));

    assertThat(store.findCatchupPreference(accountId, groupConversationId)).isEmpty();
    store.saveCatchupPreference(
        accountId, groupConversationId, false, "UTC", "22:00", "08:00", OBSERVED_AT, OBSERVED_AT);
    assertThat(store.claimDueCatchupPreferences("disabled-worker", OBSERVED_AT, 10)).isEmpty();

    store.saveCatchupPreference(
        accountId, groupConversationId, true, "UTC", "22:00", "08:00", OBSERVED_AT, OBSERVED_AT);
    var claim = store.claimDueCatchupPreferences("proactive-worker", OBSERVED_AT, 10).getFirst();

    String olderDirect =
        store.upsertConversation(
            "bluebubbles", "iMessage;-;older", false, "Older", OBSERVED_AT.minusSeconds(20));
    verifiedMembership(olderDirect, accountId, OBSERVED_AT.minusSeconds(20));
    String newerDirect =
        store.upsertConversation(
            "bluebubbles", "iMessage;-;newer", false, "Newer", OBSERVED_AT.minusSeconds(10));
    verifiedMembership(newerDirect, accountId, OBSERVED_AT.minusSeconds(10));

    assertThat(store.findPreferredDirectConversation(accountId, OBSERVED_AT))
        .get()
        .satisfies(
            route -> {
              assertThat(route.conversationId()).isEqualTo(newerDirect);
              assertThat(route.externalConversationId()).isEqualTo("iMessage;-;newer");
            });

    Instant dayStart = OBSERVED_AT.minusSeconds(3600);
    Instant dayEnd = OBSERVED_AT.plusSeconds(23 * 3600);
    Instant coverage = OBSERVED_AT.minusSeconds(5);
    var delivery =
        store.createCatchupDelivery(
            claim, newerDirect, "proactive-digest-hash", coverage, dayStart, dayEnd, OBSERVED_AT);
    assertThat(delivery).isPresent();
    assertThat(
            store.createCatchupDelivery(
                claim,
                newerDirect,
                "different-hash-same-day",
                coverage,
                dayStart,
                dayEnd,
                OBSERVED_AT))
        .isEmpty();

    store.completeCatchupDelivery(delivery.orElseThrow().deliveryId(), "SENT", OBSERVED_AT);
    assertThat(store.latestSuccessfulCatchupCoverage(accountId, groupConversationId))
        .contains(coverage);
  }

  @Test
  void extractionCheckpointUsesTheLastSourceMessageAndExposesActiveArtifacts() {
    String accountId = createAccount("checkpoint@example.com");
    String conversationId =
        store.upsertConversation(
            "bluebubbles", "iMessage;+;group-checkpoint", true, "Checkpoint", OBSERVED_AT);
    verifiedMembership(conversationId, accountId, OBSERVED_AT.minusSeconds(30));
    JournalMessage source =
        message("message-checkpoint", conversationId, accountId, "Saturday at six");
    store.recordMessage(source);
    store.scheduleExtraction(conversationId, OBSERVED_AT.plusSeconds(30));
    WorkClaim claim =
        store
            .claimDueExtractionWork("worker-checkpoint", OBSERVED_AT.plusSeconds(30), 10)
            .getFirst();

    store.saveExtraction(
        claim,
        new ExtractionBatch(
            conversationId,
            List.of(source),
            List.of(
                new ExtractionCandidate(
                    GROUP_DECISION,
                    "The group chose Saturday at six.",
                    CONFIRMED,
                    NORMAL,
                    0.95,
                    OBSERVED_AT,
                    null,
                    List.of(source.messageGuid()),
                    null,
                    "checkpoint-artifact-hash")),
            "Saturday was selected.",
            "[]",
            "checkpoint-corpus-hash",
            OBSERVED_AT.plusSeconds(30)));

    assertThat(store.findCheckpoint(conversationId))
        .hasValueSatisfying(
            checkpoint -> {
              assertThat(checkpoint.lastProcessedAt()).isEqualTo(OBSERVED_AT);
              assertThat(checkpoint.lastProcessedMessageGuid()).isEqualTo("message-checkpoint");
              assertThat(checkpoint.lastCorpusHash()).isEqualTo("checkpoint-corpus-hash");
            });
    assertThat(store.findActiveArtifacts(conversationId))
        .singleElement()
        .satisfies(
            artifact -> assertThat(artifact.text()).isEqualTo("The group chose Saturday at six."));
  }

  @Test
  void extractionCompletionPreservesMessagesScheduledWhileTheLeaseIsHeld() {
    String conversationId =
        store.upsertConversation("bluebubbles", "iMessage;+;group-race", true, "Race", OBSERVED_AT);
    store.scheduleExtraction(conversationId, OBSERVED_AT);
    WorkClaim claim = store.claimDueExtractionWork("worker-race", OBSERVED_AT, 10).getFirst();
    Instant futureAvailableAt = OBSERVED_AT.plusSeconds(90);
    store.scheduleExtraction(conversationId, futureAvailableAt);

    store.saveExtraction(
        claim,
        new ExtractionBatch(
            conversationId,
            List.of(),
            List.of(),
            "",
            "[]",
            "empty-corpus-hash",
            OBSERVED_AT.plusSeconds(1)));

    assertThat(store.extractionAvailableAt(conversationId)).contains(futureAvailableAt);
    assertThat(store.claimDueExtractionWork("worker-early", OBSERVED_AT.plusSeconds(30), 10))
        .isEmpty();
    assertThat(store.claimDueExtractionWork("worker-later", futureAvailableAt, 10))
        .singleElement()
        .extracting(WorkClaim::conversationId)
        .isEqualTo(conversationId);
  }

  @Test
  void failedExtractionBecomesRetryableAfterTheBoundedDelay() {
    String conversationId =
        store.upsertConversation(
            "bluebubbles", "iMessage;+;group-retry", true, "Retry", OBSERVED_AT);
    store.scheduleExtraction(conversationId, OBSERVED_AT);
    WorkClaim claim = store.claimDueExtractionWork("worker-failed", OBSERVED_AT, 10).getFirst();

    store.failExtractionWork(claim, OBSERVED_AT, "invalid_response");

    assertThat(store.claimDueExtractionWork("worker-early", OBSERVED_AT.plusSeconds(29), 10))
        .isEmpty();
    assertThat(store.claimDueExtractionWork("worker-retry", OBSERVED_AT.plusSeconds(30), 10))
        .singleElement()
        .extracting(WorkClaim::conversationId)
        .isEqualTo(conversationId);
  }

  @Test
  void supersedingArtifactQueuesDeletionOfExistingProjections() {
    String accountId = createAccount("supersedes@example.com");
    String conversationId =
        store.upsertConversation(
            "bluebubbles", "iMessage;+;group-supersedes", true, "Plans", OBSERVED_AT);
    verifiedMembership(conversationId, accountId, OBSERVED_AT.minusSeconds(1));
    JournalMessage firstSource = message("message-first", conversationId, accountId, "Meet Friday");
    store.recordMessage(firstSource);
    store.scheduleExtraction(conversationId, OBSERVED_AT);
    WorkClaim firstClaim =
        store.claimDueExtractionWork("extract-first", OBSERVED_AT, 10).getFirst();
    String firstArtifactId =
        store
            .saveExtraction(
                firstClaim,
                new ExtractionBatch(
                    conversationId,
                    List.of(firstSource),
                    List.of(
                        new ExtractionCandidate(
                            GROUP_DECISION,
                            "Meet Friday.",
                            CONFIRMED,
                            NORMAL,
                            0.95,
                            OBSERVED_AT,
                            null,
                            List.of(firstSource.messageGuid()),
                            null,
                            "first-artifact-hash")),
                    "Friday was selected.",
                    "[]",
                    "first-corpus-hash",
                    OBSERVED_AT))
            .getFirst();
    var firstProjection = memories.claim("project-first", OBSERVED_AT, 10, true).getFirst();
    memories.finish(firstProjection, "project-first", "SUCCEEDED", null, OBSERVED_AT);

    JournalMessage secondSource =
        message("message-second", conversationId, accountId, "Actually meet Saturday");
    store.recordMessage(secondSource);
    Instant secondAt = OBSERVED_AT.plusSeconds(1);
    store.scheduleExtraction(conversationId, secondAt);
    WorkClaim secondClaim = store.claimDueExtractionWork("extract-second", secondAt, 10).getFirst();
    store.saveExtraction(
        secondClaim,
        new ExtractionBatch(
            conversationId,
            List.of(secondSource),
            List.of(
                new ExtractionCandidate(
                    GROUP_DECISION,
                    "Meet Saturday.",
                    CONFIRMED,
                    NORMAL,
                    0.96,
                    secondAt,
                    null,
                    List.of(secondSource.messageGuid()),
                    firstArtifactId,
                    "second-artifact-hash")),
            "Saturday replaced Friday.",
            "[]",
            "second-corpus-hash",
            secondAt));

    assertThat(memories.claim("project-delete", secondAt, 10, true))
        .anySatisfy(
            claim -> {
              assertThat(claim.artifactId()).isEqualTo(firstArtifactId);
              assertThat(claim.operation()).isEqualTo("DELETE");
            });
  }

  @Test
  void documentOwnershipCannotMoveAcrossScopes() {
    String bank = memories.personalBank(createAccount("memory-owner@example.com"));
    String other = memories.personalBank(createAccount("another-memory-owner@example.com"));
    memories.save(bank, "memory-1", null, "Likes tea", OBSERVED_AT, OBSERVED_AT);
    assertThat(memories.owns(bank, "memory-1")).isTrue();
    assertThat(memories.owns(other, "memory-1")).isFalse();
    assertThat(memories.delete(other, "memory-1")).isFalse();
    assertThat(memories.delete(bank, "memory-1")).isTrue();
    assertThat(memories.owns(bank, "memory-1")).isFalse();
  }

  private void verifiedMembership(String conversation, String account, Instant at) {
    store.recordMembership(conversation, account, at);
    new JdbcTemplate(dataSource)
        .update(
            "update agent_conversations set roster_verified_since = ? where conversation_id = ? and (roster_verified_since is null or roster_verified_since > ?)",
            java.sql.Timestamp.from(at),
            conversation,
            java.sql.Timestamp.from(at));
  }

  private String createAccount(String email) {
    return accountResolver
        .resolveOrCreate(IncomingMessage.TRANSPORT_BLUEBUBBLES, email)
        .orElseThrow()
        .account()
        .getAccountId();
  }

  private JournalMessage message(
      String messageGuid, String conversationId, String accountId, String text) {
    return new JournalMessage(
        messageGuid,
        conversationId,
        accountId,
        text,
        OBSERVED_AT,
        false,
        false,
        "hash-" + text.replace(' ', '-'));
  }
}
