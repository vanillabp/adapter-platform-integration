package io.vanillabp.integration.spi.observability;

/**
 * The steps of the trail which only the store of an outbox can write, because only the store
 * knows what became of an entry. Write them with {@link OutboxTrail}, so the lines of all stores
 * read the same.
 * <p>
 * The core writes the steps of the dispatch between them: that an entry was handed out, and how
 * the attempt ended.
 */
public enum OutboxStep implements TrailStep {

  /**
   * The operation is in the outbox, whoever planned it: VanillaBP or an extension. It is
   * dispatched after the caller's transaction committed. Where that transaction rolls back, the
   * trail ends here.
   */
  PLANNED_IN_OUTBOX,

  /**
   * The operation took the place of an older one which was still waiting. The older one is never
   * dispatched. The line names the entry in which the older one was waiting. Where the younger
   * call takes over that entry, this step stands instead of {@link #PLANNED_IN_OUTBOX}. A store
   * which writes a new entry for the younger call says PLANNED_IN_OUTBOX as well, with the id of
   * the new entry. Both depend on the caller's transaction.
   */
  REPLACED_IN_OUTBOX,

  /**
   * The operation is not in the outbox, because the same one still waits for its dispatch.
   */
  DISCARDED_BY_OUTBOX,

  /**
   * The transaction which planned the operation committed, but nothing is dispatched at the
   * moment. VanillaBP is still starting, or it is stopping. The entry waits for the first poll.
   */
  KEPT_FOR_THE_FIRST_POLL,

  /**
   * An attempt failed, and the entry is due again. The line names when.
   */
  PLANNED_AGAIN_IN_OUTBOX,

  /**
   * An attempt failed, and the entry is not dispatched any more. An ERROR says so as well, and it
   * names what to do.
   */
  BLOCKED_IN_OUTBOX

}
