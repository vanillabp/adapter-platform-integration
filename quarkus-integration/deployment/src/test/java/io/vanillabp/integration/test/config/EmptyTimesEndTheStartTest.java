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
 * An empty value of a key which holds a time ends the start on Quarkus, as it does on Spring
 * Boot. SmallRye drops an empty value, so without the check the default would win without a
 * word. The message names each key, and the default a key keeps when it is removed.
 */
@ExtendWith(SuppressOutputExtension.class)
public class EmptyTimesEndTheStartTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .setArchiveProducer(() -> ShrinkWrap
          .create(JavaArchive.class)
          .addPackage("io.vanillabp.integration.test.samples.sample")
          .addAsResource("empty-times/application.yaml", "application.yaml")
          .addAsResource("workflow-module-descriptor/workflow-module", WorkflowModule.METAINF_WORKFLOWMODULE)
          .addClass(DummyAdapters.class)
          .addClass(TestMigratableProcessService.class))
      .addBuildChainCustomizer(DummyAdapters.oneDummyAdapter())
      .assertException(exceptionHavingMessage(IllegalStateException.class,
          """
              A key which holds a time takes an ISO-8601 duration only, such as 'PT10S', 'PT5M' or 'P7D'. \
              Spring Boot and Quarkus read the other forms differently, so VanillaBP reads none of them. \
              Change these values:
                'vanillabp.delivery.max-task-age' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'P30D'.
                'vanillabp.metrics.gauge-cache' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT10S'.
                'vanillabp.outbox.poll-interval' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT10S'.
                'vanillabp.workflow-modules.test-module.message-time-to-live' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key.
                'vanillabp.workflow-modules.test-module.workflows.TestProcess.tasks.sign.delivery.max-task-age' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key."""));

  @Test
  public void emptyTimesEndTheStart() {
    // never runs, because the start ends with the expected exception
  }

}
