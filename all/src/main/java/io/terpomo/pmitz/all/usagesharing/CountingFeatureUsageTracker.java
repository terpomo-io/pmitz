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

import io.terpomo.pmitz.all.usage.tracker.FeatureUsageTracker;
import io.terpomo.pmitz.core.FeatureStatus;
import io.terpomo.pmitz.core.FeatureUsageInfo;
import io.terpomo.pmitz.core.exception.LimitExceededException;
import io.terpomo.pmitz.core.subjects.UserGrouping;
import io.terpomo.pmitz.core.subscriptions.FeatureRef;
import io.terpomo.pmitz.usagesharing.UsageCounter;

/**
 * A {@link FeatureUsageTracker} that counts each call and its outcome, and otherwise
 * behaves exactly like the tracker it wraps.
 *
 * @author Terpomo Software
 */
final class CountingFeatureUsageTracker implements FeatureUsageTracker {

	private final FeatureUsageTracker delegate;

	private final CountingScope scope;

	CountingFeatureUsageTracker(FeatureUsageTracker delegate, CountingScope scope) {
		this.delegate = delegate;
		this.scope = scope;
	}

	@Override
	public void recordFeatureUsage(FeatureRef featureRef, UserGrouping userGrouping, Map<String, Long> requestedUnits) {
		scope.run(() -> delegate.recordFeatureUsage(featureRef, userGrouping, requestedUnits),
				UsageCounter.USAGE_RECORDED_OK, CountingFeatureUsageTracker::usageRecordedFailure);
	}

	@Override
	public void reduceFeatureUsage(FeatureRef featureRef, UserGrouping userGrouping, Map<String, Long> reducedUnits) {
		scope.run(() -> delegate.reduceFeatureUsage(featureRef, userGrouping, reducedUnits),
				UsageCounter.USAGE_REDUCED_OK, ex -> UsageCounter.USAGE_REDUCED_ERROR);
	}

	@Override
	public FeatureUsageInfo verifyLimits(FeatureRef featureRef, UserGrouping userGrouping, Map<String, Long> additionalUnits) {
		return scope.call(() -> delegate.verifyLimits(featureRef, userGrouping, additionalUnits),
				CountingFeatureUsageTracker::limitCheckOutcome, ex -> UsageCounter.LIMIT_CHECK_ERROR);
	}

	@Override
	public FeatureUsageInfo getUsageInfo(FeatureRef featureRef, UserGrouping userGrouping) {
		return scope.call(() -> delegate.getUsageInfo(featureRef, userGrouping),
				usageInfo -> UsageCounter.USAGE_READ_OK, ex -> UsageCounter.USAGE_READ_ERROR);
	}

	static UsageCounter usageRecordedFailure(RuntimeException ex) {
		return (ex instanceof LimitExceededException) ? UsageCounter.USAGE_RECORDED_LIMIT_EXCEEDED
				: UsageCounter.USAGE_RECORDED_ERROR;
	}

	private static UsageCounter limitCheckOutcome(FeatureUsageInfo usageInfo) {
		FeatureStatus status = usageInfo.featureStatus();
		if (status == FeatureStatus.AVAILABLE) {
			return UsageCounter.LIMIT_CHECK_WITHIN;
		}
		return (status == FeatureStatus.LIMIT_EXCEEDED) ? UsageCounter.LIMIT_CHECK_EXCEEDED
				: UsageCounter.LIMIT_CHECK_NOT_ALLOWED;
	}

}
