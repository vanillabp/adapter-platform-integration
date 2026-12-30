package io.vanillabp.migration.test.workflowtask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.slf4j.MDC;

import io.vanillabp.integration.adapter.migration.processservice.MigrationProcessService;
import io.vanillabp.integration.adapter.migration.workflowtask.WorkflowTaskRegistry;
import io.vanillabp.integration.adapter.spi.version.ProcessVersionCatalog;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.adapter.spi.workflowtask.MultiInstanceValue;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskOutcome;
import io.vanillabp.integration.spi.TransactionRunner;
import io.vanillabp.integration.spi.observability.LogContext;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.service.BpmnProcess;
import io.vanillabp.spi.service.WorkflowService;
import io.vanillabp.spi.service.WorkflowTask;

/**
 * What the logging context of a delivery says about the rounds of a multi-instance element. The
 * deployed model says whether the task iterates, and the BPMS says which round it is. An adapter
 * may have to ask its BPMS for that, so it is only asked where there is something to answer.
 * Nobody reads the trail in this test, so what is seen here is what an application gets.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TheIterationInTheLogContextTest {

  private static final String MODULE = "test-module";

  private static final String ADAPTER = "c7";

  public static class Aggregate {
  }

  @WorkflowService(
      workflowAggregateClass = Aggregate.class,
      bpmnProcess = @BpmnProcess(bpmnProcessId = "Top"),
      secondaryBpmnProcesses = @BpmnProcess(bpmnProcessId = "Called"))
  public static class Packing {

    @WorkflowTask(taskDefinition = "pack")
    public void pack() {

    }

  }

  private final AtomicReference<String> duringTheDelivery = new AtomicReference<>();

  private final AtomicInteger asked = new AtomicInteger();

  private final Map<String, MultiInstanceValue> toldByTheBpms = new LinkedHashMap<>();

  private String deliveredVersion = "3";

  private WorkflowTaskRegistry registry;

  @BeforeEach
  public void registerTheWorkflow() {

    registry = new WorkflowTaskRegistry(Mockito.mock(TransactionRunner.class));
    register("Top");
    register("Called");

  }

  @SuppressWarnings({
      "unchecked", "rawtypes"
  })
  private void register(
      final String process) {

    final var processService = Mockito.mock(MigrationProcessService.class);
    Mockito.when(processService.getWorkflowAggregateClass()).thenReturn((Class) Aggregate.class);
    Mockito
        .when(processService.executeWorkflowTask(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(call -> {
          duringTheDelivery.set(MDC.get(LogContext.MULTI_INSTANCE));
          return WorkflowTaskOutcome.completed();
        });
    registry
        .registerWorkflowService(MODULE, process, Packing.class, Packing::new, type -> null, processService);

  }

  private void deploy(
      final String process,
      final String... multiInstanceElements) {

    registry.registerProcessVersions(ADAPTER, MODULE, process, Mockito.mock(ProcessVersionCatalog.class));
    registry
        .validateTaskWiring(
            ADAPTER,
            MODULE,
            process,
            List
                .of(
                    new BpmnTaskSpec("Activity_pack", "pack")
                        .withMultiInstanceElements(List.of(multiInstanceElements))));
    registry.registerDeployedVersion(ADAPTER, MODULE, process, "3");

  }

  private void deliver(
      final String process) {

    registry.invokeWorkflowTask(MODULE, process, new TaskInvocationContext() {

      @Override
      public String getTaskDefinition() {
        return "pack";
      }

      @Override
      public String getWorkflowAggregateId() {
        return "4711";
      }

      @Override
      public String getAdapterId() {
        return ADAPTER;
      }

      @Override
      public String getProcessVersion() {
        return deliveredVersion;
      }

      @Override
      public Map<String, MultiInstanceValue> getMultiInstances() {
        asked.incrementAndGet();
        return toldByTheBpms;
      }

    });

  }

  @Test
  @DisplayName("A task which iterates names its round")
  public void aTaskWhichIterates() {

    deploy("Top", "Orders", "Items");
    toldByTheBpms.put("Orders", new MultiInstanceValue("order-1", 0, 2));
    toldByTheBpms.put("Items", new MultiInstanceValue(null, 4, 5));

    deliver("Top");

    assertEquals(
        "Orders[index 0, total 2, element of type String], Items[index 4, total 5, no element]",
        duringTheDelivery.get());

  }

  @Test
  @DisplayName("A round the BPMS does not tell is named as missing")
  public void aRoundTheBpmsDoesNotTell() {

    deploy("Top", "Orders");

    deliver("Top");

    assertEquals("Orders[the BPMS names no iteration]", duringTheDelivery.get());

  }

  @Test
  @DisplayName("A task which iterates nowhere has no such key, and the BPMS is not asked")
  public void aTaskWhichIteratesNowhere() {

    deploy("Top");

    deliver("Top");

    assertNull(duringTheDelivery.get());
    assertEquals(0, asked.get(), "the adapter was asked although the model says there is nothing to tell");

  }

  @Test
  @DisplayName("A called process names the round of its caller")
  public void aCalledProcess() {

    deploy("Top");
    deploy("Called");
    toldByTheBpms.put("EveryParcel", new MultiInstanceValue(null, 1, -1));

    deliver("Called");

    assertEquals("EveryParcel[index 1, total not given by the BPMS, no element]", duringTheDelivery.get());

  }

  @Test
  @DisplayName("A delivery of an older version is not measured against the deployed model")
  public void aDeliveryOfAnOlderVersion() {

    deploy("Top", "Orders");
    deliveredVersion = "2";

    deliver("Top");

    assertNull(duringTheDelivery.get(), "the older model may have no such element");
    assertTrue(MDC.getCopyOfContextMap() == null || MDC.getCopyOfContextMap().isEmpty());

  }

}
