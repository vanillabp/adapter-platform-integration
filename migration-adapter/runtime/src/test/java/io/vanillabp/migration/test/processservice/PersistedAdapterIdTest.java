package io.vanillabp.migration.test.processservice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.adapter.migration.config.AdapterConfigProperties;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.migration.processservice.DeliveryRecords;
import io.vanillabp.integration.adapter.migration.processservice.MigrationProcessService;
import io.vanillabp.integration.adapter.spi.MigratableProcessService;
import io.vanillabp.integration.extension.spi.resolver.PhaseTwoOutboxResolver;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.spi.PhaseTwoOutbox;
import io.vanillabp.integration.spi.TaskDelivery;
import io.vanillabp.integration.spi.TaskDeliveryLog;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * An adapter id which the persisted state still names, although the configuration does not.
 * <p>
 * VanillaBP persists the adapter id twice. An outbox entry of a START operation names the
 * adapter elected in phase one. And the delivery key of every record is built from the
 * delivering adapter. So an id which is gone has two readings, and both cost the application
 * something. Either a workflow was persisted and never started, or a
 * <code>&#64;WorkflowTask</code> method runs a second time. Both stayed silent until the
 * entry was dispatched or the task was delivered again.
 */
@ExtendWith(SuppressOutputExtension.class)
public class PersistedAdapterIdTest {

  private static final String MODULE = "test-module";

  private static final String PROCESS = "TestProcess";

  /** Configures and prioritizes exactly one adapter. */
  private static MigrationAdapterProperties properties(
      final List<String> retiredAdapters) {

    final var properties = MigrationAdapterProperties
        .builder()
        .adapters(Map.of("new-bpms", AdapterConfigProperties.ofType("dummy")))
        .prioritizedAdapters(List.of("new-bpms"))
        .retiredAdapters(retiredAdapters)
        .build();
    properties.validateAndLink();
    return properties;

  }

  /**
   * A REMOTE adapter. It may repeat a delivery. That makes the platform resolve a delivery
   * log next to the outbox which every application has. This check runs in that state.
   */
  private static MigratableProcessService<Object> adapter() {

    return adapter(null);

  }

  /**
   * An adapter which reports the given number of open tasks. <code>null</code> is a BPMS
   * which cannot say.
   */
  private static MigratableProcessService<Object> adapter(
      final Long openTasks) {

    return adapter(openTasks, new java.util.HashMap<>());

  }

  /**
   * The same adapter, which notes every question the start puts to it. See
   * {@link #theQuestionsDoNotDependOnWhatThePastLeftBehind()}.
   */
  private static MigratableProcessService<Object> adapter(
      final Long openTasks,
      final Map<String, Integer> questions) {

    return new MigratableProcessService<>() {

      @Override
      public Long openTaskCount(
          final String workflowModuleId,
          final String bpmnProcessId) {

        questions.merge("openTaskCount", 1, Integer::sum);
        return openTasks;

      }

      @Override
      public String getAdapterId() {

        return "new-bpms";

      }

      @Override
      public java.util.Map<io.vanillabp.integration.spi.PhaseOperation, io.vanillabp.integration.adapter.spi.PhaseOperationHandler<Object>> phaseOperations() {
        return io.vanillabp.migration.test.TestPhaseOperations.doingNothing();
      }

      @Override
      public io.vanillabp.integration.adapter.spi.WorkflowAwareness awarenessOfTask(
          final io.vanillabp.integration.adapter.spi.WorkflowScope scope,
          final Object workflowAggregateId,
          final String taskId) {

        return io.vanillabp.integration.adapter.spi.WorkflowAwareness.UNKNOWN_TO_BPMS;

      }

      @Override
      public io.vanillabp.integration.adapter.spi.WorkflowAwareness awarenessOfWorkflow(
          final io.vanillabp.integration.adapter.spi.WorkflowScope scope,
          final AggregatePersistenceAware<Object> aggregatePersistence,
          final Object workflowAggregateId) {

        return io.vanillabp.integration.adapter.spi.WorkflowAwareness.UNKNOWN_TO_BPMS;

      }

      @Override
      public io.vanillabp.integration.adapter.spi.WorkflowAwareness awarenessOfUserTask(
          final io.vanillabp.integration.adapter.spi.WorkflowScope scope,
          final Object workflowAggregateId,
          final String taskId) {

        return io.vanillabp.integration.adapter.spi.WorkflowAwareness.UNKNOWN_TO_BPMS;

      }

      @Override
      public boolean deliversTasksAtLeastOnce() {

        return true;

      }

    };

  }

