/*
 * Copyright 2023-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */


package io.terpomo.pmitz.usagesharing;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class UsageCountersTests {

	@Test
	void snapshotShouldReturnOnlyNonZeroCountersAndResetThem() {
		UsageCounters counters = new UsageCounters();
		counters.increment(UsageCounter.USAGE_RECORDED_OK);
		counters.increment(UsageCounter.USAGE_RECORDED_OK);
		counters.increment(UsageCounter.LIMIT_CHECK_EXCEEDED);

		assertThat(counters.snapshotAndReset()).containsOnly(
				Map.entry(UsageCounter.USAGE_RECORDED_OK, 2L),
				Map.entry(UsageCounter.LIMIT_CHECK_EXCEEDED, 1L));
		assertThat(counters.snapshotAndReset()).isEmpty();
	}

	@Test
	void inactiveCountersShouldIgnoreIncrements() {
		UsageCounters counters = new UsageCounters(false);
		counters.increment(UsageCounter.USAGE_RECORDED_OK);

		assertThat(counters.snapshotAndReset()).isEmpty();
	}

	@Test
	void concurrentIncrementsShouldBeNeitherLostNorCountedTwiceBySnapshots() throws Exception {
		int writers = 8;
		int incrementsPerWriter = 50_000;
		UsageCounters counters = new UsageCounters();
		UsageCounter[] names = {UsageCounter.USAGE_RECORDED_OK, UsageCounter.ENTITLEMENT_CHECK_ALLOWED};
		AtomicLong[] totals = {new AtomicLong(), new AtomicLong()};
		AtomicBoolean writersDone = new AtomicBoolean();
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(writers + 1);
		try {
			List<Future<?>> writerResults = new ArrayList<>();
			for (int i = 0; i < writers; i++) {
				UsageCounter name = names[i % names.length];
				writerResults.add(executor.submit(() -> {
					start.await();
					for (int j = 0; j < incrementsPerWriter; j++) {
						counters.increment(name);
					}
					return null;
				}));
			}
			Future<?> reporter = executor.submit(() -> {
				start.await();
				while (!writersDone.get()) {
					addTo(totals, names, counters.snapshotAndReset());
				}
				return null;
			});
			start.countDown();
			for (Future<?> writerResult : writerResults) {
				writerResult.get(60, TimeUnit.SECONDS);
			}
			writersDone.set(true);
			reporter.get(60, TimeUnit.SECONDS);
			addTo(totals, names, counters.snapshotAndReset());
		}
		finally {
			executor.shutdownNow();
		}

		long expectedPerCounter = (long) (writers / names.length) * incrementsPerWriter;
		assertThat(totals[0].get()).isEqualTo(expectedPerCounter);
		assertThat(totals[1].get()).isEqualTo(expectedPerCounter);
		assertThat(counters.snapshotAndReset()).isEmpty();
	}

	private static void addTo(AtomicLong[] totals, UsageCounter[] names, Map<UsageCounter, Long> snapshot) {
		for (int i = 0; i < names.length; i++) {
			totals[i].addAndGet(snapshot.getOrDefault(names[i], 0L));
		}
		assertThat(snapshot.keySet()).isSubsetOf(names);
	}

}
