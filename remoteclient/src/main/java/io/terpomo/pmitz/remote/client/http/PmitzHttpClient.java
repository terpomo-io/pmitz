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

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Optional;

import org.apache.hc.client5.http.classic.methods.HttpDelete;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPatch;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.InputStreamEntity;
import org.apache.hc.core5.http.io.entity.StringEntity;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import io.terpomo.pmitz.core.FeatureUsageInfo;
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
import io.terpomo.pmitz.limits.impl.LimitsValidationUtil;
import io.terpomo.pmitz.remote.client.AuthenticationException;
import io.terpomo.pmitz.remote.client.PmitzClient;
import io.terpomo.pmitz.remote.client.RemoteCallException;


public class PmitzHttpClient implements PmitzClient {

	public static final String URL_DELIMITER = "/";
	public static final String CONTENT_TYPE_HEADER = "Content-Type";
	public static final String CONTENT_TYPE_JSON = "application/json";
	public static final String SUBSCRIPTIONS_ENDPOINT = "subscriptions";
	public static final String USERS_ENDPOINT = "users";
	public static final String DIRECTORY_GROUPS_ENDPOINT = "directory-groups";
	private final String url;

	private final CloseableHttpClient httpClient;

	private final ObjectMapper objectMapper;

	private final Map<Class<?>, String> userGroupingTypes;
	private final PmitzHttpAuthProvider authProvider;

	public PmitzHttpClient(String url, PmitzHttpAuthProvider authProvider) {
		this.objectMapper = JsonMapper.builder()
				.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
				.build();

		this.url = url;

		httpClient = HttpClients.createDefault();

		this.authProvider = authProvider;

		userGroupingTypes = Map.of(IndividualUser.class, USERS_ENDPOINT,
				DirectoryGroup.class, DIRECTORY_GROUPS_ENDPOINT,
				Subscription.class, SUBSCRIPTIONS_ENDPOINT);
	}

	@Override
	public FeatureUsageInfo getLimitsRemainingUnits(FeatureRef featureRef, UserGrouping userGrouping) {
		HttpGet httpGet = new HttpGet(url + URL_DELIMITER + formatEndpoint("usage", userGrouping, featureRef));
		JsonNode responseData;
		addAuthenticationHeaders(httpGet);
		try {
			responseData = httpClient.execute(httpGet, response -> {
				if (response.getCode() == 401) {
					throw new AuthenticationException("Authentication error. Please check your Credentials");
				}
				checkFeatureResponse(response, featureRef, userGrouping);
				final HttpEntity responseEntity = response.getEntity();
				if (responseEntity == null) {
					throw new RemoteCallException("Unexpected response from server (response empty)");
				}
				try (InputStream inputStream = responseEntity.getContent()) {
					return objectMapper.readTree(inputStream);
				}
			});
		}
		catch (IOException ioEx) {
			throw new RemoteCallException("Unexpected error while calling remote server", ioEx);
		}

		try {
			return objectMapper.treeToValue(responseData, FeatureUsageInfo.class);
		}
		catch (JacksonException jsonEx) {
			throw new RemoteCallException("Unexpected error while parsing server response", jsonEx);
		}
	}

	@Override
	public FeatureUsageInfo verifyLimits(FeatureRef featureRef, UserGrouping userGrouping, Map<String, Long> additionalUnits) {
		HttpPost httpPost = new HttpPost(url + URL_DELIMITER + formatEndpoint("limits-check", userGrouping, featureRef));

		try {
			var jsonBody = objectMapper.writeValueAsString(additionalUnits);
			httpPost.setEntity(new StringEntity(jsonBody));
			httpPost.setHeader(CONTENT_TYPE_HEADER, CONTENT_TYPE_JSON);
			addAuthenticationHeaders(httpPost);
		}
		catch (JacksonException jsonEx) {
			throw new RemoteCallException("Unexpected exception while preparing request", jsonEx);
		}

		JsonNode responseData;
		try {
			responseData = httpClient.execute(httpPost, response -> {
				if (response.getCode() == 401) {
					throw new AuthenticationException("Authentication error. Please check your Credentials");
				}
				checkFeatureResponse(response, featureRef, userGrouping);
				final HttpEntity responseEntity = response.getEntity();
				if (responseEntity == null) {
					throw new RemoteCallException("Unexpected response from server (response empty)");
				}
				try (InputStream inputStream = responseEntity.getContent()) {
					return objectMapper.readTree(inputStream);
				}
			});
		}
		catch (IOException ioEx) {
			throw new RemoteCallException("Unexpected error while calling remote server", ioEx);
		}

		try {
			return objectMapper.treeToValue(responseData, FeatureUsageInfo.class);
		}
		catch (JacksonException jsonEx) {
			throw new RemoteCallException("Unexpected error while parsing server response", jsonEx);
		}
	}

