package io.vanillabp.integration.test.config;

import static io.vanillabp.integration.test.utils.AssertException.exceptionHavingMessage;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.runtime.workflowmodule.WorkflowModule;
import io.vanillabp.integration.test.adapter.DummyAdapters;
import io.vanillabp.integration.test.adapter.TestMigratableProcessService;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A key of the platform which holds a time takes an ISO-8601 duration only on Quarkus. A number
 * without a unit, which Quarkus used to read as seconds, and a short form such as
 * <code>10m</code> end the start. The message names every such key at once, and the same words
 * as on Spring Boot.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TimesNotWrittenAsIsoDurationsEndTheStartTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .setArchiveProducer(() -> ShrinkWrap
          .create(JavaArchive.class)
          .addPackage("io.vanillabp.integration.test.samples.sample")
          .addAsResource("times-not-written-as-iso-durations/application.yaml", "application.yaml")
          .addAsResource("workflow-module-descriptor/workflow-module", WorkflowModule.METAINF_WORKFLOWMODULE)
          .addClass(DummyAdapters.class)
          .addClass(TestMigratableProcessService.class))
      .addBuildChainCustomizer(DummyAdapters.oneDummyAdapter())
      .assertException(exceptionHavingMessage(IllegalStateException.class,
          """
              A key which holds a time takes an ISO-8601 duration only, such as 'PT10S', 'PT5M' or 'P7D'. \
              Spring Boot and Quarkus read the other forms differently, so VanillaBP reads none of them. \
              Change these values:
                'vanillabp.delivery.retention' is '7d'. Write it as an ISO-8601 duration: 'P7D'.
                'vanillabp.outbox.poll-interval' is 1500, a number without a unit. Spring Boot reads such a number as milliseconds and Quarkus as seconds, so VanillaBP reads neither. Write an ISO-8601 duration: 'PT1.5S' if you meant 1500 milliseconds, or 'PT25M' if you meant 1500 seconds.
                'vanillabp.workflow-adapter-cache.time-to-live' is 'PT0S', which is zero. Write one millisecond or longer, such as 'PT5S'.
                'vanillabp.workflow-modules.test-module.workflows.TestProcess.messages.ContractSigned.message-time-to-live' is '10m'. Write it as an ISO-8601 duration: 'PT10M'.
                'vanillabp.workflow-modules.test-module.workflows.TestProcess.tasks.sign.delivery.max-task-age' is '-PT1H', which is negative. Write 'PT0S' or more."""));

  @Test
  public void timesNotWrittenAsIsoDurationsEndTheStart() {
    // never runs, because the start ends with the expected exception
  }

}
