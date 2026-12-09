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
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import io.terpomo.pmitz.usagesharing.UsageSharing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"pmitz-api-key=secret-api-key", "pmitz.usage-sharing.enabled=true",
		"pmitz.usage-sharing.endpoint=none", "pmitz.usage-sharing.workspace=integration test",
		"pmitz.usage-sharing.link=abc123def456", "PMITZ_DEPLOYMENT=docker"})
class UsageSharingRemoteServerTests {

	private static final String API_KEY = "secret-api-key";

	private static final String USER_ID = "secret-user-id";

	private static final String SUBSCRIPTION_ID = "secret-subscription-id";

	private static final String USAGE_URL = "/users/" + USER_ID + "/usage/picshare/upload";

	@TempDir
	static Path directory;

	@Autowired
	MockMvc mockMvc;

	@Autowired
	UsageSharing usageSharing;

	@Autowired
	DataSource dataSource;

	private final ObjectMapper objectMapper = new ObjectMapper();

	@DynamicPropertySource
	static void exportFile(DynamicPropertyRegistry registry) {
		registry.add("pmitz.usage-sharing.export-file", () -> directory.resolve("reports.jsonl").toString());
	}

	@Test
	void eachKindOfCallShouldBeCountedOnceAndReportedWithoutAnyIdentifier() throws Exception {
		String product = new ClassPathResource("/product-picshare.json").getContentAsString(StandardCharsets.UTF_8);
		String subscription = "{\"subscriptionId\": \"" + SUBSCRIPTION_ID + "\", \"status\": \"ACTIVE\"}";
		String units = "{\"Maximum picture size\": 1}";

		call(post("/products").content(product), 200);
		call(post("/products").content(product), 409);
		call(post("/subscriptions").content(subscription), 200);
		call(post("/subscriptions").content(subscription), 409);
		call(get("/subscriptions/" + SUBSCRIPTION_ID), 200);
		call(patch("/subscriptions/" + SUBSCRIPTION_ID + "/status").content("{\"status\": \"SUSPENDED\"}"), 200);
		call(get("/users/" + USER_ID + "/subscription-check/picshare/upload"), 200);
		call(get("/subscriptions/" + SUBSCRIPTION_ID + "/subscription-check/picshare/upload"), 200);
		call(post("/users/" + USER_ID + "/limits-check/picshare/upload").content(units), 200);
		call(post("/subscriptions/" + SUBSCRIPTION_ID + "/limits-check/picshare/upload").content(units), 200);
		call(post(USAGE_URL).content("{\"units\": {\"Maximum picture size\": 8}, \"reduceUnits\": false}"), 200);
		call(post(USAGE_URL).content("{\"units\": {\"Maximum picture size\": 8}, \"reduceUnits\": false}"), 422);
		call(post("/users/" + USER_ID + "/limits-check/picshare/upload").content("{\"Maximum picture size\": 5}"),
				200);
		call(post(USAGE_URL).content("{\"units\": {\"Maximum picture size\": 3}, \"reduceUnits\": true}"), 200);
		call(get(USAGE_URL), 200);
		mockMvc.perform(get(USAGE_URL)).andExpect(status().isUnauthorized());
		usageSharing.reportNow();
		call(delete("/products/picshare"), 200);
		call(delete("/products/picshare"), 404);
		usageSharing.reportNow();

		List<String> lines = Files.readAllLines(directory.resolve("reports.jsonl"));
		assertThat(lines).hasSize(2);
		JsonNode first = objectMapper.readTree(lines.get(0));
		JsonNode second = objectMapper.readTree(lines.get(1));
		assertThat(objectMapper.writeValueAsString(first.get("counts"))).isEqualTo("{"
				+ "\"entitlement_check.allowed\":1,\"entitlement_check.denied\":1,"
				+ "\"limit_check.within\":1,\"limit_check.exceeded\":1,\"limit_check.not_allowed\":1,"
				+ "\"usage_recorded.ok\":1,\"usage_recorded.limit_exceeded\":1,"
				+ "\"usage_reduced.ok\":1,\"usage_read.ok\":1,"
				+ "\"product_created.ok\":1,"
				+ "\"subscription_created.ok\":1,\"subscription_status_changed.ok\":1}");
		assertThat(objectMapper.writeValueAsString(first.get("state")))
				.isEqualTo("{\"products\":1,\"features\":2,\"plans\":0,\"subscriptions\":1}");
		assertThat(objectMapper.writeValueAsString(second.get("counts"))).isEqualTo("{\"product_removed.ok\":1}");
		assertThat(second.get("state").get("products").asLong()).isZero();
		assertThat(first.get("product").get("name").asString()).isEqualTo("pmitz-remoteserver");
		assertThat(first.get("deployment").asString()).isEqualTo("docker");
		assertThat(first.get("workspace").asString()).isEqualTo("integration test");
		assertThat(first.get("link").asString()).isEqualTo("abc123def456");
		assertThat(first.get("account").isNull()).isTrue();
		assertThat(first.get("sequence").asLong()).isEqualTo(1);
		assertThat(second.get("sequence").asLong()).isEqualTo(2);
		assertThat(second.get("replicaId")).isEqualTo(first.get("replicaId"));
		assertThat(storedInstallationIds()).containsExactly(first.get("installationId").asString());
		assertThat(String.join("\n", lines)).doesNotContainIgnoringCase("secret").doesNotContain("picshare",
				"upload", "Maximum picture size", USER_ID, SUBSCRIPTION_ID, API_KEY, "jdbc:", "localhost");
	}

	private void call(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
		mockMvc.perform(request.header("X-Api-Key", API_KEY).contentType("application/json"))
				.andExpect(status().is(expectedStatus));
	}

	private List<String> storedInstallationIds() throws Exception {
		List<String> installationIds = new ArrayList<>();
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet resultSet = statement.executeQuery(
						"SELECT installation_id FROM dbo.usage_sharing_installation")) {
			while (resultSet.next()) {
				installationIds.add(resultSet.getString(1));
			}
		}
		return installationIds;
	}

}
