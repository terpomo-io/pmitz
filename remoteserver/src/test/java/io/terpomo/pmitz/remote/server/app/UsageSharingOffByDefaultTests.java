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


package io.terpomo.pmitz.remote.server.app;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import io.terpomo.pmitz.all.usage.tracker.FeatureUsageTracker;
import io.terpomo.pmitz.all.usage.tracker.impl.FeatureUsageTrackerImpl;
import io.terpomo.pmitz.core.repository.product.ProductRepository;
import io.terpomo.pmitz.core.repository.product.inmemory.InMemoryProductRepository;
import io.terpomo.pmitz.core.subscriptions.SubscriptionRepository;
import io.terpomo.pmitz.core.subscriptions.SubscriptionVerifier;
import io.terpomo.pmitz.subscriptions.SubscriptionVerifierImpl;
import io.terpomo.pmitz.subscriptions.jdbc.JDBCSubscriptionRepository;
import io.terpomo.pmitz.usagesharing.UsageSharing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "pmitz-api-key=dummy-api-key")
class UsageSharingOffByDefaultTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	UsageSharing usageSharing;

	@Autowired
	ProductRepository productRepository;

	@Autowired
	SubscriptionRepository subscriptionRepository;

	@Autowired
	SubscriptionVerifier subscriptionVerifier;

	@Autowired
	FeatureUsageTracker featureUsageTracker;

	@Autowired
	DataSource dataSource;

	@Test
	void usageSharingShouldBeOffAndNothingCountedOrStoredUnlessTheOperatorTurnsItOn() throws Exception {
		String product = new ClassPathResource("/product-picshare.json").getContentAsString(StandardCharsets.UTF_8);
		mockMvc.perform(post("/products").header("X-Api-Key", "dummy-api-key").contentType("application/json")
				.content(product)).andExpect(status().isOk());
		usageSharing.reportNow();

		assertThat(usageSharing.isEnabled()).isFalse();
		assertThat(usageSharing.installationId()).isEmpty();
		assertThat(usageSharing.counters().snapshotAndReset()).isEmpty();
		assertThat(productRepository).isExactlyInstanceOf(InMemoryProductRepository.class);
		assertThat(subscriptionRepository).isExactlyInstanceOf(JDBCSubscriptionRepository.class);
		assertThat(subscriptionVerifier).isExactlyInstanceOf(SubscriptionVerifierImpl.class);
		assertThat(featureUsageTracker).isExactlyInstanceOf(FeatureUsageTrackerImpl.class);
		assertThat(storedInstallationIds()).isZero();
	}

	private long storedInstallationIds() throws Exception {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet resultSet = statement.executeQuery(
						"SELECT COUNT(*) FROM dbo.usage_sharing_installation")) {
			resultSet.next();
			return resultSet.getLong(1);
		}
	}

}
