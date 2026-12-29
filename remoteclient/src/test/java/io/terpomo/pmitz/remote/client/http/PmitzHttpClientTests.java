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

package io.terpomo.pmitz.remote.client.http;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.stream.Stream;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.terpomo.pmitz.core.FeatureStatus;
import io.terpomo.pmitz.core.exception.FeatureNotAllowedException;
import io.terpomo.pmitz.core.exception.FeatureNotFoundException;
import io.terpomo.pmitz.core.exception.LimitExceededException;
import io.terpomo.pmitz.core.exception.RepositoryException;
import io.terpomo.pmitz.core.subjects.DirectoryGroup;
import io.terpomo.pmitz.core.subjects.IndividualUser;
import io.terpomo.pmitz.core.subjects.UserGrouping;
import io.terpomo.pmitz.core.subscriptions.FeatureRef;
import io.terpomo.pmitz.core.subscriptions.Subscription;
import io.terpomo.pmitz.core.subscriptions.SubscriptionStatus;
import io.terpomo.pmitz.core.subscriptions.SubscriptionVerifDetail;
import io.terpomo.pmitz.remote.client.AuthenticationException;
import io.terpomo.pmitz.remote.client.RemoteCallException;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@WireMockTest
@ExtendWith(MockitoExtension.class)
class PmitzHttpClientTests {

	private static final String AUTH_HEADER_NAME = "x-api-key";

	private final String authHeaderValue = "api-key-val";

	private final String jsonRequestBody = """
			{
				"reduceUnits" : false,
				"units" : {
					"limit1" : 1,
					"limit2" : 2
				}
			}
			""";

	@Mock
	PmitzHttpAuthProvider httpAuthProviderMock;

	@BeforeEach
	void setup() {
		when(httpAuthProviderMock.getAuthenticationHeaders())
				.thenReturn(Collections.singletonMap(AUTH_HEADER_NAME, authHeaderValue));
	}