  /** The persistence of the aggregate, cut down to what the constructor asks it. */
  private static AggregatePersistenceAware<Object> persistence() {

    return new AggregatePersistenceAware<>() {

      @Override
      public Class<Object> getAggregateClass() {

        return Object.class;

      }

      @Override
      public Class<?> getAggregateIdType() {

        return String.class;

      }

    };

  }

  /** A store which answers the given adapter ids, and nothing else. */
  private static PhaseTwoOutbox outboxWaitingFor(
      final Set<String> adapterIds) {

    return new PhaseTwoOutbox() {

      @Override
      public boolean schedule(
          final PhaseTwoCall call) {

        return true;

      }

      @Override
      public Set<String> adapterIdsOfPendingCalls(
          final String workflowModuleId,
          final String bpmnProcessId) {

        assertEquals(MODULE, workflowModuleId, "the store is asked about the calling process service");
        assertEquals(PROCESS, bpmnProcessId, "the store is asked about the calling process service");
        return adapterIds;

      }

    };

  }

  /** A log which answers the given adapter ids for its open records, and nothing else. */
  private static TaskDeliveryLog logWithOpenTasksOf(
      final Set<String> adapterIds) {

    return logWithOpenTasksOf(adapterIds, null);

  }

  /**
   * A log which also answers whether it holds open records at all. <code>null</code> is a
   * store which cannot say.
   */
  private static TaskDeliveryLog logWithOpenTasksOf(
      final Set<String> adapterIds,
      final Boolean hasOpenRecords) {

    return new TaskDeliveryLog() {

      @Override
      public Boolean hasOpenRecords(
          final String workflowModuleId,
          final String bpmnProcessId) {

        return hasOpenRecords;

      }

      @Override
      public Optional<TaskDelivery> recordedDelivery(
          final String deliveryKey) {

        return Optional.empty();

      }

      @Override
      public boolean record(
          final TaskDelivery delivery) {

        return true;

      }

      @Override
      public Set<String> adapterIdsOfOpenTasks(
          final String workflowModuleId,
          final String bpmnProcessId) {

        return adapterIds;

      }

    };

  }

  /**
   * What the check reported as a notice.
   */
  private static List<String> infoLoggedBy(
      final Runnable work) {

    return loggedBy(work, ch.qos.logback.classic.Level.INFO);

  }

  private static List<String> loggedBy(
      final Runnable work) {

    return loggedBy(work, ch.qos.logback.classic.Level.WARN);

  }

  /**
   * What the checks reported while the work ran, and only what THIS run added. A check of
   * the start leaves its findings in one collection. A test which asks twice wants to see
   * what the second question produced.
   * <p>
   * The levels of the old log lines map onto the severities of a finding. A notice is asked
   * for on its own. The check under test reports there, and otherwise a warning of a
   * neighbouring check would count as its output.
   */
  private static List<String> loggedBy(
      final Runnable work,
      final ch.qos.logback.classic.Level level) {

    final var before = lastProperties
        .startupFindings()
        .findings()
        .size();
    work.run();
    final var wanted = level == ch.qos.logback.classic.Level.INFO
        ? java.util.Set
            .of(io.vanillabp.integration.adapter.migration.startup.StartupFindings.Severity.NOTICE)
        : java.util.Set
            .of(
                io.vanillabp.integration.adapter.migration.startup.StartupFindings.Severity.WARNING,
                io.vanillabp.integration.adapter.migration.startup.StartupFindings.Severity.ERROR,
                io.vanillabp.integration.adapter.migration.startup.StartupFindings.Severity.REFUSAL);
    final var found = lastProperties
        .startupFindings()
        .findings();
    return found
        .subList(before, found.size())
        .stream()
        .filter(finding -> wanted.contains(finding.severity()))
        .map(finding -> finding.scope() == null
            ? finding.message()
            : "%s: %s".formatted(finding.scope(), finding.message()))
        .toList();

  }

  /**
   * The configuration on which the last process service was built. The collection into
   * which a check reports hangs on it.
   */
  private static MigrationAdapterProperties lastProperties;

  /**
   * A process service whose stores are already resolved. The check runs in this state,
   * because the platform integration calls it after the checks of the outbox and of the
   * delivery log.
   */
  private static MigrationProcessService<Object> serviceWith(
      final MigrationAdapterProperties properties,
      final PhaseTwoOutbox outbox,
      final TaskDeliveryLog deliveryLog) {

    return serviceWith(properties, outbox, deliveryLog, adapter());

  }

