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

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Thread-safe registry of the usage counters. Incrementing a counter is a single
 * atomic operation that never blocks, so it is safe on a request path.
 *
 * <p>Each counter is read and reset with one atomic exchange, so an increment made
 * while a snapshot is taken lands either in that snapshot or in the next one: it is
 * never lost and never counted twice.
 *
 * @author Terpomo Software
 */
public final class UsageCounters {

	private static final UsageCounter[] ALL_COUNTERS = UsageCounter.values();

	private final AtomicLongArray values = new AtomicLongArray(ALL_COUNTERS.length);

	private final boolean active;

	/**
	 * Creates a registry that counts.
	 */
	public UsageCounters() {
		this(true);
	}

	UsageCounters(boolean active) {
		this.active = active;
	}

	/**
	 * Adds one to a counter. Does nothing when usage sharing is disabled.
	 * @param counter the counter to increment
	 */
	public void increment(UsageCounter counter) {
		if (active && counter != null) {
			values.incrementAndGet(counter.ordinal());
		}
	}

	/**
	 * Returns the value of every counter that is not zero and sets all counters back
	 * to zero.
	 * @return the counts accumulated since the previous call
	 */
	public Map<UsageCounter, Long> snapshotAndReset() {
		Map<UsageCounter, Long> snapshot = new EnumMap<>(UsageCounter.class);
		for (UsageCounter counter : ALL_COUNTERS) {
			long value = values.getAndSet(counter.ordinal(), 0);
			if (value != 0) {
				snapshot.put(counter, value);
			}
		}
		return snapshot;
	}

}
