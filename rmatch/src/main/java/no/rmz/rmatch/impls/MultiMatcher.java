/**
 * Copyright 2012. Bjørn Remseth (rmz@rmz.no).
 *
 * <p>Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of the License at
 *
 * <p>http://www.apache.org/licenses/LICENSE-2.0
 *
 * <p>Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package no.rmz.rmatch.impls;

import static no.rmz.rmatch.internal.Checks.checkArgument;
import static no.rmz.rmatch.internal.Checks.checkNotNull;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.interfaces.*;

/**
 * Partitioned matcher that scans with several {@link MatcherImpl} instances in parallel.
 *
 * <p>{@code MultiMatcher} distributes registered expressions across partitions using the expression
 * string's hash. During {@link #match(Buffer)}, each occupied partition scans the same content
 * buffer with its own cursor, so {@link Buffer} implementations must tolerate concurrent readers.
 * The method waits for all scheduled partitions to finish before rethrowing the first failure.
 *
 * <p>Because partitions run concurrently, actions registered with this matcher must be thread-safe.
 * Most application code should create instances through {@link MatcherFactory#newMatcher()} rather
 * than selecting partition counts directly.
 */
final class MultiMatcher implements Matcher {

  /** An array of matchers that are used when matching. */
  private final Matcher[] matchers;

  /** Marked only after a successful registration, under the corresponding partition's lock. */
  private final boolean[] occupied;

  /** The first scan selects the workers for this and all subsequent scans. */
  private volatile Matcher[] scanPartitions;

  /** An executor service that is used when invoking the sub-matchers. */
  private final ExecutorService executorService;

  /** Set once {@link #close()} has been called; guards against use-after-close. */
  private volatile boolean closed = false;

  /** Set by the first scan; no partition accepts later registrations. */
  private volatile boolean registrationFrozen = false;

  /**
   * Create a partitioned matcher with an explicit partition count.
   *
   * @param noOfMatchers number of matcher partitions to create
   * @param compiler compiler used by all partitions
   * @param regexpFactory regular-expression factory used by all partitions
   */
  MultiMatcher(
      final int noOfMatchers, final NDFACompiler compiler, final RegexpFactory regexpFactory) {

    checkNotNull(compiler);
    checkNotNull(regexpFactory);
    checkArgument(noOfMatchers >= 1, "No of partitions must be positive");
    checkArgument(
        noOfMatchers <= MatcherFactory.MAX_PARALLELISM,
        "No of partitions must not exceed " + MatcherFactory.MAX_PARALLELISM);
    occupied = new boolean[noOfMatchers];

    executorService = Executors.newFixedThreadPool(noOfMatchers);

    matchers =
        IntStream.range(0, noOfMatchers)
            .mapToObj(i -> new MatcherImpl(compiler, regexpFactory))
            .toArray(Matcher[]::new);
  }

  private int partitionIndex(final String regexpString) {
    checkNotNull(regexpString);
    final long hash = regexpString.hashCode() + (long) Integer.MAX_VALUE + 1;
    return (int) (hash % matchers.length);
  }

  /**
   * Register an expression/action pair in one partition.
   *
   * @param r regular-expression text in the supported rmatch syntax subset
   * @param a action to run for each match
   * @throws RegexpParserException if {@code r} cannot be parsed
   */
  @Override
  public void add(final String r, final Action a) throws RegexpParserException {
    ensureOpen();
    ensureRegistrationOpen();
    final int index = partitionIndex(r);
    final Matcher matcher = matchers[index];
    synchronized (matcher) {
      ensureRegistrationOpen();
      matcher.add(r, a);
      occupied[index] = true;
    }
  }

  private Matcher[] freezePartitions() {
    registrationFrozen = true;
    final Matcher[] selected = new Matcher[matchers.length];
    int count = 0;
    for (int i = 0; i < matchers.length; i++) {
      // Wait for any registration already in progress on this partition.
      synchronized (matchers[i]) {
        if (occupied[i]) {
          selected[count++] = matchers[i];
        }
      }
    }
    // Preserve input validation and reader failures even when there are no expressions.
    if (count == 0) {
      return new Matcher[] {matchers[0]};
    }
    return count == matchers.length ? matchers : Arrays.copyOf(selected, count);
  }

  /**
   * Scan the supplied buffer concurrently across occupied partitions.
   *
   * <p>Each worker maintains its own cursor. Actions may run concurrently on worker threads.
   *
   * @param b input buffer to scan
   */
  @Override
  public void match(final Buffer b) {
    ensureOpen();
    if (scanPartitions == null) {
      scanPartitions = freezePartitions();
    }
    final Matcher[] workers = scanPartitions;
    final CountDownLatch counter = new CountDownLatch(workers.length);
    // If a partition fails we must still count down the latch, otherwise
    // match() hangs forever instead of failing. The first failure is
    // recorded and rethrown after all partitions have finished.
    final AtomicReference<Throwable> firstFailure = new AtomicReference<>();
    for (final Matcher matcher : workers) {

      final Runnable runnable =
          () -> {
            try {
              matcher.match(b);
            } catch (final Throwable t) {
              firstFailure.compareAndSet(null, t);
            } finally {
              counter.countDown();
            }
          };

      executorService.execute(runnable);
    }
    try {
      counter.await();
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while waiting for matcher partitions", ex);
    }

    final Throwable failure = firstFailure.get();
    if (failure != null) {
      if (failure instanceof RuntimeException runtimeException) {
        throw runtimeException;
      }
      if (failure instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("Matcher partition failed", failure);
    }
  }

  private void ensureOpen() {
    if (closed) {
      throw new IllegalStateException("Matcher is closed");
    }
  }

  private void ensureRegistrationOpen() {
    if (registrationFrozen) {
      throw new IllegalStateException("Matcher registrations are frozen after the first match");
    }
  }

  /**
   * Shut down all partition matchers and their worker pool.
   *
   * <p>Idempotent. If the calling thread is interrupted while waiting for worker termination, the
   * pool is shut down forcibly and the interrupt flag is restored.
   */
  @Override
  public void close() {
    closed = true;
    for (final Matcher matcher : matchers) {
      matcher.close();
    }
    executorService.shutdown();
    try {
      if (!executorService.awaitTermination(3, TimeUnit.SECONDS)) {
        executorService.shutdownNow();
      }
    } catch (final InterruptedException e) {
      executorService.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }
}
