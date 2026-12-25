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
 * A typo below <code>vanillabp</code> ends the start, also where an adapter injects its
 * mapping of <code>vanillabp</code>.
 * <p>
 * The static-init configuration leaves keys below <code>vanillabp</code> alone, because it
 * does not know every mapping (see {@link PlatformKeysNextToAMappingReadAtStaticInitTest}).
 * The runtime configuration knows them all. It names both typos of the file: one in the
 * section of an adapter, and one in a section of the platform.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TypoNextToAMappingReadAtStaticInitTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .setArchiveProducer(() -> ShrinkWrap
          .create(JavaArchive.class)
          .addPackage("io.vanillabp.integration.test.samples.sample")
          .addAsResource("mapping-read-at-static-init/application-with-typos.yaml", "application.yaml")
          .addAsResource("workflow-module-descriptor/workflow-module", WorkflowModule.METAINF_WORKFLOWMODULE)
          .addClass(MappingReadAtStaticInit.class)
          .addClass(DummyAdapters.class)
          .addClass(TestPhaseTwoOutbox.class)
          .addClass(TestAdapterDeploymentService.class)
          .addClass(TestAdapterDeploymentServiceProducer.class)
          .addClass(TestMigratableProcessService.class))
      .addBuildChainCustomizer(DummyAdapters.oneDummyAdapter())
      .assertException(throwable -> {
        var message = "";
        for (var cause = throwable; cause != null; cause = cause.getCause()) {
          message += cause.getMessage()
              + "\n";
        }
        Assertions.assertTrue(
            message.contains("vanillabp.adapters.test.conection in "),
            "expected the typo in the adapter section to be named but got:\n"
                + message);
        Assertions.assertTrue(
            message.contains(
                "vanillabp.workflow-modules.test-module.workflows.SampleWorkflowService.prioritised-adapters[0] in "),
            "expected the typo in the workflow section to be named but got:\n"
                + message);
        // the keys which are read are not reported, although the static-init configuration
        // does not know the mapping of most of them. SmallRye writes "<key> in <source>",
        // and for a list "<key>[<index>] in <source>". So this one looks for the key alone
        Assertions.assertFalse(
            message.contains("vanillabp.prioritized-adapters"),
            "expected a key of the platform not to be reported but got:\n"
                + message);
      });

  /**
   * The injection is what puts the mapping into the static-init configuration. Without it,
   * Quarkus checks the keys in the runtime configuration only, and this test would prove
   * nothing.
   */
  @Inject
  MappingReadAtStaticInit mappingReadAtStaticInit;

  @Test
  public void theStartEnds() {
    // never runs, because the start ends
  }

}