	private static Stream<Arguments> userGroupingsProvider() {
		return Stream.of(
				Arguments.of(new Subscription("paidCustomer001"), "/subscriptions/paidCustomer001"),
				Arguments.of(new IndividualUser("user001"), "/users/user001"),
				Arguments.of(new DirectoryGroup("internalUsers"), "/directory-groups/internalUsers")
		);
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void getLimitsRemainingUnitsShouldParseHttpResponseWhenRemoteResponse200(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {
		String featureId = "newPicUpload";
		String productId = "picUpload";

		String jsonResponse = """
				{
					"featureStatus" : "AVAILABLE",
					"remainingUsageUnits" : {
						"limit1" : 10,
						"limit2" : 6
					}
				}
				""";

		stubFor(get(endpoint + "/usage/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withBody(jsonResponse).withStatus(200)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		var featureRef = new FeatureRef(productId, featureId);
		var featureUsageInfo = pmitzHttpClient.getLimitsRemainingUnits(featureRef, userGrouping);

		assertThat(featureUsageInfo).isNotNull();
		assertThat(featureUsageInfo.featureStatus()).isEqualTo(FeatureStatus.AVAILABLE);
		var remainigUnits = featureUsageInfo.remainingUsageUnits();
		assertThat(remainigUnits).containsEntry("limit1", 10L)
				.containsEntry("limit2", 6L);
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void getLimitsRemainingUnitsShouldThrowExceptionWhenRemote4Xx(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {

		stubFor(get(endpoint + "/usage/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(400)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		var featureRef = new FeatureRef("picUpload", "newPicUpload");
		assertThatThrownBy(() -> pmitzHttpClient.getLimitsRemainingUnits(featureRef, userGrouping))
				.isInstanceOf(FeatureNotFoundException.class);
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void getLimitsRemainingUnitsShouldThrowExceptionWhenRemoteError(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {

		stubFor(get(endpoint + "/usage/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(500)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		var featureRef = new FeatureRef("picUpload", "newPicUpload");
		assertThatThrownBy(() -> pmitzHttpClient.getLimitsRemainingUnits(featureRef, userGrouping))
				.isInstanceOf(RemoteCallException.class);
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void recordOrReduceRemoteShouldNotThrowExceptionWhenResponse200(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {
		String featureId = "newPicUpload";
		String productId = "picUpload";
		var featureRef = new FeatureRef(productId, featureId);

		stubFor(post(endpoint + "/usage/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.withRequestBody(equalToJson(jsonRequestBody))
				.willReturn(aResponse().withStatus(200)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		assertThatCode(() -> pmitzHttpClient.recordOrReduce(featureRef, userGrouping, Map.of("limit1", 1L, "limit2", 2L), false))
				.doesNotThrowAnyException();
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void recordOrReduceRemoteShouldThrowLimitExceededExceptionWhenResponse422(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {
		String featureId = "newPicUpload";
		String productId = "picUpload";
		var featureRef = new FeatureRef(productId, featureId);

		stubFor(post(endpoint + "/usage/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.withRequestBody(equalToJson(jsonRequestBody))
				.willReturn(aResponse().withStatus(422)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		var additionalUnits = Map.of("limit1", 1L, "limit2", 2L);
		assertThatThrownBy(() -> pmitzHttpClient.recordOrReduce(featureRef, userGrouping, additionalUnits, false))
				.isInstanceOf(LimitExceededException.class);
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void recordOrReduceRemoteShouldThrowRemoteCallExceptionWnenResponse4xx(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {
		String featureId = "newPicUpload";
		String productId = "picUpload";
		var featureRef = new FeatureRef(productId, featureId);

		stubFor(post(endpoint + "/usage/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.withRequestBody(equalToJson(jsonRequestBody))
				.willReturn(aResponse().withStatus(400)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		var additionalUnits = Map.of("limit1", 1L, "limit2", 2L);
		assertThatThrownBy(() -> pmitzHttpClient.recordOrReduce(featureRef, userGrouping, additionalUnits, false))
				.isInstanceOf(FeatureNotFoundException.class);
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void recordOrReduceRemoteShouldThrowRemoteCallExceptionWhenResponse5xx(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {
		String featureId = "newPicUpload";
		String productId = "picUpload";
		var featureRef = new FeatureRef(productId, featureId);

		stubFor(post(endpoint + "/usage/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.withRequestBody(equalToJson(jsonRequestBody))
				.willReturn(aResponse().withStatus(500)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		var additionalUnits = Map.of("limit1", 1L, "limit2", 2L);
		assertThatThrownBy(() -> pmitzHttpClient.recordOrReduce(featureRef, userGrouping, additionalUnits, false))
				.isInstanceOf(RemoteCallException.class);
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void verifyLimitsShouldReturnRemoteResponse(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {
		String featureId = "newPicUpload";
		String productId = "picUpload";

		String jsonResponse = """
				{
					"featureStatus" : "AVAILABLE",
					"remainingUsageUnits" : {
						"limit1" : 10,
						"limit2" : 6
					}
				}
				""";

		stubFor(post(endpoint + "/limits-check/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withBody(jsonResponse).withStatus(200)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		var featureRef = new FeatureRef(productId, featureId);
		var featureUsageInfo = pmitzHttpClient.verifyLimits(featureRef, userGrouping, Map.of("limit1", 1L));

		assertThat(featureUsageInfo).isNotNull();
		assertThat(featureUsageInfo.featureStatus()).isEqualTo(FeatureStatus.AVAILABLE);
		var remainigUnits = featureUsageInfo.remainingUsageUnits();
		assertThat(remainigUnits).containsEntry("limit1", 10L)
				.containsEntry("limit2", 6L);
	}

	@Test
	void uploadProductShouldSendPostRequest(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		String jsonProduct = """
				{"productId": "picshare"}
				""";

		stubFor(post("/products")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.withRequestBody(equalToJson(jsonProduct))
				.willReturn(aResponse().withStatus(200)));

		var inputStream = new ByteArrayInputStream(jsonProduct.getBytes(StandardCharsets.UTF_8));

		assertThatCode(() -> pmitzHttpClient.uploadProduct(inputStream))
				.doesNotThrowAnyException();
	}

	@Test
	void uploadProductShouldThrowExceptionWhenProductExists(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		String jsonProduct = """
				{"productId": "picshare"}
				""";

		stubFor(post("/products")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.withRequestBody(equalToJson(jsonProduct))
				.willReturn(aResponse().withStatus(409)));

		var inputStream = new ByteArrayInputStream(jsonProduct.getBytes(StandardCharsets.UTF_8));

		assertThatThrownBy(() -> pmitzHttpClient.uploadProduct(inputStream))
				.isInstanceOf(RepositoryException.class)
				.hasMessage("Product already exists");
	}

	@Test
	void removeProductShouldSendDeleteRequest(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		stubFor(delete("/products/aProductId")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(200)));

		assertThatCode(() -> pmitzHttpClient.removeProduct("aProductId"))
				.doesNotThrowAnyException();
	}

	@Test
	void removeProductShouldThrowExceptionWhenRemoteResponse404(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		stubFor(delete("/products/aProductId")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(404)));

		assertThatThrownBy(() -> pmitzHttpClient.removeProduct("aProductId"))
				.isInstanceOf(RepositoryException.class)
				.hasMessage("Product not found with id aProductId");
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void verifySubscriptionShouldReturnVerifDetailWhenResponse200(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {
		String featureId = "newPicUpload";
		String productId = "picUpload";

		String jsonResponse = """
				{
					"featureAllowed" : true,
					"errorCause" : null
				}
				""";

		stubFor(get(endpoint + "/subscription-check/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withBody(jsonResponse).withStatus(200)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		var featureRef = new FeatureRef(productId, featureId);
		var verifDetail = pmitzHttpClient.verifySubscription(featureRef, userGrouping);

		assertThat(verifDetail).isNotNull();
		assertThat(verifDetail.isFeatureAllowed()).isTrue();
		assertThat(verifDetail.getErrorCause()).isNull();
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void verifySubscriptionShouldReturnErrorCauseWhenFeatureNotAllowed(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {
		String featureId = "newPicUpload";
		String productId = "picUpload";

		String jsonResponse = """
				{
					"featureAllowed" : false,
					"errorCause" : "INVALID_SUBSCRIPTION"
				}
				""";

		stubFor(get(endpoint + "/subscription-check/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withBody(jsonResponse).withStatus(200)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		var featureRef = new FeatureRef(productId, featureId);
		var verifDetail = pmitzHttpClient.verifySubscription(featureRef, userGrouping);

		assertThat(verifDetail).isNotNull();
		assertThat(verifDetail.isFeatureAllowed()).isFalse();
		assertThat(verifDetail.getErrorCause()).isEqualTo(SubscriptionVerifDetail.ErrorCause.INVALID_SUBSCRIPTION);
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void verifySubscriptionShouldThrowExceptionWhenResponse4xx(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {
		stubFor(get(endpoint + "/subscription-check/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(400)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		var featureRef = new FeatureRef("picUpload", "newPicUpload");
		assertThatThrownBy(() -> pmitzHttpClient.verifySubscription(featureRef, userGrouping))
				.isInstanceOf(FeatureNotFoundException.class);
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void verifySubscriptionShouldThrowExceptionWhenResponse5xx(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {
		stubFor(get(endpoint + "/subscription-check/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(500)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		var featureRef = new FeatureRef("picUpload", "newPicUpload");
		assertThatThrownBy(() -> pmitzHttpClient.verifySubscription(featureRef, userGrouping))
				.isInstanceOf(RemoteCallException.class);
	}

	@ParameterizedTest
	@MethodSource({"userGroupingsProvider"})
	void verifySubscriptionShouldThrowAuthExceptionWhenResponse401(UserGrouping userGrouping, String endpoint, WireMockRuntimeInfo wmRuntimeInfo) {
		stubFor(get(endpoint + "/subscription-check/picUpload/newPicUpload")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(401)));

		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		var featureRef = new FeatureRef("picUpload", "newPicUpload");
		assertThatThrownBy(() -> pmitzHttpClient.verifySubscription(featureRef, userGrouping))
				.isInstanceOf(AuthenticationException.class);
	}

	@Test
	void createSubscriptionShouldSendPostRequest(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		stubFor(post("/subscriptions")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(201)));

		var subscription = new Subscription("sub001");
		subscription.setStatus(SubscriptionStatus.ACTIVE);

		assertThatCode(() -> pmitzHttpClient.createSubscription(subscription))
				.doesNotThrowAnyException();
	}

	@Test
	void createSubscriptionShouldThrowExceptionWhenSubscriptionExists(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		stubFor(post("/subscriptions")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(409)));

		var subscription = new Subscription("sub001");

		assertThatThrownBy(() -> pmitzHttpClient.createSubscription(subscription))
				.isInstanceOf(RepositoryException.class)
				.hasMessage("Subscription already exists");
	}

	@Test
	void createSubscriptionShouldThrowAuthExceptionWhenResponse401(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		stubFor(post("/subscriptions")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(401)));

		var subscription = new Subscription("sub001");

		assertThatThrownBy(() -> pmitzHttpClient.createSubscription(subscription))
				.isInstanceOf(AuthenticationException.class);
	}

	@Test
	void createSubscriptionShouldThrowRemoteCallExceptionWhenResponse4xx(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		stubFor(post("/subscriptions")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(400)));

		var subscription = new Subscription("sub001");

		assertThatThrownBy(() -> pmitzHttpClient.createSubscription(subscription))
				.isInstanceOf(RemoteCallException.class);
	}

	@Test
	void findSubscriptionShouldReturnSubscriptionWhenFound(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		String jsonResponse = """
				{
					"subscriptionId" : "sub001",
					"status" : "ACTIVE"
				}
				""";

		stubFor(get("/subscriptions/sub001")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withBody(jsonResponse).withStatus(200)));

		var result = pmitzHttpClient.findSubscription("sub001");

		assertThat(result).isPresent();
		assertThat(result.get().getSubscriptionId()).isEqualTo("sub001");
		assertThat(result.get().getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
	}

	@Test
	void findSubscriptionShouldReturnEmptyWhenNotFound(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		stubFor(get("/subscriptions/sub001")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(404)));

		var result = pmitzHttpClient.findSubscription("sub001");

		assertThat(result).isEmpty();
	}

	@Test
	void findSubscriptionShouldThrowAuthExceptionWhenResponse401(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		stubFor(get("/subscriptions/sub001")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(401)));

		assertThatThrownBy(() -> pmitzHttpClient.findSubscription("sub001"))
				.isInstanceOf(AuthenticationException.class);
	}

	@Test
	void findSubscriptionShouldThrowRemoteCallExceptionWhenResponse4xx(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		stubFor(get("/subscriptions/sub001")
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(400)));

		assertThatThrownBy(() -> pmitzHttpClient.findSubscription("sub001"))
				.isInstanceOf(RemoteCallException.class);
	}

	@Test
	void updateSubscriptionStatusShouldSendPatchRequest(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		String expectedRequestBody = """
				{
					"status" : "SUSPENDED"
				}
				""";

		stubFor(patch(urlEqualTo("/subscriptions/sub001/status"))
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.withRequestBody(equalToJson(expectedRequestBody))
				.willReturn(aResponse().withStatus(200)));

		assertThatCode(() -> pmitzHttpClient.updateSubscriptionStatus("sub001", SubscriptionStatus.SUSPENDED))
				.doesNotThrowAnyException();
	}

	@Test
	void updateSubscriptionStatusShouldThrowExceptionWhenNotFound(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		stubFor(patch(urlEqualTo("/subscriptions/sub001/status"))
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(404)));

		assertThatThrownBy(() -> pmitzHttpClient.updateSubscriptionStatus("sub001", SubscriptionStatus.SUSPENDED))
				.isInstanceOf(RepositoryException.class)
				.hasMessage("Subscription not found with id sub001");
	}

	@Test
	void updateSubscriptionStatusShouldThrowAuthExceptionWhenResponse401(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		stubFor(patch(urlEqualTo("/subscriptions/sub001/status"))
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(401)));

		assertThatThrownBy(() -> pmitzHttpClient.updateSubscriptionStatus("sub001", SubscriptionStatus.SUSPENDED))
				.isInstanceOf(AuthenticationException.class);
	}

	@Test
	void updateSubscriptionStatusShouldThrowRemoteCallExceptionWhenResponse4xx(WireMockRuntimeInfo wmRuntimeInfo) {
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		stubFor(patch(urlEqualTo("/subscriptions/sub001/status"))
				.withHeader(AUTH_HEADER_NAME, equalTo(authHeaderValue))
				.willReturn(aResponse().withStatus(400)));

		assertThatThrownBy(() -> pmitzHttpClient.updateSubscriptionStatus("sub001", SubscriptionStatus.SUSPENDED))
				.isInstanceOf(RemoteCallException.class);
	}

	@Test
	void featureCallShouldThrowRemoteCallExceptionWithDetailWhenResponse500(WireMockRuntimeInfo wmRuntimeInfo) {
		stubUsageError(500, "{\"detail\" : \"Unexpected error. See server logs for errorId 123\"}");
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);
		var featureRef = new FeatureRef("picUpload", "newPicUpload");
		var user = new IndividualUser("user001");

		assertThatExceptionOfType(RemoteCallException.class)
				.isThrownBy(() -> pmitzHttpClient.getLimitsRemainingUnits(featureRef, user))
				.withMessage("Unexpected error. See server logs for errorId 123");
	}

	@Test
	void featureCallShouldThrowFeatureNotAllowedExceptionWhenResponse403(WireMockRuntimeInfo wmRuntimeInfo) {
		stubUsageError(403, "{\"detail\" : \"Feature not allowed for userGrouping\"}");
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);
		var featureRef = new FeatureRef("picUpload", "newPicUpload");
		var user = new IndividualUser("user001");

		assertThatExceptionOfType(FeatureNotAllowedException.class)
				.isThrownBy(() -> pmitzHttpClient.getLimitsRemainingUnits(featureRef, user))
				.withMessage("Feature not allowed for userGrouping");
	}

	@Test
	void featureCallShouldThrowFeatureNotFoundExceptionWithDetailWhenResponse400(WireMockRuntimeInfo wmRuntimeInfo) {
		stubUsageError(400, "{\"detail\" : \"Product not found: picUpload\"}");
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);
		var featureRef = new FeatureRef("picUpload", "newPicUpload");
		var user = new IndividualUser("user001");

		assertThatExceptionOfType(FeatureNotFoundException.class)
				.isThrownBy(() -> pmitzHttpClient.getLimitsRemainingUnits(featureRef, user))
				.withMessage("Product not found: picUpload");
	}

	@Test
	void featureCallShouldFallBackToReasonPhraseWhenErrorBodyIsNotJson(WireMockRuntimeInfo wmRuntimeInfo) {
		stubUsageError(502, "<html>Bad gateway</html>");
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);
		var featureRef = new FeatureRef("picUpload", "newPicUpload");
		var user = new IndividualUser("user001");

		assertThatExceptionOfType(RemoteCallException.class)
				.isThrownBy(() -> pmitzHttpClient.getLimitsRemainingUnits(featureRef, user))
				.withMessage("Bad Gateway");
	}

	@Test
	void findSubscriptionShouldIncludeDetailWhenResponse500(WireMockRuntimeInfo wmRuntimeInfo) {
		stubFor(get("/subscriptions/sub001")
				.willReturn(aResponse().withStatus(500).withBody("{\"detail\" : \"errorId 123\"}")));
		var pmitzHttpClient = new PmitzHttpClient(wmRuntimeInfo.getHttpBaseUrl(), httpAuthProviderMock);

		assertThatExceptionOfType(RemoteCallException.class)
				.isThrownBy(() -> pmitzHttpClient.findSubscription("sub001"))
				.withMessage("Error encountered while finding subscription : errorId 123");
	}

	private void stubUsageError(int status, String body) {
		stubFor(get("/users/user001/usage/picUpload/newPicUpload")
				.willReturn(aResponse().withStatus(status).withBody(body)));
	}
}