	@Override
	public void recordOrReduce(FeatureRef featureRef, UserGrouping userGrouping, Map<String, Long> additionalUnits, boolean isReduce) {
		LimitsValidationUtil.validateAdditionalUnits(additionalUnits);
		HttpPost httpPost = new HttpPost(url + URL_DELIMITER + formatEndpoint("usage", userGrouping, featureRef));

		var recordOrReduceRequest = new RecordOrReduceRequest(isReduce, additionalUnits);
		try {
			var jsonBody = objectMapper.writeValueAsString(recordOrReduceRequest);
			httpPost.setEntity(new StringEntity(jsonBody));
			httpPost.setHeader(CONTENT_TYPE_HEADER, CONTENT_TYPE_JSON);
			addAuthenticationHeaders(httpPost);
		}
		catch (JacksonException jsonEx) {
			throw new RemoteCallException("Unexpected exception while preparing request", jsonEx);
		}

		try {
			httpClient.execute(httpPost, response -> {
				if (response.getCode() == 401) {
					throw new AuthenticationException("Authentication error. Please check your Credentials");
				}
				if (response.getCode() == 422) {
					throw new LimitExceededException("Limit exceeded", featureRef, userGrouping);
				}
				checkFeatureResponse(response, featureRef, userGrouping);
				return null;
			});
		}
		catch (IOException ioEx) {
			throw new RemoteCallException("Unexpected error while calling remote server", ioEx);
		}
	}

	@Override
	public SubscriptionVerifDetail verifySubscription(FeatureRef featureRef, UserGrouping userGrouping) {
		HttpGet httpGet = new HttpGet(url + URL_DELIMITER + formatEndpoint("subscription-check", userGrouping, featureRef));
		addAuthenticationHeaders(httpGet);
		JsonNode responseData;
		try {
			responseData = httpClient.execute(httpGet, response -> {
				if (response.getCode() == 401) {
					throw new AuthenticationException("Authentication error. Please check your Credentials");
				}
				checkFeatureResponse(response, featureRef, userGrouping);
				final HttpEntity responseEntity = response.getEntity();
				if (responseEntity == null) {
					throw new RemoteCallException("Unexpected response from server (response empty)");
				}
				try (InputStream inputStream = responseEntity.getContent()) {
					return objectMapper.readTree(inputStream);
				}
			});
		}
		catch (IOException ioEx) {
			throw new RemoteCallException("Unexpected error while calling remote server", ioEx);
		}

		try {
			return objectMapper.treeToValue(responseData, SubscriptionVerifDetail.class);
		}
		catch (JacksonException jsonEx) {
			throw new RemoteCallException("Unexpected error while parsing server response", jsonEx);
		}
	}

	@Override
	public void createSubscription(Subscription subscription) {
		HttpPost httpPost = new HttpPost(url + URL_DELIMITER + SUBSCRIPTIONS_ENDPOINT);
		try {
			var jsonBody = objectMapper.writeValueAsString(subscription);
			httpPost.setEntity(new StringEntity(jsonBody));
			httpPost.setHeader(CONTENT_TYPE_HEADER, CONTENT_TYPE_JSON);
			addAuthenticationHeaders(httpPost);
		}
		catch (JacksonException jsonEx) {
			throw new RemoteCallException("Unexpected exception while preparing request", jsonEx);
		}

		try {
			httpClient.execute(httpPost, response -> {
				if (response.getCode() == 401) {
					throw new AuthenticationException("Authentication error. Please check your Credentials");
				}
				if (response.getCode() == 409) {
					throw new RepositoryException("Subscription already exists");
				}
				if (response.getCode() >= 400) {
					throw new RemoteCallException("Error encountered while creating subscription : " + getErrorDetail(response).orElse(response.getReasonPhrase()));
				}
				return null;
			});
		}
		catch (IOException ioEx) {
			throw new RemoteCallException("Unexpected error while calling remote server", ioEx);
		}
	}

	@Override
	public Optional<Subscription> findSubscription(String subscriptionId) {
		HttpGet httpGet = new HttpGet(url + URL_DELIMITER + SUBSCRIPTIONS_ENDPOINT + URL_DELIMITER + subscriptionId);
		addAuthenticationHeaders(httpGet);
		JsonNode responseData;
		try {
			responseData = httpClient.execute(httpGet, response -> {
				if (response.getCode() == 401) {
					throw new AuthenticationException("Authentication error. Please check your Credentials");
				}
				if (response.getCode() == 404) {
					return null;
				}
				if (response.getCode() >= 400) {
					throw new RemoteCallException("Error encountered while finding subscription" + getErrorDetail(response).map(detail -> " : " + detail).orElse(""));
				}
				final HttpEntity responseEntity = response.getEntity();
				if (responseEntity == null) {
					throw new RemoteCallException("Unexpected response from server (response empty)");
				}
				try (InputStream inputStream = responseEntity.getContent()) {
					return objectMapper.readTree(inputStream);
				}
			});
		}
		catch (IOException ioEx) {
			throw new RemoteCallException("Unexpected error while calling remote server", ioEx);
		}

		if (responseData == null) {
			return Optional.empty();
		}

		try {
			return Optional.of(objectMapper.treeToValue(responseData, Subscription.class));
		}
		catch (JacksonException jsonEx) {
			throw new RemoteCallException("Unexpected error while parsing server response", jsonEx);
		}
	}

