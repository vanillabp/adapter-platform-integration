package io.vanillabp.migration.test.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.vanillabp.integration.adapter.migration.outbox.DispatchLease;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A renewal may already be on its way to the database when its dispatch ends. The dispatch then marks
 * the entry as done, and the renewal finds no row to renew. Nobody took the entry over, so nothing may
 * say that another node did.
 */
@ExtendWith(SuppressOutputExtension.class)
public class ARenewalWhichMeetsTheEndOfItsDispatchTest {

  private static final Duration UNTIL_IT_HAPPENED = Duration.ofSeconds(30);

  private final ListAppender<ILoggingEvent> whatWasLogged = new ListAppender<>();

  private final Logger leaseLog = (Logger) LoggerFactory.getLogger(DispatchLease.class);

  private final DispatchLease lease = new DispatchLease("renewal-of-the-test", Duration.ofMillis(150));

  @BeforeEach
  public void watchTheLog() {

    whatWasLogged.start();
    leaseLog.addAppender(whatWasLogged);

  }

  @AfterEach
  public void stopTheRenewal() {

    lease.stop();
    leaseLog.detachAppender(whatWasLogged);

  }

  private List<String> linesAbout(
      final String entry) {

    return whatWasLogged.list
        .stream()
        .map(ILoggingEvent::getFormattedMessage)
        .filter(message -> message.contains(entry))
        .toList();

  }

  /**
   * Renews one entry until a renewal finds no row.
   *
   * @param theDispatchEndsMeanwhile Whether the dispatch ends while that renewal is on its way
   */
  private void renewUntilNoRowIsFound(
      final String entry,
      final boolean theDispatchEndsMeanwhile) throws InterruptedException {

    final var held = new AtomicReference<DispatchLease.Held>();
    final var theHandleIsKnown = new CountDownLatch(1);
    final var noRowWasFound = new CountDownLatch(1);
    held.set(lease.renewWhile(entry, (
        entryId,
        leaseEnd) -> {
      await(theHandleIsKnown);
      if (theDispatchEndsMeanwhile) {
        held.get().close();
      }
      noRowWasFound.countDown();
      return false;
    }));
    theHandleIsKnown.countDown();
    await(noRowWasFound);
    // one thread renews all entries, one after the other. Once it comes to the next one, it has said
    // everything about this one
    final var theNextOneCame = new CountDownLatch(1);
    try (var next = lease.renewWhile("next", (
        entryId,
        leaseEnd) -> {
      theNextOneCame.countDown();
      return true;
    })) {
      await(theNextOneCame);
    }

  }

  private static void await(
      final CountDownLatch latch) {

    try {
      assertTrue(latch.await(UNTIL_IT_HAPPENED.toSeconds(), TimeUnit.SECONDS));
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }

  }

  @Test
  @DisplayName("A renewal which finds no row because its dispatch just ended says nothing")
  public void theDispatchEndedMeanwhile() throws InterruptedException {

    renewUntilNoRowIsFound("done-meanwhile", true);

    assertEquals(List.of(), linesAbout("done-meanwhile"));

  }

  @Test
  @DisplayName("A renewal which finds no row while its dispatch still runs warns that the lease is lost")
  public void theLeaseIsReallyLost() throws InterruptedException {

    renewUntilNoRowIsFound("taken-over", false);

    assertEquals(1, linesAbout("taken-over").size(), linesAbout("taken-over").toString());

  }

}