  private static MigrationProcessService<Object> serviceWith(
      final MigrationAdapterProperties properties,
      final PhaseTwoOutbox outbox,
      final TaskDeliveryLog deliveryLog,
      final MigratableProcessService<Object> adapter) {

    lastProperties = properties;
    final var service = MigrationProcessService
        .<Object>forBpmnProcess(MODULE, PROCESS, Object.class)
        .properties(properties)
        .aggregatePersistence(persistence())
        .processServices(List
            .of(adapter))
        .phaseTwoOutboxResolver(new PhaseTwoOutboxResolver() {

          @Override
          public PhaseTwoOutbox resolveFor(
              final Class<?> workflowAggregateClass) {

            return outbox;

          }

          @Override
          public String remediesDescription() {

            return "";

          }

          @Override
          public java.util.Collection<PhaseTwoOutbox> allStores() {

            return java.util.List.of(outbox);

          }

        })
        .taskDeliveryLogResolver(
            new io.vanillabp.integration.extension.spi.resolver.TaskDeliveryLogResolver() {

              @Override
              public TaskDeliveryLog resolveFor(
                  final Class<?> workflowAggregateClass) {

                return deliveryLog;

              }

              @Override
              public String remediesDescription() {

                return "";

              }

            })
        .build();
    // resolves both stores the way the own checks of the platform do before this check
    service.validatePhaseTwoOutboxAtStartup();
    service.validateTaskDeliveryLogAtStartup();
    return service;

  }


  @Test
  @DisplayName("Open tasks the BPMS holds and the log has no record of are counted")
  public void openTasksNobodyRemembersAreCounted() {

    final var service = serviceWith(
        properties(List.of()),
        outboxWaitingFor(Set.of()),
        logWithOpenTasksOf(Set.of(), Boolean.FALSE),
        adapter(12L));

    final var output = String.join("\n", infoLoggedBy(service::validatePersistedAdapterIdsAtStartup));

    assertTrue(output.contains("12 "
        + DeliveryRecords.OPEN_TASKS_WITHOUT_A_RECORD), output);
    assertTrue(output.contains("a SECOND time"), output);
    assertTrue(output.contains("keep the guards"), output);
    assertTrue(output.contains(MODULE), output);
    assertTrue(output.contains(PROCESS), output);

  }

  @Test
  @DisplayName("An application which has been running says nothing - its log holds open records")
  public void aRunningApplicationIsQuiet() {

    final var service = serviceWith(
        properties(List.of()),
        outboxWaitingFor(Set.of()),
        logWithOpenTasksOf(Set.of(), Boolean.TRUE),
        adapter(12L));

    assertTrue(
        infoLoggedBy(service::validatePersistedAdapterIdsAtStartup).isEmpty(),
        "a log which remembers open tasks is not the upgrade case");

  }

  @Test
  @DisplayName("A fresh installation says nothing - the BPMS holds nothing open")
  public void aFreshInstallationIsQuiet() {

    final var service = serviceWith(
        properties(List.of()),
        outboxWaitingFor(Set.of()),
        logWithOpenTasksOf(Set.of(), Boolean.FALSE),
        adapter(0L));

    assertTrue(infoLoggedBy(service::validatePersistedAdapterIdsAtStartup).isEmpty());

  }

  @Test
  @DisplayName("Neither side is guessed: a store or a BPMS which cannot say ends the check")
  public void anUnanswerableSideIsQuiet() {

    final var storeCannotSay = serviceWith(
        properties(List.of()),
        outboxWaitingFor(Set.of()),
        logWithOpenTasksOf(Set.of(), null),
        adapter(12L));
    assertTrue(
        infoLoggedBy(storeCannotSay::validatePersistedAdapterIdsAtStartup).isEmpty(),
        "a store which cannot say whether it holds records");

    final var bpmsCannotCount = serviceWith(
        properties(List.of()),
        outboxWaitingFor(Set.of()),
        logWithOpenTasksOf(Set.of(), Boolean.FALSE),
        adapter(null));
    assertTrue(
        infoLoggedBy(bpmsCannotCount::validatePersistedAdapterIdsAtStartup).isEmpty(),
        "a BPMS which cannot count what it holds open");

  }

  @Test
  @DisplayName("An id which entries are waiting for and which is not configured is named, with both readings")
  public void anUnconfiguredIdWithWaitingEntriesIsNamed() {

    final var service = serviceWith(
        properties(List.of()), outboxWaitingFor(Set.of("old-bpms")), logWithOpenTasksOf(Set.of()));

    final var output = String.join("\n", loggedBy(service::validatePersistedAdapterIdsAtStartup));

    assertTrue(output.contains("old-bpms"), output);
    assertTrue(output.contains("RENAMED"), output);
    assertTrue(output.contains("never started"), output);
    assertTrue(output.contains("retired-adapters"), output);
    assertTrue(output.contains(MODULE), output);
    assertTrue(output.contains(PROCESS), output);

  }

