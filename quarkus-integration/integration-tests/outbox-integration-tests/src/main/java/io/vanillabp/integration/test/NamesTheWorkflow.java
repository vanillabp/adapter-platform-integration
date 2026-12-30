package io.vanillabp.integration.test;

import io.vanillabp.bpmsdouble.DummyPhaseTwoListener;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Lets the BPMS double give every workflow an id of its own, as a real BPMS does. Only a test
 * which reads that id adds this class to its application.
 */
@ApplicationScoped
public class NamesTheWorkflow implements DummyPhaseTwoListener {

  @Override
  public void startedWorkflowPhaseTwo(
      final Object workflowAggregateId) {
    // the listener of the test application records it
  }

  @Override
  public String workflowIdOf(
      final String adapterId,
      final Object workflowAggregateId) {

    return "instance-%s".formatted(workflowAggregateId);

  }

}
