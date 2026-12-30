package io.vanillabp.integration.test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import io.vanillabp.bpmsdouble.DummyTaskAwarenessSource;
import io.vanillabp.integration.adapter.spi.WorkflowAwareness;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * The BPMS a test about started workflows talks to. It answers what the test says, and remembers
 * which workflows it was asked about.
 */
@ApplicationScoped
public class TheBpmsAnswers implements DummyTaskAwarenessSource {

  /** What the next question is answered with. */
  public static volatile WorkflowAwareness answer = WorkflowAwareness.UNKNOWN_TO_BPMS;

  /** The aggregates of the workflows it was asked about. */
  public static final List<Object> ASKED_ABOUT = new CopyOnWriteArrayList<>();

  @Override
  public WorkflowAwareness awarenessOfTask(
      final String adapterId,
      final Object workflowAggregateId,
      final String taskId) {

    return null;

  }

  @Override
  public WorkflowAwareness awarenessOfWorkflow(
      final String adapterId,
      final Object workflowAggregateId) {

    ASKED_ABOUT.add(workflowAggregateId);
    return answer;

  }

}
