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

package io.terpomo.pmitz.usagesharing;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Posts usage reports to the receiver and tells whether a report was delivered, was
 * refused for good, or should be tried again later.
 *
 * @author Terpomo Software
 */
final class HttpReportSender {

	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

	private static final int REQUEST_TIMEOUT = 408;

	private static final int TOO_MANY_REQUESTS = 429;

	private final URI endpoint;

	private final String userAgent;

	private HttpClient httpClient;

	private String lastFailure;

	HttpReportSender(URI endpoint, String version) {
		this.endpoint = endpoint;
		this.userAgent = "pmitz-usage-sharing/" + version;
	}

	URI endpoint() {
		return endpoint;
	}

	/**
	 * Describes why the last report was not delivered.
	 * @return a short reason, for log messages
	 */
	String lastFailure() {
		return lastFailure;
	}

	Delivery send(String reportJson, Duration timeout) {
		try {
			HttpRequest request = HttpRequest.newBuilder(endpoint)
					.timeout(timeout)
					.header("Content-Type", "application/json")
					.header("User-Agent", userAgent)
					.POST(HttpRequest.BodyPublishers.ofString(reportJson, StandardCharsets.UTF_8))
					.build();
			int status = client().send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
			if (status >= 200 && status < 300) {
				return Delivery.DELIVERED;
			}
			lastFailure = "HTTP status " + status;
			boolean refused = status >= 400 && status < 500 && status != REQUEST_TIMEOUT
					&& status != TOO_MANY_REQUESTS;
			return refused ? Delivery.REFUSED : Delivery.RETRY_LATER;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			lastFailure = "interrupted";
			return Delivery.RETRY_LATER;
		}
		catch (IOException | RuntimeException ex) {
			lastFailure = ex.toString();
			return Delivery.RETRY_LATER;
		}
	}

	private HttpClient client() {
		if (httpClient == null) {
			httpClient = HttpClient.newBuilder()
					.version(HttpClient.Version.HTTP_1_1)
					.connectTimeout(CONNECT_TIMEOUT)
					.build();
		}
		return httpClient;
	}

	enum Delivery {

		DELIVERED,

		REFUSED,

		RETRY_LATER

	}

}
