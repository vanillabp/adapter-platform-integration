package io.vanillabp.integration.test.adapter;

import java.util.List;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.runtime.workflowmodule.WorkflowModule;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * With three adapter types in one application, a key below the id of a type which does not read
 * it ends the start. The mapping of another adapter knows the key, so SmallRye accepts it. It is
 * reported also where TWO other types read it. {@link KeysOfThreeAdapterTypesStartTest} starts
 * with the same types and every key at its place.
 */
@ExtendWith(SuppressOutputExtension.class)
public class AKeyBelowAnotherAdapterTypeEndsTheStartTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .setArchiveProducer(() -> ShrinkWrap
          .create(JavaArchive.class)
          .addPackage("io.vanillabp.integration.test.samples.sample")
          .addAsResource("three-adapter-types/application-with-misplaced-keys.yaml", "application.yaml")
          .addAsResource("workflow-module-descriptor/workflow-module", WorkflowModule.METAINF_WORKFLOWMODULE)
          .addClasses(
              KeysOfThreeAdapterTypes.class, KeysOfThreeAdapterTypes.Overlay.class,
              KeysOfThreeAdapterTypes.AdapterKeys.class, KeysOfThreeAdapterTypes.JobExecutor.class,
              KeysOfThreeAdapterTypes.EngineProcessService.class)
          .addClass(DummyAdapters.class)
          .addClass(TestPhaseTwoOutbox.class)
          .addClass(TestAdapterDeploymentService.class)
          .addClass(TestAdapterDeploymentServiceProducer.class)
          .addClass(TestMigratableProcessService.class))
      .addBuildChainCustomizer(DummyAdapters.adaptersOfTypes("dummy", "engine", "derived"))
      .assertException(throwable -> {
        final var message = new StringBuilder();
        for (var cause = throwable; cause != null; cause = cause.getCause()) {
          message
              .append(cause.getMessage())
              .append('\n');
        }
        List
            .of(
                "These 2 keys stand below an adapter id which does not read them.",
                "vanillabp.adapters.test.job-executor.lock-time (",
                "Adapter 'test' has the type 'dummy', and that type does not read 'job-executor.lock-time' there.",
                "At this level, only an adapter of type 'derived' or 'engine' reads it.",
                "Write it below 'd1' or 'e1', or remove it.",
                "Adapter 'd1' has the type 'derived', and that type does not read 'connection' there.")
            .forEach(expected -> Assertions
                .assertTrue(message.indexOf(expected) >= 0, "expected\n%s\nin\n%s".formatted(expected, message)));
      });

  @Test
  public void theStartEnds() {
    // never runs, because the start ends
  }

}
