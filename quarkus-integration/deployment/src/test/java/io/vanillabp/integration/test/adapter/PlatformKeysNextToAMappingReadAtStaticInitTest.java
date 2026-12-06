package io.vanillabp.integration.test.adapter;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.runtime.workflowmodule.WorkflowModule;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.inject.Inject;

/**
 * An adapter which injects its mapping of <code>vanillabp</code> does not make the keys of the
 * platform unknown.
 * <p>
 * Injected, the mapping is part of the static-init configuration, and there it is the only
 * mapping of <code>vanillabp</code>. Without the platform's builder
 * {@code UnknownKeysAreCheckedAtRuntimeInit}, SmallRye ended the start there on
 * <code>vanillabp.prioritized-adapters</code> and every other key of the platform. The
 * runtime configuration knows all mappings and finds every key of this file read.
 * {@link TypoNextToAMappingReadAtStaticInitTest} shows that a typo still ends the start.
 */
@ExtendWith(SuppressOutputExtension.class)
public class PlatformKeysNextToAMappingReadAtStaticInitTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .setArchiveProducer(() -> ShrinkWrap
          .create(JavaArchive.class)
          .addPackage("io.vanillabp.integration.test.samples.sample")
          .addAsResource("mapping-read-at-static-init/application.yaml", "application.yaml")
          .addAsResource("workflow-module-descriptor/workflow-module", WorkflowModule.METAINF_WORKFLOWMODULE)
          .addClass(MappingReadAtStaticInit.class)
          .addClass(DummyAdapters.class)
          .addClass(TestPhaseTwoOutbox.class)
          .addClass(TestAdapterDeploymentService.class)
          .addClass(TestAdapterDeploymentServiceProducer.class)
          .addClass(TestMigratableProcessService.class))
      .addBuildChainCustomizer(DummyAdapters.oneDummyAdapter());

  @Inject
  MappingReadAtStaticInit mappingReadAtStaticInit;

  @Test
  public void theApplicationStartsAndTheAdapterReadsItsKey() {

    Assertions.assertEquals(
        "somewhere",
        mappingReadAtStaticInit
            .adapters()
            .get("test")
            .connection()
            .orElseThrow());

  }

}
