package io.vanillabp.integration.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.sql.DataSource;

import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.mongodb.client.MongoClient;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.common.annotation.Identifier;
import io.vanillabp.integration.adapter.migration.idempotency.IdempotentCallStoreChoice;
import io.vanillabp.integration.spi.IdempotentCalls;
import io.vanillabp.integration.spi.IdempotentCalls.Guarantee;
import io.vanillabp.integration.test.mixed.JpaAggregate;
import io.vanillabp.integration.test.mixed.JpaWorkflowService;
import io.vanillabp.integration.test.mixed.MixedTaskWiringSource;
import io.vanillabp.integration.test.mixed.MongoAggregate;
import io.vanillabp.integration.test.mixed.MongoWorkflowService;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.inject.Inject;

/**
 * An application with a relational database and MongoDB. The database which it chose serves the bean
 * without a name, and the other one is injected by its name.
 */
@ExtendWith(SuppressOutputExtension.class)
public class IdempotentCallsWithTwoDatabasesTest {

  private static final String MONGO_DATABASE = "idempotent-calls-mixed-it";

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(jar -> jar
          .addAsResource("application.yaml")
          .addClass(JpaAggregate.class)
          .addClass(JpaWorkflowService.class)
          .addClass(MongoAggregate.class)
          .addClass(MongoWorkflowService.class)
          .addClass(MixedTaskWiringSource.class)
          .addAsResource(new StringAsset("not parsed by the dummy adapter"), "processes/dummy/JpaProcess.bpmn")
          .addAsResource(new StringAsset("not parsed by the dummy adapter"), "processes/dummy/MongoProcess.bpmn")
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"))
      .overrideConfigKey("quarkus.mongodb.database", MONGO_DATABASE)
      .overrideConfigKey("quarkus.datasource.jdbc.url", "jdbc:h2:mem:idempotent-calls-mixed;DB_CLOSE_DELAY=-1")
      .overrideConfigKey("vanillabp.idempotency.default-store", "mongo")
      .overrideConfigKey("vanillabp.idempotency.table", "CALLS_OF_THIS_TEST");

  @Inject
  IdempotentCalls chosen;

  @Inject
  @Identifier(IdempotentCallStoreChoice.JDBC_BEAN)
  IdempotentCalls onTheDataSource;

  @Inject
  MongoClient mongoClient;

  @Inject
  DataSource dataSource;

  @Test
  @DisplayName("One key is reserved once per database")
  public void oneKeyPerDatabase() throws Exception {

    QuarkusTransaction.requiringNew().run(() -> {
      assertTrue(chosen.firstTimeForKey("in-both", Guarantee.AT_LEAST_ONCE));
      assertTrue(onTheDataSource.firstTimeForKey("in-both", Guarantee.AT_LEAST_ONCE));
      assertFalse(chosen.firstTimeForKey("in-both", Guarantee.AT_LEAST_ONCE));
    });

    assertEquals(
        1,
        mongoClient
            .getDatabase(MONGO_DATABASE)
            .getCollection("vanillabp-idempotent-calls")
            .countDocuments());
    try (var connection = dataSource.getConnection(); var statement = connection.createStatement(); var rows = statement
        .executeQuery("SELECT CALL_KEY FROM CALLS_OF_THIS_TEST")) {
      assertTrue(rows.next());
      assertEquals("in-both", rows.getString(1));
    }

  }

}
