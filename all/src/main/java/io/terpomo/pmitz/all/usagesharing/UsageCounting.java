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

import java.util.function.ToLongFunction;

import io.terpomo.pmitz.all.usage.tracker.FeatureUsageTracker;
import io.terpomo.pmitz.core.Product;
import io.terpomo.pmitz.core.repository.product.ProductRepository;
import io.terpomo.pmitz.core.subscriptions.SubscriptionRepository;
import io.terpomo.pmitz.core.subscriptions.SubscriptionVerifier;
import io.terpomo.pmitz.limits.LimitVerifier;
import io.terpomo.pmitz.usagesharing.UsageSharing;
import io.terpomo.pmitz.usagesharing.UsageState;

/**
 * Makes the Pmitz entry points count their calls for usage sharing.
 *
 * <p>Each {@code count} method returns an object that behaves exactly like the one it
 * is given and adds one to a counter per call, according to the outcome. When usage
 * sharing is disabled the object is returned as it is, so nothing changes at all.
 *
 * <p>It is safe to wrap everything: when a wrapped {@code FeatureUsageTracker} calls a
 * wrapped {@code LimitVerifier} or {@code SubscriptionVerifier}, only the call made by
 * the application is counted. No identifier passed to these calls is ever recorded.
 *
 * <pre>{@code
 * UsageCounting counting = UsageCounting.of(usageSharing);
 * LimitVerifier limitVerifier = counting.count(LimitVerifierBuilder.of(productRepo)
 *         .withDefaultLimitRuleResolver()
 *         .withJdbcUsageRepository(dataSource, "dbo", "usage")
 *         .build());
 * }</pre>
 *
 * @author Terpomo Software
 */
public final class UsageCounting {

	private final UsageSharing usageSharing;

	private final CountingScope scope;

	private UsageCounting(UsageSharing usageSharing) {
		this.usageSharing = usageSharing;
		this.scope = new CountingScope(usageSharing.counters());
	}

	/**
	 * Creates the decorator factory for a usage sharing instance.
	 * @param usageSharing the usage sharing instance that reports the counts
	 * @return the factory
	 */
	public static UsageCounting of(UsageSharing usageSharing) {
		return new UsageCounting(usageSharing);
	}

	/**
	 * Counts usage recorded, usage reduced, limit checks and usage reads.
	 * @param featureUsageTracker the tracker to wrap
	 * @return a tracker that counts its calls, or the given one when usage sharing is
	 * disabled
	 */
	public FeatureUsageTracker count(FeatureUsageTracker featureUsageTracker) {
		return usageSharing.isEnabled() ? new CountingFeatureUsageTracker(featureUsageTracker, scope)
				: featureUsageTracker;
	}

	/**
	 * Counts usage recorded, usage reduced, limit checks and usage reads.
	 * @param limitVerifier the verifier to wrap
	 * @return a verifier that counts its calls, or the given one when usage sharing is
	 * disabled
	 */
	public LimitVerifier count(LimitVerifier limitVerifier) {
		return usageSharing.isEnabled() ? new CountingLimitVerifier(limitVerifier, scope) : limitVerifier;
	}

	/**
	 * Counts entitlement checks.
	 * @param subscriptionVerifier the verifier to wrap
	 * @return a verifier that counts its calls, or the given one when usage sharing is
	 * disabled
	 */
	public SubscriptionVerifier count(SubscriptionVerifier subscriptionVerifier) {
		return usageSharing.isEnabled() ? new CountingSubscriptionVerifier(subscriptionVerifier, scope)
				: subscriptionVerifier;
	}

	/**
	 * Counts subscriptions being created and their status being changed.
	 * @param subscriptionRepository the repository to wrap
	 * @return a repository that counts its calls, or the given one when usage sharing is
	 * disabled
	 */
	public SubscriptionRepository count(SubscriptionRepository subscriptionRepository) {
		return usageSharing.isEnabled() ? new CountingSubscriptionRepository(subscriptionRepository, scope)
				: subscriptionRepository;
	}

	/**
	 * Counts products being added and removed, and reports the current number of
	 * products, features and plans of the repository.
	 * @param productRepository the repository to wrap
	 * @return a repository that counts its calls, or the given one when usage sharing is
	 * disabled
	 */
	public ProductRepository count(ProductRepository productRepository) {
		if (!usageSharing.isEnabled()) {
			return productRepository;
		}
		usageSharing.registerState(UsageState.PRODUCTS, () -> productRepository.getProductIds().size());
		usageSharing.registerState(UsageState.FEATURES,
				() -> total(productRepository, product -> productRepository.getFeatures(product).size()));
		usageSharing.registerState(UsageState.PLANS,
				() -> total(productRepository, product -> productRepository.getPlans(product).size()));
		return new CountingProductRepository(productRepository, scope);
	}

	private static long total(ProductRepository productRepository, ToLongFunction<Product> size) {
		return productRepository.getProductIds().stream()
				.map(productRepository::getProductById)
				.flatMap(product -> product.stream())
				.mapToLong(size)
				.sum();
	}

}
