/*
 * Copyright 2027 the original author or authors.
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

package io.terpomo.pmitz.limits.usage.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import io.terpomo.pmitz.core.Feature;
import io.terpomo.pmitz.core.Product;
import io.terpomo.pmitz.core.exception.LimitExceededException;
import io.terpomo.pmitz.core.limits.types.CalendarPeriodRateLimit;
import io.terpomo.pmitz.core.limits.types.CountLimit;
import io.terpomo.pmitz.core.repository.product.inmemory.InMemoryProductRepository;
import io.terpomo.pmitz.core.subjects.IndividualUser;
import io.terpomo.pmitz.core.subscriptions.FeatureRef;
import io.terpomo.pmitz.limits.impl.LimitRuleResolverImpl;
import io.terpomo.pmitz.limits.impl.LimitVerifierImpl;
import io.terpomo.pmitz.limits.impl.strategy.LimitVerificationStrategyDefaultResolver;
import io.terpomo.pmitz.limits.usage.repository.impl.JDBCUsageRepository;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Simultaneous requests of the same user, on a feature that has two limits.
 * The requests start without any existing usage record, and ask for more units than allowed.
 *
 * @author Terpomo Software
 */
public final class ConcurrentUsageScenario {

	private static final int THREADS = 8;
	private static final int REQUESTS_PER_THREAD = 5;
	private static final long COUNT_LIMIT = 30;

	private ConcurrentUsageScenario() {
	}

	public static void verifyNoUsageIsLost(DataSource dataSource, JDBCUsageRepository repository) throws Exception {
		FeatureRef featureRef = new FeatureRef("concurrentProduct", "concurrentFeature");
		IndividualUser user = new IndividualUser("user-" + UUID.randomUUID());
		LimitVerifierImpl limitVerifier = initLimitVerifier(repository, featureRef);

		CyclicBarrier startSignal = new CyclicBarrier(THREADS);
		Callable<Integer> requests = () -> {
			int accepted = 0;
			startSignal.await(30, TimeUnit.SECONDS);
			for (int i = 0; i < REQUESTS_PER_THREAD; i++) {
				try {
					limitVerifier.recordFeatureUsage(featureRef, user, Map.of("total", 1L, "monthly", 1L));
					accepted++;
				}
				catch (LimitExceededException ex) {
					// Expected once the limit is reached
				}
			}
			return accepted;
		};

		int accepted = 0;
		ExecutorService executor = Executors.newFixedThreadPool(THREADS);
		try {
			List<Future<Integer>> results = new ArrayList<>();
			for (int i = 0; i < THREADS; i++) {
				results.add(executor.submit(requests));
			}
			for (Future<Integer> result : results) {
				accepted += result.get(60, TimeUnit.SECONDS);
			}
		}
		finally {
			executor.shutdownNow();
		}

		assertThat(accepted).isEqualTo((int) COUNT_LIMIT);
		assertThat(findUnits(dataSource, repository, user, "total")).containsExactly(COUNT_LIMIT);
		assertThat(findUnits(dataSource, repository, user, "monthly")).containsExactly(COUNT_LIMIT);
	}

	private static LimitVerifierImpl initLimitVerifier(JDBCUsageRepository repository, FeatureRef featureRef) {
		Product product = new Product(featureRef.productId());
		product.setFeatures(List.of(new Feature(product, featureRef.featureId(), List.of(
				new CountLimit("total", COUNT_LIMIT),
				new CalendarPeriodRateLimit("monthly", 1000, CalendarPeriodRateLimit.Periodicity.MONTH)))));
		InMemoryProductRepository productRepository = new InMemoryProductRepository();
		productRepository.addProduct(product);
		return new LimitVerifierImpl(new LimitRuleResolverImpl(), new LimitVerificationStrategyDefaultResolver(),
				repository, productRepository);
	}

	private static List<Long> findUnits(DataSource dataSource, JDBCUsageRepository repository,
			IndividualUser user, String limitId) throws Exception {
		List<Long> units = new ArrayList<>();
		try (Connection connection = dataSource.getConnection();
				PreparedStatement statement = connection.prepareStatement(
						"SELECT units FROM " + repository.getFullTableName() + " WHERE limit_id = ? AND user_grouping = ?")) {
			statement.setString(1, limitId);
			statement.setString(2, user.getId());
			try (ResultSet resultSet = statement.executeQuery()) {
				while (resultSet.next()) {
					units.add(resultSet.getLong("units"));
				}
			}
		}
		return units;
	}
}
