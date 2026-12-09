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


package io.terpomo.pmitz.all.usagesharing;

import java.util.function.Function;
import java.util.function.Supplier;

import io.terpomo.pmitz.usagesharing.UsageCounter;
import io.terpomo.pmitz.usagesharing.UsageCounters;

/**
 * Runs an operation of a counting decorator and counts its outcome.
 *
 * <p>Only the outermost operation on a thread is counted. A {@code FeatureUsageTracker}
 * calls a {@code SubscriptionVerifier} and a {@code LimitVerifier} to do its work; when
 * all three are decorated, one call made by the application is still counted once.
 *
 * @author Terpomo Software
 */
final class CountingScope {

	private static final ThreadLocal<Boolean> IN_COUNTED_OPERATION = new ThreadLocal<>();

	private final UsageCounters counters;

	CountingScope(UsageCounters counters) {
		this.counters = counters;
	}

	<T> T call(Supplier<T> operation, Function<T, UsageCounter> outcomeOfResult,
			Function<RuntimeException, UsageCounter> outcomeOfFailure) {
		if (IN_COUNTED_OPERATION.get() != null) {
			return operation.get();
		}
		IN_COUNTED_OPERATION.set(Boolean.TRUE);
		T result;
		try {
			result = operation.get();
		}
		catch (RuntimeException ex) {
			count(outcomeOfFailure, ex);
			throw ex;
		}
		finally {
			IN_COUNTED_OPERATION.remove();
		}
		count(outcomeOfResult, result);
		return result;
	}

	void run(Runnable operation, UsageCounter success, Function<RuntimeException, UsageCounter> outcomeOfFailure) {
		call(() -> {
			operation.run();
			return null;
		}, result -> success, outcomeOfFailure);
	}

	private <V> void count(Function<V, UsageCounter> outcome, V value) {
		try {
			counters.increment(outcome.apply(value));
		}
		catch (RuntimeException ex) {
			// Counting must never change the result of the operation.
		}
	}

}
