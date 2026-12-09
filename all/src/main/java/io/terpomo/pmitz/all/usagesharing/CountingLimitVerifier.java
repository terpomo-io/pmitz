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

import java.util.Map;

import io.terpomo.pmitz.core.subjects.UserGrouping;
import io.terpomo.pmitz.core.subscriptions.FeatureRef;
import io.terpomo.pmitz.limits.LimitVerifier;
import io.terpomo.pmitz.usagesharing.UsageCounter;

/**
 * A {@link LimitVerifier} that counts each call and its outcome, and otherwise behaves
 * exactly like the verifier it wraps.
 *
 * @author Terpomo Software
 */
final class CountingLimitVerifier implements LimitVerifier {

	private final LimitVerifier delegate;

	private final CountingScope scope;

	CountingLimitVerifier(LimitVerifier delegate, CountingScope scope) {
		this.delegate = delegate;
		this.scope = scope;
	}

	@Override
	public boolean isWithinLimits(FeatureRef featureRef, UserGrouping userGrouping, Map<String, Long> additionalUnits) {
		return scope.call(() -> delegate.isWithinLimits(featureRef, userGrouping, additionalUnits),
				within -> within ? UsageCounter.LIMIT_CHECK_WITHIN : UsageCounter.LIMIT_CHECK_EXCEEDED,
				ex -> UsageCounter.LIMIT_CHECK_ERROR);
	}

	@Override
	public void recordFeatureUsage(FeatureRef featureRef, UserGrouping userGrouping, Map<String, Long> additionalUnits) {
		scope.run(() -> delegate.recordFeatureUsage(featureRef, userGrouping, additionalUnits),
				UsageCounter.USAGE_RECORDED_OK, CountingFeatureUsageTracker::usageRecordedFailure);
	}

	@Override
	public void reduceFeatureUsage(FeatureRef featureRef, UserGrouping userGrouping, Map<String, Long> reducedUnits) {
		scope.run(() -> delegate.reduceFeatureUsage(featureRef, userGrouping, reducedUnits),
				UsageCounter.USAGE_REDUCED_OK, ex -> UsageCounter.USAGE_REDUCED_ERROR);
	}

	@Override
	public Map<String, Long> getLimitsRemainingUnits(FeatureRef featureRef, UserGrouping userGrouping) {
		return scope.call(() -> delegate.getLimitsRemainingUnits(featureRef, userGrouping),
				remainingUnits -> UsageCounter.USAGE_READ_OK, ex -> UsageCounter.USAGE_READ_ERROR);
	}

}
