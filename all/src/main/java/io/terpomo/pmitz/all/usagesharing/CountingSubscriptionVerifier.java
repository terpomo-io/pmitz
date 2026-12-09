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

import io.terpomo.pmitz.core.subjects.UserGrouping;
import io.terpomo.pmitz.core.subscriptions.FeatureRef;
import io.terpomo.pmitz.core.subscriptions.SubscriptionVerifDetail;
import io.terpomo.pmitz.core.subscriptions.SubscriptionVerifier;
import io.terpomo.pmitz.usagesharing.UsageCounter;

/**
 * A {@link SubscriptionVerifier} that counts each call and its outcome, and otherwise
 * behaves exactly like the verifier it wraps.
 *
 * @author Terpomo Software
 */
final class CountingSubscriptionVerifier implements SubscriptionVerifier {

	private final SubscriptionVerifier delegate;

	private final CountingScope scope;

	CountingSubscriptionVerifier(SubscriptionVerifier delegate, CountingScope scope) {
		this.delegate = delegate;
		this.scope = scope;
	}

	@Override
	public SubscriptionVerifDetail verifyEntitlement(FeatureRef featureRef, UserGrouping userGrouping) {
		return scope.call(() -> delegate.verifyEntitlement(featureRef, userGrouping),
				detail -> entitlementOutcome(detail.isFeatureAllowed()), ex -> UsageCounter.ENTITLEMENT_CHECK_ERROR);
	}

	@Override
	public boolean isFeatureAllowed(FeatureRef featureRef, UserGrouping userGrouping) {
		return scope.call(() -> delegate.isFeatureAllowed(featureRef, userGrouping),
				CountingSubscriptionVerifier::entitlementOutcome, ex -> UsageCounter.ENTITLEMENT_CHECK_ERROR);
	}

	private static UsageCounter entitlementOutcome(boolean allowed) {
		return allowed ? UsageCounter.ENTITLEMENT_CHECK_ALLOWED : UsageCounter.ENTITLEMENT_CHECK_DENIED;
	}

}
