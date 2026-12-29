package io.vanillabp.integration.test.adapter;

import java.util.Map;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.runtime.workflowmodule.WorkflowModule;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.inject.Inject;

/**
 * Three adapter types in one application, each with its keys below its own id, start. The
 * counterpart of {@link AKeyBelowAnotherAdapterTypeEndsTheStartTest}.
 */
@ExtendWith(SuppressOutputExtension.class)
public class KeysOfThreeAdapterTypesStartTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .setArchiveProducer(() -> ShrinkWrap
          .create(JavaArchive.class)
          .addPackage("io.vanillabp.integration.test.samples.sample")
          .addAsResource("three-adapter-types/application.yaml", "application.yaml")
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
      .addBuildChainCustomizer(DummyAdapters.adaptersOfTypes("dummy", "engine", "derived"));

  @Inject
  MigrationAdapterProperties properties;

  @Test
  public void theApplicationStarts() {

    Assertions.assertEquals(
        Map.of("test", "dummy", "e1", "engine", "d1", "derived"),
        properties.adapterTypes());

  }

}
