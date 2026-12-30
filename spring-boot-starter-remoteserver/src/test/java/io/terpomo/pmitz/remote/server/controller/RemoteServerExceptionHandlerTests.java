/*
 * Copyright 2026 the original author or authors.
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

package io.terpomo.pmitz.remote.server.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.terpomo.pmitz.all.usage.tracker.FeatureUsageTracker;
import io.terpomo.pmitz.core.exception.FeatureNotAllowedException;
import io.terpomo.pmitz.core.exception.RepositoryException;
import io.terpomo.pmitz.core.subjects.IndividualUser;
import io.terpomo.pmitz.core.subscriptions.FeatureRef;
import io.terpomo.pmitz.core.subscriptions.SubscriptionVerifier;
import io.terpomo.pmitz.remote.server.config.EndpointAutoConfiguration;
import io.terpomo.pmitz.remote.server.security.apikey.ApiKeyAuthentication;
import io.terpomo.pmitz.remote.server.security.apikey.AuthenticationService;
import io.terpomo.pmitz.remote.server.security.apikey.SecurityConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = UserGroupingController.class)
@Import({SecurityConfig.class, RemoteServerExceptionHandler.class})
class RemoteServerExceptionHandlerTests {

	private static final String USAGE_URL = "/users/theId/usage/product1/feature1";

	@MockitoBean
	AuthenticationService authenticationService;
	@MockitoBean
	FeatureUsageTracker featureUsageTracker;
	@MockitoBean
	SubscriptionVerifier subscriptionVerifier;
	@Autowired
	MockMvc mockMvc;

	@BeforeEach
	void setup() {
		doReturn(new ApiKeyAuthentication("test-api-key", AuthorityUtils.NO_AUTHORITIES))
				.when(authenticationService).getAuthentication(any());
	}

	@Test
	void unexpectedErrorShouldReturnStatus500WithErrorIdAndWithoutInternalDetails() throws Exception {
		when(featureUsageTracker.getUsageInfo(any(), any())).thenThrow(new RepositoryException("secret_table is locked"));

		mockMvc.perform(get(USAGE_URL))
				.andExpect(status().isInternalServerError())
				.andExpect(content().contentTypeCompatibleWith("application/problem+json"))
				.andExpect(jsonPath("$.status").value(500))
				.andExpect(jsonPath("$.errorId").isNotEmpty())
				.andExpect(jsonPath("$.detail", containsString("errorId")))
				.andExpect(content().string(not(containsString("secret_table"))));
	}

	@Test
	void illegalArgumentShouldReturnStatus400WithDetail() throws Exception {
		when(featureUsageTracker.getUsageInfo(any(), any())).thenThrow(new IllegalArgumentException("Product not found: product1"));

		mockMvc.perform(get(USAGE_URL))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail").value("Product not found: product1"));
	}

	@Test
	void invalidUserGroupingTypeShouldReturnStatus400() throws Exception {
		mockMvc.perform(get("/unknown/theId/usage/product1/feature1"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail", startsWith("Invalid grouping type")));
	}

	@Test
	void featureNotAllowedShouldReturnStatus403WithDetail() throws Exception {
		doThrow(new FeatureNotAllowedException("Feature not allowed", new FeatureRef("product1", "feature1"), new IndividualUser("theId")))
				.when(featureUsageTracker).recordFeatureUsage(any(), any(), any());

		mockMvc.perform(post(USAGE_URL).contentType("application/json")
						.content("{\"reduceUnits\": false, \"units\": {\"limit1\": 1}}"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value("Feature not allowed"));
	}

	@Test
	void invalidUnitsShouldReturnStatus400AndNotRecordUsage() throws Exception {
		mockMvc.perform(post(USAGE_URL).contentType("application/json")
						.content("{\"reduceUnits\": false, \"units\": {\"limit1\": -1}}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail").value("Additional units must be positive numbers"));

		verifyNoInteractions(featureUsageTracker);
	}

	@Test
	void malformedJsonShouldStillReturnStatus400() throws Exception {
		mockMvc.perform(post(USAGE_URL).contentType("application/json").content("{not json"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void autoConfigurationShouldRegisterExceptionHandler() {
		assertThat(EndpointAutoConfiguration.class.getAnnotation(Import.class).value())
				.contains(RemoteServerExceptionHandler.class);
	}
}