	@Override
	public void updateSubscriptionStatus(String subscriptionId, SubscriptionStatus newStatus) {
		HttpPatch httpPatch = new HttpPatch(url + URL_DELIMITER + SUBSCRIPTIONS_ENDPOINT + URL_DELIMITER + subscriptionId + URL_DELIMITER + "status");
		try {
			var jsonBody = objectMapper.writeValueAsString(Map.of("status", newStatus));
			httpPatch.setEntity(new StringEntity(jsonBody));
			httpPatch.setHeader(CONTENT_TYPE_HEADER, CONTENT_TYPE_JSON);
			addAuthenticationHeaders(httpPatch);
		}
		catch (JacksonException jsonEx) {
			throw new RemoteCallException("Unexpected exception while preparing request", jsonEx);
		}

		try {
			httpClient.execute(httpPatch, response -> {
				if (response.getCode() == 401) {
					throw new AuthenticationException("Authentication error. Please check your Credentials");
				}
				if (response.getCode() == 404) {
					throw new RepositoryException("Subscription not found with id " + subscriptionId);
				}
				if (response.getCode() >= 400) {
					throw new RemoteCallException("Error encountered while updating subscription status" + getErrorDetail(response).map(detail -> " : " + detail).orElse(""));
				}
				return null;
			});
		}
		catch (IOException ioEx) {
			throw new RemoteCallException("Unexpected error while calling remote server", ioEx);
		}
	}

	@Override
	public void uploadProduct(InputStream inputStream) {
		HttpPost httpPost = new HttpPost(url + URL_DELIMITER + "products");
		httpPost.setEntity(new InputStreamEntity(inputStream, ContentType.APPLICATION_JSON));
		addAuthenticationHeaders(httpPost);
		try {
			httpClient.execute(httpPost, response -> {
				if (response.getCode() == 401) {
					throw new AuthenticationException("Authentication error. Please check your Credentials");
				}
				if (response.getCode() == 409) {
					throw new RepositoryException("Product already exists");
				}
				if (response.getCode() >= 400) {
					throw new RemoteCallException("Error encountered while uploading product" + getErrorDetail(response).map(detail -> " : " + detail).orElse(""));
				}
				return null;
			});
		}
		catch (IOException ioEx) {
			throw new RemoteCallException("Unexpected error while calling remote server", ioEx);
		}
	}

	@Override
	public void removeProduct(String productId) {
		HttpDelete httpDelete = new HttpDelete(url + URL_DELIMITER + "products" + URL_DELIMITER + productId);
		try {
			addAuthenticationHeaders(httpDelete);
			httpClient.execute(httpDelete, response -> {
				if (response.getCode() == 401) {
					throw new AuthenticationException("Authentication error. Please check your Credentials");
				}
				if (response.getCode() == 404) {
					throw new RepositoryException("Product not found with id " + productId);
				}
				else if (response.getCode() >= 400) {
					throw new RemoteCallException("Error encountered while removing product" + getErrorDetail(response).map(detail -> " : " + detail).orElse(""));
				}
				return null;
			});
		}
		catch (IOException ioEx) {
			throw new RemoteCallException("Unexpected error while calling remote server", ioEx);
		}
	}

	private void checkFeatureResponse(ClassicHttpResponse response, FeatureRef featureRef, UserGrouping userGrouping) {
		int status = response.getCode();
		if (status < 300) {
			return;
		}
		Optional<String> errorDetail = getErrorDetail(response);
		if (status == 403) {
			throw new FeatureNotAllowedException(errorDetail.orElse("Feature not allowed"), featureRef, userGrouping);
		}
		if (status >= 400 && status < 500) {
			throw new FeatureNotFoundException(errorDetail.orElseGet(() -> "Invalid productId or FeatureId : " + response.getReasonPhrase()));
		}
		throw new RemoteCallException(errorDetail.orElseGet(response::getReasonPhrase));
	}

	// Reads the "detail" field of the problem details (RFC 9457) returned by the server, if any
	private Optional<String> getErrorDetail(ClassicHttpResponse response) {
		if (response.getEntity() == null) {
			return Optional.empty();
		}
		try (InputStream inputStream = response.getEntity().getContent()) {
			JsonNode detail = objectMapper.readTree(inputStream).path("detail");
			return detail.isString() ? Optional.of(detail.stringValue()) : Optional.empty();
		}
		catch (IOException | JacksonException ex) {
			// Not a problem details response
			return Optional.empty();
		}
	}

	private String formatEndpoint(String resource, UserGrouping userGrouping, FeatureRef featureRef) {
		String rootEndpoint = userGroupingTypes.get(userGrouping.getClass());
		return String.join(URL_DELIMITER, rootEndpoint, userGrouping.getId(), resource, featureRef.productId(), featureRef.featureId());
	}

	private void addAuthenticationHeaders(HttpUriRequestBase httpUriRequestBase) {
		authProvider.getAuthenticationHeaders().entrySet()
				.forEach(entry -> httpUriRequestBase.setHeader(entry.getKey(), entry.getValue()));
	}

}
