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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.terpomo.pmitz.all.usage.tracker.FeatureUsageTracker;
import io.terpomo.pmitz.all.usage.tracker.impl.FeatureUsageTrackerImpl;
import io.terpomo.pmitz.core.FeatureStatus;
import io.terpomo.pmitz.core.FeatureUsageInfo;
import io.terpomo.pmitz.core.Product;
import io.terpomo.pmitz.core.exception.LimitExceededException;
import io.terpomo.pmitz.core.exception.RepositoryException;
import io.terpomo.pmitz.core.repository.product.ProductRepository;
import io.terpomo.pmitz.core.repository.product.inmemory.InMemoryProductRepository;
import io.terpomo.pmitz.core.subjects.DirectoryGroup;
import io.terpomo.pmitz.core.subjects.IndividualUser;
import io.terpomo.pmitz.core.subjects.UserGrouping;
import io.terpomo.pmitz.core.subscriptions.FeatureRef;
import io.terpomo.pmitz.core.subscriptions.Subscription;
import io.terpomo.pmitz.core.subscriptions.SubscriptionRepository;
import io.terpomo.pmitz.core.subscriptions.SubscriptionStatus;
import io.terpomo.pmitz.core.subscriptions.SubscriptionVerifDetail;
import io.terpomo.pmitz.core.subscriptions.SubscriptionVerifier;
import io.terpomo.pmitz.limits.LimitVerifier;
import io.terpomo.pmitz.limits.LimitVerifierBuilder;
import io.terpomo.pmitz.subscriptions.SubscriptionVerifierBuilder;
import io.terpomo.pmitz.subscriptions.jdbc.JDBCSubscriptionRepository;
import io.terpomo.pmitz.usagesharing.UsageCounter;
import io.terpomo.pmitz.usagesharing.UsageSharing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UsageCountingTests {

	private static final String PRODUCT_ID = "SECRET-PRODUCT-ID";

	private static final String FEATURE_ID = "SECRET-FEATURE-ID";

	private static final String LIMIT_ID = "SECRET-LIMIT-ID";

	private static final String PLAN_ID = "SECRET-PLAN-ID";

	private static final String SUBSCRIPTION_ID = "SECRET-SUBSCRIPTION-ID";

	private static final String USER_ID = "SECRET-USER-ID";

	private static final String GROUP_ID = "SECRET-GROUP-ID";

	private static final String DATABASE_NAME = "secret-database-name";

	private static final String PRODUCTS_JSON = """
			[{
				"productId": "SECRET-PRODUCT-ID",
				"features": [{
					"featureId": "SECRET-FEATURE-ID",
					"limits": [{"type": "CountLimit", "id": "SECRET-LIMIT-ID", "count": 2}]
				}],
				"plans": [{
					"planId": "SECRET-PLAN-ID",
					"description": "SECRET-PLAN-DESCRIPTION",
					"includedFeatures": ["SECRET-FEATURE-ID"]
				}]
			}]
			""";

	private final FeatureRef featureRef = new FeatureRef(PRODUCT_ID, FEATURE_ID);

	private final UserGrouping user = new IndividualUser(USER_ID);

	private final Map<String, Long> units = Map.of(LIMIT_ID, 1L);

	@Mock
	FeatureUsageTracker featureUsageTracker;

	@Mock
	LimitVerifier limitVerifier;

	@Mock
	SubscriptionVerifier subscriptionVerifier;

	@Mock
	SubscriptionRepository subscriptionRepository;

	@Mock
	ProductRepository productRepository;

	@TempDir
	Path directory;

	private Path exportFile;

	private UsageSharing usageSharing;

	private UsageCounting counting;

	@BeforeEach
	void setUp() {
		exportFile = directory.resolve("reports.jsonl");
		usageSharing = UsageSharing.builder().enabled(true).shutdownHook(false).endpoint(UsageSharing.NO_ENDPOINT)
				.exportFile(exportFile).installationId("9f1c2d3e-4a5b-4c6d-8e7f-0a1b2c3d4e5f").build();
		counting = UsageCounting.of(usageSharing);
	}

	@AfterEach
	void tearDown() {
		usageSharing.close();
	}

	@Test
	void disabledUsageSharingShouldLeaveEveryObjectUnwrapped() {
		UsageCounting disabled = UsageCounting.of(UsageSharing.disabled());

		assertThat(disabled.count(featureUsageTracker)).isSameAs(featureUsageTracker);
		assertThat(disabled.count(limitVerifier)).isSameAs(limitVerifier);
		assertThat(disabled.count(subscriptionVerifier)).isSameAs(subscriptionVerifier);
		assertThat(disabled.count(subscriptionRepository)).isSameAs(subscriptionRepository);
		assertThat(disabled.count(productRepository)).isSameAs(productRepository);
	}

	@Test
	void featureUsageTrackerShouldCountEachCallWithItsOutcome() {
		FeatureUsageTracker counted = counting.count(featureUsageTracker);
		when(featureUsageTracker.verifyLimits(featureRef, user, units))
				.thenReturn(new FeatureUsageInfo(FeatureStatus.AVAILABLE, Map.of()))
				.thenReturn(new FeatureUsageInfo(FeatureStatus.LIMIT_EXCEEDED, Map.of()))
				.thenReturn(new FeatureUsageInfo(FeatureStatus.NOT_ALLOWED, Map.of()))
				.thenThrow(new RepositoryException("database down"));
		FeatureUsageInfo usageInfo = new FeatureUsageInfo(FeatureStatus.AVAILABLE, Map.of(LIMIT_ID, 1L));
		when(featureUsageTracker.getUsageInfo(featureRef, user)).thenReturn(usageInfo);

		counted.recordFeatureUsage(featureRef, user, units);
		counted.reduceFeatureUsage(featureRef, user, units);
		assertThat(counted.verifyLimits(featureRef, user, units).featureStatus()).isEqualTo(FeatureStatus.AVAILABLE);
		counted.verifyLimits(featureRef, user, units);
		counted.verifyLimits(featureRef, user, units);
		assertThatExceptionOfType(RepositoryException.class)
				.isThrownBy(() -> counted.verifyLimits(featureRef, user, units));
		assertThat(counted.getUsageInfo(featureRef, user)).isSameAs(usageInfo);

		verify(featureUsageTracker).recordFeatureUsage(featureRef, user, units);
		verify(featureUsageTracker).reduceFeatureUsage(featureRef, user, units);
		assertThat(usageSharing.counters().snapshotAndReset()).containsOnly(
				Map.entry(UsageCounter.USAGE_RECORDED_OK, 1L),
				Map.entry(UsageCounter.USAGE_REDUCED_OK, 1L),
				Map.entry(UsageCounter.LIMIT_CHECK_WITHIN, 1L),
				Map.entry(UsageCounter.LIMIT_CHECK_EXCEEDED, 1L),
				Map.entry(UsageCounter.LIMIT_CHECK_NOT_ALLOWED, 1L),
				Map.entry(UsageCounter.LIMIT_CHECK_ERROR, 1L),
				Map.entry(UsageCounter.USAGE_READ_OK, 1L));
	}

	@Test
	void failuresShouldBeCountedAndRethrownUnchanged() {
		FeatureUsageTracker countedTracker = counting.count(featureUsageTracker);
		LimitVerifier countedVerifier = counting.count(limitVerifier);
		LimitExceededException limitExceeded = new LimitExceededException("limit exceeded", featureRef, user);
		RepositoryException failure = new RepositoryException("database down");
		doThrow(limitExceeded).when(featureUsageTracker).recordFeatureUsage(featureRef, user, units);
		doThrow(failure).when(featureUsageTracker).reduceFeatureUsage(featureRef, user, units);
		doThrow(failure).when(featureUsageTracker).getUsageInfo(featureRef, user);
		doThrow(failure).when(limitVerifier).recordFeatureUsage(featureRef, user, units);
		doThrow(failure).when(limitVerifier).isWithinLimits(featureRef, user, units);

		assertThatExceptionOfType(LimitExceededException.class)
				.isThrownBy(() -> countedTracker.recordFeatureUsage(featureRef, user, units)).isSameAs(limitExceeded);
		assertThatExceptionOfType(RepositoryException.class)
				.isThrownBy(() -> countedTracker.reduceFeatureUsage(featureRef, user, units)).isSameAs(failure);
		assertThatExceptionOfType(RepositoryException.class)
				.isThrownBy(() -> countedTracker.getUsageInfo(featureRef, user));
		assertThatExceptionOfType(RepositoryException.class)
				.isThrownBy(() -> countedVerifier.recordFeatureUsage(featureRef, user, units));
		assertThatExceptionOfType(RepositoryException.class)
				.isThrownBy(() -> countedVerifier.isWithinLimits(featureRef, user, units));

		assertThat(usageSharing.counters().snapshotAndReset()).containsOnly(
				Map.entry(UsageCounter.USAGE_RECORDED_LIMIT_EXCEEDED, 1L),
				Map.entry(UsageCounter.USAGE_REDUCED_ERROR, 1L),
				Map.entry(UsageCounter.USAGE_READ_ERROR, 1L),
				Map.entry(UsageCounter.USAGE_RECORDED_ERROR, 1L),
				Map.entry(UsageCounter.LIMIT_CHECK_ERROR, 1L));
	}

	@Test
	void limitVerifierShouldCountEachCallWithItsOutcome() {
		LimitVerifier counted = counting.count(limitVerifier);
		when(limitVerifier.isWithinLimits(featureRef, user, units)).thenReturn(true, false);
		when(limitVerifier.getLimitsRemainingUnits(featureRef, user)).thenReturn(Map.of(LIMIT_ID, 4L));

		assertThat(counted.isWithinLimits(featureRef, user, units)).isTrue();
		assertThat(counted.isWithinLimits(featureRef, user, units)).isFalse();
		counted.recordFeatureUsage(featureRef, user, units);
		counted.reduceFeatureUsage(featureRef, user, units);
		assertThat(counted.getLimitsRemainingUnits(featureRef, user)).containsEntry(LIMIT_ID, 4L);

		assertThat(usageSharing.counters().snapshotAndReset()).containsOnly(
				Map.entry(UsageCounter.LIMIT_CHECK_WITHIN, 1L),
				Map.entry(UsageCounter.LIMIT_CHECK_EXCEEDED, 1L),
				Map.entry(UsageCounter.USAGE_RECORDED_OK, 1L),
				Map.entry(UsageCounter.USAGE_REDUCED_OK, 1L),
				Map.entry(UsageCounter.USAGE_READ_OK, 1L));
	}

	@Test
	void subscriptionVerifierShouldCountEntitlementChecks() {
		SubscriptionVerifier counted = counting.count(subscriptionVerifier);
		when(subscriptionVerifier.verifyEntitlement(featureRef, user))
				.thenReturn(SubscriptionVerifDetail.verificationOk())
				.thenReturn(SubscriptionVerifDetail
						.verificationError(SubscriptionVerifDetail.ErrorCause.FEATURE_NOT_ALLOWED))
				.thenThrow(new RepositoryException("database down"));
		when(subscriptionVerifier.isFeatureAllowed(featureRef, user)).thenReturn(true, false);

		assertThat(counted.verifyEntitlement(featureRef, user).isFeatureAllowed()).isTrue();
		assertThat(counted.verifyEntitlement(featureRef, user).isFeatureAllowed()).isFalse();
		assertThatExceptionOfType(RepositoryException.class)
				.isThrownBy(() -> counted.verifyEntitlement(featureRef, user));
		assertThat(counted.isFeatureAllowed(featureRef, user)).isTrue();
		assertThat(counted.isFeatureAllowed(featureRef, user)).isFalse();

		assertThat(usageSharing.counters().snapshotAndReset()).containsOnly(
				Map.entry(UsageCounter.ENTITLEMENT_CHECK_ALLOWED, 2L),
				Map.entry(UsageCounter.ENTITLEMENT_CHECK_DENIED, 2L),
				Map.entry(UsageCounter.ENTITLEMENT_CHECK_ERROR, 1L));
	}

	@Test
	void subscriptionRepositoryShouldCountCreationsAndStatusChangesButNotReads() {
		SubscriptionRepository counted = counting.count(subscriptionRepository);
		Subscription subscription = new Subscription(SUBSCRIPTION_ID);
		when(subscriptionRepository.find(SUBSCRIPTION_ID)).thenReturn(Optional.of(subscription));
		doNothing().doThrow(new RepositoryException("duplicate")).when(subscriptionRepository).create(subscription);
		doCallRealMethod().when(subscriptionRepository).activate(SUBSCRIPTION_ID);
		doCallRealMethod().when(subscriptionRepository).cancel(SUBSCRIPTION_ID);
		doCallRealMethod().when(subscriptionRepository).terminate(SUBSCRIPTION_ID);

		counted.create(subscription);
		assertThatExceptionOfType(RepositoryException.class).isThrownBy(() -> counted.create(subscription));
		assertThat(counted.find(SUBSCRIPTION_ID)).contains(subscription);
		counted.updateStatus(SUBSCRIPTION_ID, SubscriptionStatus.SUSPENDED);
		counted.activate(SUBSCRIPTION_ID);
		counted.cancel(SUBSCRIPTION_ID);
		counted.terminate(SUBSCRIPTION_ID);

		verify(subscriptionRepository).updateStatus(SUBSCRIPTION_ID, SubscriptionStatus.SUSPENDED);
		verify(subscriptionRepository).updateStatus(SUBSCRIPTION_ID, SubscriptionStatus.ACTIVE);
		verify(subscriptionRepository).updateStatus(SUBSCRIPTION_ID, SubscriptionStatus.CANCELLED);
		verify(subscriptionRepository).updateStatus(SUBSCRIPTION_ID, SubscriptionStatus.TERMINATED);
		assertThat(usageSharing.counters().snapshotAndReset()).containsOnly(
				Map.entry(UsageCounter.SUBSCRIPTION_CREATED_OK, 1L),
				Map.entry(UsageCounter.SUBSCRIPTION_CREATED_ERROR, 1L),
				Map.entry(UsageCounter.SUBSCRIPTION_STATUS_CHANGED_OK, 4L));
	}

	@Test
	void productRepositoryShouldCountProductsAddedAndRemovedAndDelegateEverythingElse() {
		ProductRepository counted = counting.count(productRepository);
		Product product = new Product(PRODUCT_ID);
		when(productRepository.getProductIds()).thenReturn(List.of(PRODUCT_ID));
		when(productRepository.getProductById(PRODUCT_ID)).thenReturn(Optional.of(product));
		doNothing().doThrow(new RepositoryException("duplicate")).when(productRepository).addProduct(product);

		counted.addProduct(product);
		assertThatExceptionOfType(RepositoryException.class).isThrownBy(() -> counted.addProduct(product));
		counted.removeProduct(product);
		assertThat(counted.getProductIds()).containsExactly(PRODUCT_ID);
		assertThat(counted.getProductById(PRODUCT_ID)).contains(product);
		counted.getFeatures(product);
		counted.getPlans(product);

		verify(productRepository).removeProduct(product);
		verify(productRepository).getFeatures(product);
		verify(productRepository).getPlans(product);
		assertThat(usageSharing.counters().snapshotAndReset()).containsOnly(
				Map.entry(UsageCounter.PRODUCT_CREATED_OK, 1L),
				Map.entry(UsageCounter.PRODUCT_CREATED_ERROR, 1L),
				Map.entry(UsageCounter.PRODUCT_REMOVED_OK, 1L));
	}

	@Test
	void callMadeByWrappedTrackerToWrappedVerifiersShouldBeCountedOnce() {
		LimitVerifier countedLimitVerifier = counting.count(limitVerifier);
		SubscriptionVerifier countedSubscriptionVerifier = counting.count(subscriptionVerifier);
		FeatureUsageTracker counted = counting
				.count(new FeatureUsageTrackerImpl(countedLimitVerifier, countedSubscriptionVerifier));
		when(subscriptionVerifier.verifyEntitlement(featureRef, user))
				.thenReturn(SubscriptionVerifDetail.verificationOk());
		when(limitVerifier.getLimitsRemainingUnits(featureRef, user)).thenReturn(Map.of(LIMIT_ID, 4L));

		counted.recordFeatureUsage(featureRef, user, units);
		counted.verifyLimits(featureRef, user, units);

		verify(limitVerifier).recordFeatureUsage(featureRef, user, units);
		assertThat(usageSharing.counters().snapshotAndReset()).containsOnly(
				Map.entry(UsageCounter.USAGE_RECORDED_OK, 1L),
				Map.entry(UsageCounter.LIMIT_CHECK_WITHIN, 1L));

		countedSubscriptionVerifier.verifyEntitlement(featureRef, user);
		assertThat(usageSharing.counters().snapshotAndReset())
				.containsOnly(Map.entry(UsageCounter.ENTITLEMENT_CHECK_ALLOWED, 1L));
	}

	@Test
	void reportShouldHoldCountsAndTotalsButNoneOfTheIdentifiersUsed() throws Exception {
		JdbcDataSource dataSource = createDatabase();
		InMemoryProductRepository inMemoryProducts = new InMemoryProductRepository();
		inMemoryProducts.load(new ByteArrayInputStream(PRODUCTS_JSON.getBytes(StandardCharsets.UTF_8)));
		Path reports = directory.resolve("real-stack-reports.jsonl");
		usageSharing.close();
		usageSharing = UsageSharing.builder().enabled(true).shutdownHook(false).endpoint(UsageSharing.NO_ENDPOINT)
				.exportFile(reports).dataSource(dataSource, "dbo").build();
		counting = UsageCounting.of(usageSharing);
		ProductRepository products = counting.count(inMemoryProducts);
		SubscriptionRepository subscriptions = counting
				.count(new JDBCSubscriptionRepository(dataSource, "dbo", "subscription", "subscription_plan"));
		SubscriptionVerifier entitlements = counting.count(SubscriptionVerifierBuilder
				.withSubscriptionRepository(subscriptions).withDefaultSubscriptionFeatureManager(products).build());
		LimitVerifier limits = counting.count(LimitVerifierBuilder.of(products).withDefaultLimitRuleResolver()
				.withJdbcUsageRepository(dataSource, "dbo", "usage").build());
		FeatureUsageTracker tracker = counting.count(FeatureUsageTracker.Builder.build(limits, entitlements));
		UserGrouping group = new DirectoryGroup(GROUP_ID);
		Subscription subscription = new Subscription(SUBSCRIPTION_ID);
		subscription.setStatus(SubscriptionStatus.ACTIVE);
		subscription.setPlans(Map.of(PRODUCT_ID, PLAN_ID));
		Product otherProduct = new Product("SECRET-OTHER-PRODUCT-ID");

		products.addProduct(otherProduct);
		assertThatExceptionOfType(RuntimeException.class).isThrownBy(() -> products.addProduct(otherProduct));
		products.removeProduct(otherProduct);
		subscriptions.create(subscription);
		assertThatExceptionOfType(RuntimeException.class).isThrownBy(() -> subscriptions.create(subscription));
		subscriptions.cancel(SUBSCRIPTION_ID);
		subscriptions.activate(SUBSCRIPTION_ID);
		assertThat(entitlements.verifyEntitlement(featureRef, new Subscription(SUBSCRIPTION_ID)).isFeatureAllowed())
				.isTrue();
		assertThat(entitlements.isFeatureAllowed(featureRef, new Subscription("SECRET-UNKNOWN-SUBSCRIPTION-ID")))
				.isFalse();
		tracker.recordFeatureUsage(featureRef, user, Map.of(LIMIT_ID, 2L));
		assertThatExceptionOfType(LimitExceededException.class)
				.isThrownBy(() -> tracker.recordFeatureUsage(featureRef, user, units));
		assertThatExceptionOfType(RuntimeException.class).isThrownBy(
				() -> tracker.recordFeatureUsage(new FeatureRef(PRODUCT_ID, "SECRET-MISSING-FEATURE-ID"), user, units));
		assertThat(tracker.verifyLimits(featureRef, user, units).featureStatus())
				.isEqualTo(FeatureStatus.LIMIT_EXCEEDED);
		assertThat(tracker.verifyLimits(featureRef, group, units).featureStatus()).isEqualTo(FeatureStatus.AVAILABLE);
		assertThat(tracker.verifyLimits(featureRef, new Subscription("SECRET-UNKNOWN-SUBSCRIPTION-ID"), units)
				.featureStatus()).isEqualTo(FeatureStatus.NOT_ALLOWED);
		tracker.reduceFeatureUsage(featureRef, user, units);
		tracker.getUsageInfo(featureRef, user);
		assertThat(limits.isWithinLimits(featureRef, group, units)).isTrue();
		limits.getLimitsRemainingUnits(featureRef, group);
		usageSharing.reportNow();

		List<String> lines = Files.readAllLines(reports);
		assertThat(lines).hasSize(1);
		String report = lines.get(0);
		assertThat(report).doesNotContainIgnoringCase("secret")
				.doesNotContain(PRODUCT_ID, FEATURE_ID, LIMIT_ID, PLAN_ID, SUBSCRIPTION_ID, USER_ID, GROUP_ID,
						DATABASE_NAME, "jdbc:", "localhost", "127.0.0.1");
		assertThat(report).contains("\"state\":{\"products\":1,\"features\":1,\"plans\":1}");
		assertThat(report).contains("\"counts\":{"
				+ "\"entitlement_check.allowed\":1,\"entitlement_check.denied\":1,"
				+ "\"limit_check.within\":2,\"limit_check.exceeded\":1,\"limit_check.not_allowed\":1,"
				+ "\"usage_recorded.ok\":1,\"usage_recorded.limit_exceeded\":1,\"usage_recorded.error\":1,"
				+ "\"usage_reduced.ok\":1,\"usage_read.ok\":2,"
				+ "\"product_created.ok\":1,\"product_created.error\":1,\"product_removed.ok\":1,"
				+ "\"subscription_created.ok\":1,\"subscription_created.error\":1,"
				+ "\"subscription_status_changed.ok\":2}");
	}

	private JdbcDataSource createDatabase() throws Exception {
		JdbcDataSource dataSource = new JdbcDataSource();
		dataSource.setURL("jdbc:h2:mem:" + DATABASE_NAME + "-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("CREATE SCHEMA IF NOT EXISTS dbo");
			statement.execute("CREATE TABLE dbo.usage (usage_id IDENTITY, feature_id VARCHAR(255), "
					+ "product_id VARCHAR(255), user_grouping VARCHAR(255), limit_id VARCHAR(255), "
					+ "window_start TIMESTAMP, window_end TIMESTAMP, units INT, expiration_date TIMESTAMP, "
					+ "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY (usage_id))");
			statement.execute("CREATE TABLE dbo.subscription (subscription_id VARCHAR(255) PRIMARY KEY, "
					+ "status VARCHAR(50) NOT NULL, expiration_date TIMESTAMP NULL)");
			statement.execute("CREATE TABLE dbo.subscription_plan (subscription_id VARCHAR(255) NOT NULL, "
					+ "product_id VARCHAR(255) NOT NULL, plan_id VARCHAR(255) NOT NULL, "
					+ "PRIMARY KEY (subscription_id, product_id))");
		}
		return dataSource;
	}

}
