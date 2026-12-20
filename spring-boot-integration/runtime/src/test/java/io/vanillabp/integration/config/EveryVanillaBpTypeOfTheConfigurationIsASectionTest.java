package io.vanillabp.integration.config;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties;
import io.vanillabp.integration.adapter.migration.config.WorkflowAdapterProperties;
import io.vanillabp.integration.adapter.migration.config.WorkflowModuleAdapterProperties;
import io.vanillabp.integration.test.utils.ConfigurationSections;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Whether every type of VanillaBP in the configuration of the platform is a section.
 * <p>
 * {@link EmptySections} binds each such type as a section, so that a section written as
 * <code>{}</code> keeps the keys another property source sets below it. That only works
 * while no type of VanillaBP is a single value, because a single value has no keys below it.
 * The adapters run the same check on their own overlay classes.
 */
@ExtendWith(SuppressOutputExtension.class)
public class EveryVanillaBpTypeOfTheConfigurationIsASectionTest {

  @Test
  @DisplayName("No type of VanillaBP below 'vanillabp' is bound as a single value")
  public void noTypeOfVanillaBpIsASingleValue() {

    final var found = ConfigurationSections.singleValuesOfVanillaBp(VanillaBpConfigurationProperties.class);

    assertTrue(found.isEmpty(), ConfigurationSections.describeSingleValues(found));

  }

  @Test
  @DisplayName("The walk really reaches the nested sections")
  public void theWalkReachesWhatItClaimsTo() {

    final var sections = ConfigurationSections.sectionsOf(VanillaBpConfigurationProperties.class);

    // one section of each shape: a plain one, one behind a map, and one behind two maps. A
    // walk which quietly stops early fails here. Otherwise it would find nothing, and the
    // configuration would look as if it kept the rule
    assertTrue(sections.contains(PhaseTwoOutboxProperties.class), sections.toString());
    assertTrue(sections.contains(WorkflowModuleAdapterProperties.class), sections.toString());
    assertTrue(sections.contains(WorkflowAdapterProperties.class), sections.toString());

  }

}
