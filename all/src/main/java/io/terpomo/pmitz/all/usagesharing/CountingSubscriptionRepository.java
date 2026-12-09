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

import java.util.Optional;

import io.terpomo.pmitz.core.subscriptions.Subscription;
import io.terpomo.pmitz.core.subscriptions.SubscriptionRepository;
import io.terpomo.pmitz.core.subscriptions.SubscriptionStatus;
import io.terpomo.pmitz.usagesharing.UsageCounter;

/**
 * A {@link SubscriptionRepository} that counts subscriptions being created and their
 * status being changed, and otherwise behaves exactly like the repository it wraps.
 *
 * @author Terpomo Software
 */
final class CountingSubscriptionRepository implements SubscriptionRepository {

	private final SubscriptionRepository delegate;

	private final CountingScope scope;

	CountingSubscriptionRepository(SubscriptionRepository delegate, CountingScope scope) {
		this.delegate = delegate;
		this.scope = scope;
	}

	@Override
	public void create(Subscription subscription) {
		scope.run(() -> delegate.create(subscription), UsageCounter.SUBSCRIPTION_CREATED_OK,
				ex -> UsageCounter.SUBSCRIPTION_CREATED_ERROR);
	}

	@Override
	public Optional<Subscription> find(String subscriptionId) {
		return delegate.find(subscriptionId);
	}

	@Override
	public void updateStatus(String subscriptionId, SubscriptionStatus newStatus) {
		statusChange(() -> delegate.updateStatus(subscriptionId, newStatus));
	}

	@Override
	public void activate(String subscriptionId) {
		statusChange(() -> delegate.activate(subscriptionId));
	}

	@Override
	public void cancel(String subscriptionId) {
		statusChange(() -> delegate.cancel(subscriptionId));
	}

	@Override
	public void terminate(String subscriptionId) {
		statusChange(() -> delegate.terminate(subscriptionId));
	}

	private void statusChange(Runnable operation) {
		scope.run(operation, UsageCounter.SUBSCRIPTION_STATUS_CHANGED_OK, ex -> null);
	}

}