  @Test
  @DisplayName("An id which open task records belong to is named with what a rename costs there")
  public void anUnconfiguredIdWithOpenTasksIsNamed() {

    final var service = serviceWith(
        properties(List.of()), outboxWaitingFor(Set.of()), logWithOpenTasksOf(Set.of("old-bpms")));

    final var output = String.join("\n", loggedBy(service::validatePersistedAdapterIdsAtStartup));

    assertTrue(output.contains("old-bpms"), output);
    assertTrue(output.contains("still open"), output);
    assertTrue(output.contains("@WorkflowTask method a second time"), output);

  }

  @Test
  @DisplayName("A retired id is not named - the end of a migration stays quiet")
  public void aRetiredIdIsQuiet() {

    final var service = serviceWith(
        properties(List.of("old-bpms")), outboxWaitingFor(Set.of("old-bpms")), logWithOpenTasksOf(
            Set.of("old-bpms")));

    final var output = String.join("\n", loggedBy(service::validatePersistedAdapterIdsAtStartup));

    assertFalse(output.contains("RENAMED"), output);

  }

  @Test
  @DisplayName("A configured id is never named, however much is waiting for it")
  public void aConfiguredIdIsNeverNamed() {

    final var service = serviceWith(
        properties(List.of()), outboxWaitingFor(Set.of("new-bpms")), logWithOpenTasksOf(Set.of("new-bpms")));

    final var output = String.join("\n", loggedBy(service::validatePersistedAdapterIdsAtStartup));

    assertFalse(output.contains("new-bpms"), output);

  }

  /**
   * A store which answers nothing but the schedule. That is the SPI default, and the outbox
   * of the Spring Boot integration, which is based on gruelbox, does the same with this
   * question.
   */
  private static PhaseTwoOutbox aStoreWhichCannotSay() {

    return new PhaseTwoOutbox() {

      @Override
      public boolean schedule(
          final PhaseTwoCall call) {

        return true;

      }

    };

  }

  /**
   * Dispatches phase two of a START entry which names the given adapter. A store does this
   * with one of the entries it was waiting for. The dispatch fails because the adapter is
   * gone. That failure sends the entry back to the store, and it is not the subject here.
   */
  private static void dispatchAnEntryWaitingFor(
      final MigrationProcessService<Object> service,
      final String adapterId,
      final String workflowAggregateId) {

    assertThrows(
        IllegalStateException.class,
        () -> service
            .executePhaseTwo(
                io.vanillabp.integration.spi.PhaseOperation.START_WORKFLOW,
                workflowAggregateId,
                adapterId,
                Map.of(),
                false));

  }

  @Test
  @DisplayName("A store which cannot answer the start answers when its entry is dispatched")
  public void aStaleIdIsNamedWhenItsEntryIsDispatched() {

    final var service = serviceWith(properties(List.of()), aStoreWhichCannotSay(), logWithOpenTasksOf(Set.of()));
    assertTrue(
        loggedBy(service::validatePersistedAdapterIdsAtStartup).isEmpty(),
        "nothing is invented while booting");

    final var output = String
        .join("\n", loggedBy(() -> dispatchAnEntryWaitingFor(service, "old-bpms", "4711")));

    assertTrue(output.contains("old-bpms"), output);
    assertTrue(output.contains("RENAMED"), output);
    assertTrue(output.contains("waiting phase-two outbox entries"), output);
    assertTrue(output.contains("retired-adapters"), output);
    assertTrue(output.contains(MODULE), output);
    assertTrue(output.contains(PROCESS), output);

  }

  @Test
  @DisplayName("An id the start named is not named again at the dispatch of its entries")
  public void anIdTheStartNamedIsNotNamedTwice() {

    final var service = serviceWith(
        properties(List.of()), outboxWaitingFor(Set.of("old-bpms")), logWithOpenTasksOf(Set.of()));

    assertFalse(loggedBy(service::validatePersistedAdapterIdsAtStartup).isEmpty(), "the start names it");
    assertTrue(
        loggedBy(() -> dispatchAnEntryWaitingFor(service, "old-bpms", "4711")).isEmpty(),
        "a store which answered the start leaves nothing for its dispatches to add");

  }

