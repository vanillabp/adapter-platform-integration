package io.vanillabp.integration.deployment.config;

import java.util.HashSet;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.eclipse.microprofile.config.ConfigProvider;

import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.arc.deployment.SyntheticBeanBuildItem;
import io.quarkus.arc.deployment.UnremovableBeanBuildItem;
import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.ExecutionTime;
import io.quarkus.deployment.annotations.Record;
import io.quarkus.deployment.builditem.ObjectSubstitutionBuildItem;
import io.quarkus.deployment.builditem.StaticInitConfigBuilderBuildItem;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.spi.AdapterConfigurationKeys;
import io.vanillabp.integration.adapter.spi.MigratableProcessService;
import io.vanillabp.integration.deployment.processservice.VanillaBpMigratableProcessServiceBuildItem;
import io.vanillabp.integration.deployment.workflowmodule.VanillaBpWorkflowModulesBuildItem;
import io.vanillabp.integration.deployment.workflowmodule.WorkflowModuleSpecificConfigBuilderBuildItem;
import io.vanillabp.integration.extension.spi.settings.VanillaBpSettings;
import io.vanillabp.integration.runtime.config.KeysBelowAdapterIdsCheck;
import io.vanillabp.integration.runtime.config.MigrationAdapterPropertiesRecorder;
import io.vanillabp.integration.runtime.config.UnknownKeysAreCheckedAtRuntimeInit;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Build step processor of the VanillaBP extension. It builds the
 * {@link MigrationAdapterProperties} bean.
 */
public class ConfigBuildStepProcessor {

  /**
   * Quarkus builds this processor while it augments the application and calls the build step
   * below on it. Nothing else builds it, and the step keeps no state in it.
   */
  public ConfigBuildStepProcessor() {
  }

  /**
   * Records the work which builds and validates the {@link MigrationAdapterProperties}
   * object when the application starts. It publishes the object as a bean, and the generated
   * process services inject it. The properties are runtime configuration. So the build can
   * prepare the check, but it cannot run it.
   *
   * @param capabilities The capabilities of all extensions available in the project
   * @param processServicesProvidedByAdapters All {@link MigratableProcessService} beans provided by VanillaBP adapter extensions
   * @param configsBuilt The build item for workflow module configurations as a dependency for this build step
   * @param substitutionsProvided All object substitutions as a dependency for this build step
   * @param workflowModulesFound Information about all workflow modules found in the project
   * @param syntheticBeanBuildItemBuildProducer Producer used to publish the properties as a bean
   *          the generated process services inject
   * @param migrationAdapterPropertiesRecorder Recorder for {@link MigrationAdapterProperties} objects
   * @return The item a step generating beans which inject the properties waits for
   */
  @Record(ExecutionTime.RUNTIME_INIT)
  @BuildStep
  MigrationAdapterPropertiesBuildItem buildMigrationAdapterProperties(
      final Capabilities capabilities,
      final List<VanillaBpMigratableProcessServiceBuildItem> processServicesProvidedByAdapters,
      final WorkflowModuleSpecificConfigBuilderBuildItem configsBuilt,
      final List<ObjectSubstitutionBuildItem> substitutionsProvided,
      final VanillaBpWorkflowModulesBuildItem workflowModulesFound,
      final BuildProducer<SyntheticBeanBuildItem> syntheticBeanBuildItemBuildProducer,
      final MigrationAdapterPropertiesRecorder migrationAdapterPropertiesRecorder) {

    refuseKeysWhichOnlyExistOnSpringBoot();

    final var adapterTypesOfProcessServicesProvidedByAdapters = processServicesProvidedByAdapters
        .stream()
        .map(VanillaBpMigratableProcessServiceBuildItem::getAdapterType)
        .collect(Collectors.toCollection(HashSet::new)); // pass items to a serializable kind of set

    // check for consistent configuration
    final var migrationAdapterProperties = migrationAdapterPropertiesRecorder.recordMigrationProperties(
        new HashSet<>(capabilities.getCapabilities()), // pass items to a serializable kind of set
        new HashSet<>(workflowModulesFound.getWorkflowModules()), // pass items to a serializable kind of set
        adapterTypesOfProcessServicesProvidedByAdapters);

    // build properties as a CDI bean for injection into generated ProcessService beans. An
    // extension injects the same object as the view of the extension SPI, so that it needs
    // no class of the core.
    syntheticBeanBuildItemBuildProducer
        .produce(
            SyntheticBeanBuildItem
                .configure(MigrationAdapterProperties.class)
                .addType(MigrationAdapterProperties.class)
                .addType(VanillaBpSettings.class)
                .scope(ApplicationScoped.class)
                .runtimeValue(migrationAdapterProperties)
                .setRuntimeInit()
                .done());

    return new MigrationAdapterPropertiesBuildItem();

  }