  /**
   * How many messages the dispatch of the given number of stale entries wrote. They all name
   * one adapter id. A BPMS which was out of reach for an hour leaves this backlog behind.
   */
  private static int messagesWhileDispatchingStaleEntries(
      final int entries) {

    final var service = serviceWith(properties(List.of()), aStoreWhichCannotSay(), logWithOpenTasksOf(Set.of()));

    return loggedBy(() -> {
      for (var entry = 0; entry < entries; entry++) {
        dispatchAnEntryWaitingFor(service, "old-bpms", "aggregate-%d".formatted(entry));
      }
    }).size();

  }

  @Test
  @DisplayName("A backlog of stale entries is worth one message, not one per entry")
  public void aBacklogOfStaleEntriesIsWorthOneMessage() {

    final var oneEntry = messagesWhileDispatchingStaleEntries(1);
    final var aBacklog = messagesWhileDispatchingStaleEntries(500);

    assertEquals(1, oneEntry, "the id an entry waits for is reported once");
    assertEquals(
        oneEntry,
        aBacklog,
        "what this costs belongs to the number of adapter ids, never to the number of entries");

  }

  @Test
  @DisplayName("A store which cannot say leaves the check silent instead of inventing an answer")
  public void aStoreWhichCannotSayIsSilent() {

    // the SPI default of both methods, which is an empty answer
    final var service = serviceWith(
        properties(List.of()), new PhaseTwoOutbox() {

          @Override
          public boolean schedule(
              final PhaseTwoCall call) {

            return true;

          }

        }, new TaskDeliveryLog() {

          @Override
          public Optional<TaskDelivery> recordedDelivery(
              final String deliveryKey) {

            return Optional.empty();

          }

          @Override
          public boolean record(
              final TaskDelivery delivery) {

            return true;

          }

        });

    final var output = String.join("\n", loggedBy(service::validatePersistedAdapterIdsAtStartup));

    assertFalse(output.contains("RENAMED"), output);

  }

  /**
   * What a start asks the two stores and the BPMS, by name.
   * <p>
   * The three questions of this check are answered from tables and from a BPMS. These grow
   * with everything the application ever did. So all three could get slower the longer it
   * runs. Their number must not grow (see decision 19 in the repository's DECISIONS.md).
   *
   * @param openTasks What the BPMS reports as open
   * @param pendingIds The adapter ids the outbox is waiting for
   * @param openIds The adapter ids the delivery log holds open records for
   * @return The questions asked, by name
   */
  private static Map<String, Integer> questionsOfAStart(
      final Long openTasks,
      final Set<String> pendingIds,
      final Set<String> openIds,
      final Boolean hasOpenRecords) {

    final var questions = new java.util.TreeMap<String, Integer>();
    final var outbox = new PhaseTwoOutbox() {

      @Override
      public boolean schedule(
          final PhaseTwoCall call) {

        return true;

      }

      @Override
      public Set<String> adapterIdsOfPendingCalls(
          final String workflowModuleId,
          final String bpmnProcessId) {

        questions.merge("adapterIdsOfPendingCalls", 1, Integer::sum);
        return pendingIds;

      }

    };
    final var deliveryLog = new TaskDeliveryLog() {

      @Override
      public Boolean hasOpenRecords(
          final String workflowModuleId,
          final String bpmnProcessId) {

        questions.merge("hasOpenRecords", 1, Integer::sum);
        return hasOpenRecords;

      }

      @Override
      public Set<String> adapterIdsOfOpenTasks(
          final String workflowModuleId,
          final String bpmnProcessId) {

        questions.merge("adapterIdsOfOpenTasks", 1, Integer::sum);
        return openIds;

      }

      @Override
      public Optional<TaskDelivery> recordedDelivery(
          final String deliveryKey) {

        return Optional.empty();

      }

      @Override
      public boolean record(
          final TaskDelivery delivery) {

        return true;

      }

    };
    serviceWith(properties(List.of()), outbox, deliveryLog, adapter(openTasks, questions))
        .validatePersistedAdapterIdsAtStartup();
    return questions;

  }

  @Test
  @DisplayName("A start asks the same questions whether the past left nothing or a great deal behind")
  public void theQuestionsDoNotDependOnWhatThePastLeftBehind() {

    // both of them are an application which was upgraded from version 1. So neither log
    // remembers an open task yet. What differs is how much the past left behind
    final var onTheDayAfterTheUpgrade = questionsOfAStart(0L, Set.of(), Set.of(), Boolean.FALSE);
    final var twoYearsOfIt = questionsOfAStart(
        84_000L,
        Set.of("new-bpms"),
        Set.of("new-bpms"),
        Boolean.FALSE);

    assertEquals(
        onTheDayAfterTheUpgrade,
        twoYearsOfIt,
        "what a start asks belongs to the application's shape, never to its history");

  }

}