  /**
   * Leaves the check for unknown keys below <code>vanillabp</code> to the runtime
   * configuration, which knows the mappings of every part. The static-init configuration knows
   * only the mappings which a bean injects. So it would end the start on correct keys of the
   * platform and of the other adapters. See decision 155 in the repository's DECISIONS.md.
   *
   * @return The builder which the static-init configuration runs
   */
  @BuildStep
  StaticInitConfigBuilderBuildItem checkUnknownKeysAtRuntimeInitOnly() {

    return new StaticInitConfigBuilderBuildItem(UnknownKeysAreCheckedAtRuntimeInit.class);

  }

  /**
   * Registers the check for keys below an adapter id whose type does not read them. It runs
   * when the application starts, because the ids and their types are runtime configuration.
   *
   * @return The bean with the check. Nothing injects it, the startup event drives it
   */
  @BuildStep
  AdditionalBeanBuildItem checkKeysBelowAdapterIds() {

    return AdditionalBeanBuildItem
        .builder()
        .addBeanClass(KeysBelowAdapterIdsCheck.class)
        .setUnremovable()
        .build();

  }

  /**
   * Keeps the beans with which the adapters name the keys they read. No application injects
   * them. {@link KeysBelowAdapterIdsCheck} looks them up, so ArC would remove them as unused.
   *
   * @return The unremovable-bean build item
   */
  @BuildStep
  UnremovableBeanBuildItem keepTheKeysOfTheAdapters() {

    return UnremovableBeanBuildItem.beanTypes(AdapterConfigurationKeys.class);

  }

  /**
   * The section of the gruelbox store. This store runs on Spring Boot, not on Quarkus. The
   * name is written out here because the class which holds it lives in another repository.
   * {@code GruelboxKeyIsRefusedOnQuarkusTest} names the key as well. It fails if the two
   * ever differ.
   */
  private static final String GRUELBOX_SECTION = "vanillabp.outbox.gruelbox.";

  /**
   * Ends the build of an application which configures something Quarkus does not have.
   * <p>
   * Without this check, SmallRye answers such a key with <code>SRCFG00050</code> and the name
   * of the key. That is true, but it tells nobody what to do. The key is not a typo. It is a
   * real setting, and it belongs to the other platform. The check runs while the application
   * is augmented. So it reports before the SmallRye validation does.
   *
   * @throws IllegalStateException Naming every key found and what to write instead
   */
  private static void refuseKeysWhichOnlyExistOnSpringBoot() {

    final var keysOfTheOtherPlatform = new TreeSet<String>();
    ConfigProvider
        .getConfig()
        .getPropertyNames()
        .forEach(propertyName -> {
          if (propertyName.startsWith(GRUELBOX_SECTION)) {
            keysOfTheOtherPlatform.add(propertyName);
          }
        });
    if (keysOfTheOtherPlatform.isEmpty()) {
      return;
    }
    throw new IllegalStateException(
        """
            These keys configure the gruelbox outbox store, and no such store exists on Quarkus:
              %s
            It runs on Spring Boot alone, because it needs the Spring transaction manager \
            gruelbox is written against, and it is not part of VanillaBP at all - the artifact \
            'io.vanillabp:gruelbox-phase-two-outbox' carries it. Remove the keys and \
            let VanillaBP store the phase-two entries itself: it writes them into the table of \
            'vanillabp.outbox.jdbc.*' where the application has a data source, and into the \
            collection of 'vanillabp.outbox.mongo.*' where it has MongoDB."""
            .formatted(String.join("\n  ", keysOfTheOtherPlatform)));

  }

}
