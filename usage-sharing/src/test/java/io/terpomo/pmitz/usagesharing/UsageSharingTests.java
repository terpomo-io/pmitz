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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class UsageSharingTests {

	private static final String INSTALLATION_ID = "5d7c1c1e-0f5b-4f0e-9b1a-3c2d4e5f6a7b";

	private final ObjectMapper objectMapper = new ObjectMapper();

	private LocalReceiver receiver;

	private UsageSharing usageSharing;

	@TempDir
	Path directory;

	@BeforeEach
	void startReceiver() throws IOException {
		receiver = new LocalReceiver();
	}

	@AfterEach
	void stop() {
		receiver.answerAlways(200);
		if (usageSharing != null) {
			usageSharing.close();
		}
		receiver.close();
	}

	@Test
	void nothingShouldBeSentCountedOrWrittenWhenDisabled() throws Exception {
		Path exportFile = directory.resolve("reports.jsonl");
		Path installationIdFile = directory.resolve("installation-id");
		usageSharing = UsageSharing.builder().endpoint(receiver.url()).exportFile(exportFile)
				.installationIdFile(installationIdFile).initialDelay(Duration.ZERO).shutdownHook(false).build()
				.start();

		usageSharing.counters().increment(UsageCounter.USAGE_RECORDED_OK);
		usageSharing.reportNow();
		Thread.sleep(300);
		usageSharing.close();

		assertThat(usageSharing.isEnabled()).isFalse();
		assertThat(usageSharing.installationId()).isEmpty();
		assertThat(usageSharing.counters().snapshotAndReset()).isEmpty();
		assertThat(receiver.bodies()).isEmpty();
		assertThat(exportFile).doesNotExist();
		assertThat(installationIdFile).doesNotExist();
	}

	@Test
	void usageSharingShouldBeDisabledByDefault() {
		assertThat(UsageSharing.builder().build().isEnabled()).isFalse();
		assertThat(UsageSharing.disabled().isEnabled()).isFalse();
	}

	@Test
	void reportShouldFollowTheWireFormat() {
		usageSharing = enabled().link("abc123def456").workspace("checkout team").account("octocat")
				.state(UsageState.PRODUCTS, () -> 3).state(UsageState.SUBSCRIPTIONS, () -> 120).build();
		usageSharing.counters().increment(UsageCounter.ENTITLEMENT_CHECK_ALLOWED);
		usageSharing.counters().increment(UsageCounter.ENTITLEMENT_CHECK_ALLOWED);
		usageSharing.counters().increment(UsageCounter.USAGE_RECORDED_LIMIT_EXCEEDED);
		Instant before = Instant.now().minusSeconds(1);

		usageSharing.reportNow();

		assertThat(receiver.bodies()).hasSize(1);
		assertThat(receiver.contentTypes()).containsExactly("application/json");
		assertThat(receiver.userAgents().get(0)).matches("pmitz-usage-sharing/\\d+\\.\\d+\\.\\d+.*");
		JsonNode report = objectMapper.readTree(receiver.bodies().get(0));
		assertThat(report.get("schema").asInt()).isEqualTo(1);
		assertThat(report.get("installationId").asString()).isEqualTo(INSTALLATION_ID);
		assertThat(report.get("replicaId").asString()).matches("[0-9a-f-]{36}").isNotEqualTo(INSTALLATION_ID);
		assertThat(report.get("sequence").asLong()).isEqualTo(1);
		Instant windowStart = Instant.parse(report.get("windowStart").asString());
		Instant windowEnd = Instant.parse(report.get("windowEnd").asString());
		assertThat(windowStart).isBetween(before.minusSeconds(60), windowEnd);
		assertThat(windowEnd).isBetween(before, Instant.now());
		assertThat(report.get("product").get("name").asString()).isEqualTo("pmitz-embedded");
		assertThat(report.get("product").get("version").asString()).matches("\\d+\\.\\d+\\.\\d+.*");
		assertThat(report.get("deployment").asString()).isEqualTo("embedded");
		assertThat(report.get("runtime").get("java").asString())
				.isEqualTo(String.valueOf(Runtime.version().feature()));
		assertThat(report.get("runtime").get("os").asString()).isEqualTo(System.getProperty("os.name"));
		assertThat(report.get("link").asString()).isEqualTo("abc123def456");
		assertThat(report.get("workspace").asString()).isEqualTo("checkout team");
		assertThat(report.get("account").asString()).isEqualTo("octocat");
		assertThat(report.get("state").propertyNames()).containsExactly("products", "subscriptions");
		assertThat(report.get("state").get("products").asLong()).isEqualTo(3);
		assertThat(report.get("state").get("subscriptions").asLong()).isEqualTo(120);
		assertThat(report.get("counts").propertyNames())
				.containsExactly("entitlement_check.allowed", "usage_recorded.limit_exceeded");
		assertThat(report.get("counts").get("entitlement_check.allowed").asLong()).isEqualTo(2);
		assertThat(report.get("counts").get("usage_recorded.limit_exceeded").asLong()).isEqualTo(1);
		assertThat(report.propertyNames()).containsExactly("schema", "installationId", "replicaId", "sequence",
				"windowStart", "windowEnd", "product", "deployment", "runtime", "link", "workspace", "account",
				"state", "counts");
	}

	@Test
	void optionalLabelsShouldBeNullAndUnreadableStateOmitted() {
		usageSharing = enabled().workspace("  ").state(UsageState.PLANS, () -> {
			throw new IllegalStateException("not available");
		}).build();

		usageSharing.reportNow();

		JsonNode report = objectMapper.readTree(receiver.bodies().get(0));
		assertThat(report.get("link").isNull()).isTrue();
		assertThat(report.get("workspace").isNull()).isTrue();
		assertThat(report.get("account").isNull()).isTrue();
		assertThat(report.get("state").isEmpty()).isTrue();
		assertThat(report.get("counts").isEmpty()).isTrue();
	}

	@Test
	void labelsShouldBeEscapedSoThatTheReportStaysValidJsonOnOneLine() {
		String workspace = "team \"A\" \\ line1\nline2\ttab \u0001 \u2028 caf\u00e9";
		usageSharing = enabled().workspace(workspace).build();

		usageSharing.reportNow();

		String body = receiver.bodies().get(0);
		assertThat(body).doesNotContain("\n").doesNotContain("\u2028");
		assertThat(objectMapper.readTree(body).get("workspace").asString()).isEqualTo(workspace);
	}

	@Test
	void failedPostShouldBeRetriedWithSameReplicaAndSequenceWithoutLosingOrDoublingCounts() {
		usageSharing = enabled().build();
		receiver.answerOnce(503);
		increment(UsageCounter.USAGE_RECORDED_OK, 3);

		usageSharing.reportNow();
		increment(UsageCounter.USAGE_RECORDED_OK, 2);
		usageSharing.reportNow();
		usageSharing.reportNow();

		List<String> bodies = receiver.bodies();
		assertThat(bodies).hasSize(4);
		assertThat(bodies.get(1)).as("the retry is the very same report").isEqualTo(bodies.get(0));
		JsonNode failed = objectMapper.readTree(bodies.get(0));
		JsonNode retried = objectMapper.readTree(bodies.get(1));
		JsonNode second = objectMapper.readTree(bodies.get(2));
		JsonNode third = objectMapper.readTree(bodies.get(3));
		assertThat(retried.get("replicaId")).isEqualTo(failed.get("replicaId"));
		assertThat(retried.get("sequence").asLong()).isEqualTo(1);
		assertThat(retried.get("counts").get("usage_recorded.ok").asLong()).isEqualTo(3);
		assertThat(second.get("replicaId")).isEqualTo(failed.get("replicaId"));
		assertThat(second.get("sequence").asLong()).isEqualTo(2);
		assertThat(second.get("counts").get("usage_recorded.ok").asLong()).isEqualTo(2);
		assertThat(second.get("windowStart")).isEqualTo(failed.get("windowEnd"));
		assertThat(third.get("sequence").asLong()).isEqualTo(3);
		assertThat(third.get("counts").isEmpty()).isTrue();
	}

	@Test
	void unreachableReceiverShouldKeepTheReportForLater() throws Exception {
		LocalReceiver stopped = new LocalReceiver();
		String url = stopped.url();
		stopped.close();
		Path exportFile = directory.resolve("reports.jsonl");
		usageSharing = enabled().endpoint(url).exportFile(exportFile).build();
		increment(UsageCounter.LIMIT_CHECK_WITHIN, 4);

		usageSharing.reportNow();
		usageSharing.reportNow();

		assertThat(usageSharing.counters().snapshotAndReset()).isEmpty();
		List<String> lines = Files.readAllLines(exportFile);
		assertThat(lines).hasSize(2);
		assertThat(objectMapper.readTree(lines.get(0)).get("counts").get("limit_check.within").asLong()).isEqualTo(4);
	}

	@Test
	void refusedReportShouldBeDroppedAndNotSentAgain() {
		usageSharing = enabled().build();
		receiver.answerOnce(400);

		usageSharing.reportNow();
		usageSharing.reportNow();

		assertThat(receiver.bodies()).hasSize(2);
		assertThat(objectMapper.readTree(receiver.bodies().get(0)).get("sequence").asLong()).isEqualTo(1);
		assertThat(objectMapper.readTree(receiver.bodies().get(1)).get("sequence").asLong()).isEqualTo(2);
	}

	@Test
	void requestTimeoutAndTooManyRequestsShouldBeRetried() {
		usageSharing = enabled().build();
		receiver.answerOnce(429);
		receiver.answerOnce(408);

		usageSharing.reportNow();
		usageSharing.reportNow();
		usageSharing.reportNow();

		assertThat(receiver.bodies().stream().map(body -> objectMapper.readTree(body).get("sequence").asLong()))
				.containsExactly(1L, 1L, 1L, 2L, 3L);
	}

	@Test
	void unsentReportsShouldBeBoundedAndTheOldestDropped() {
		usageSharing = enabled().build();
		receiver.answerAlways(500);
		int failedReports = UsageReporter.MAX_UNSENT_REPORTS + 2;
		for (int i = 0; i < failedReports; i++) {
			usageSharing.reportNow();
		}
		assertThat(receiver.bodies()).hasSize(failedReports);
		receiver.bodies().clear();
		receiver.answerAlways(200);

		usageSharing.reportNow();

		List<Long> delivered = receiver.bodies().stream()
				.map(body -> objectMapper.readTree(body).get("sequence").asLong()).toList();
		assertThat(delivered).hasSize(UsageReporter.MAX_UNSENT_REPORTS);
		assertThat(delivered.get(0)).isEqualTo(4L);
		assertThat(delivered.get(delivered.size() - 1)).isEqualTo(failedReports + 1L);
	}

	@Test
	void exportFileShouldGetOneValidJsonLinePerReportWithoutNetwork() throws Exception {
		Path exportFile = directory.resolve("exports").resolve("reports.jsonl");
		usageSharing = enabled().endpoint(UsageSharing.NO_ENDPOINT).exportFile(exportFile).build();
		increment(UsageCounter.PRODUCT_CREATED_OK, 1);

		usageSharing.reportNow();
		increment(UsageCounter.SUBSCRIPTION_CREATED_OK, 2);
		usageSharing.reportNow();

		assertThat(receiver.bodies()).isEmpty();
		List<String> lines = Files.readAllLines(exportFile);
		assertThat(lines).hasSize(2);
		JsonNode first = objectMapper.readTree(lines.get(0));
		JsonNode second = objectMapper.readTree(lines.get(1));
		assertThat(first.get("sequence").asLong()).isEqualTo(1);
		assertThat(first.get("counts").get("product_created.ok").asLong()).isEqualTo(1);
		assertThat(second.get("sequence").asLong()).isEqualTo(2);
		assertThat(second.get("counts").get("subscription_created.ok").asLong()).isEqualTo(2);
		assertThat(second.get("installationId").asString()).isEqualTo(INSTALLATION_ID);
	}

	@Test
	void exportFileShouldHoldTheSameJsonAsThePostBodyAndNoDuplicateOnRetry() throws Exception {
		Path exportFile = directory.resolve("reports.jsonl");
		usageSharing = enabled().exportFile(exportFile).build();
		receiver.answerOnce(503);

		usageSharing.reportNow();
		usageSharing.reportNow();

		assertThat(receiver.bodies()).hasSize(3);
		assertThat(Files.readAllLines(exportFile)).containsExactly(receiver.bodies().get(1), receiver.bodies().get(2));
	}

	@Test
	void scheduleShouldSendTheFirstReportAfterTheInitialDelayAndCloseShouldFlush() throws Exception {
		usageSharing = enabled().initialDelay(Duration.ofMillis(100)).build();
		increment(UsageCounter.USAGE_REDUCED_OK, 1);
		usageSharing.start();

		assertThat(receiver.awaitBodies(1, 10_000)).isTrue();
		increment(UsageCounter.USAGE_REDUCED_OK, 5);
		usageSharing.close();
		usageSharing.close();
		usageSharing.reportNow();

		assertThat(receiver.bodies()).hasSize(2);
		JsonNode last = objectMapper.readTree(receiver.bodies().get(1));
		assertThat(last.get("sequence").asLong()).isEqualTo(2);
		assertThat(last.get("counts").get("usage_reduced.ok").asLong()).isEqualTo(5);
	}

	@Test
	void unusableEndpointShouldNotThrowAndFallBackToTheExportFile() throws Exception {
		Path exportFile = directory.resolve("reports.jsonl");
		usageSharing = enabled().endpoint("not a url").exportFile(exportFile).build();

		usageSharing.reportNow();

		assertThat(usageSharing.isEnabled()).isTrue();
		assertThat(Files.readAllLines(exportFile)).hasSize(1);
	}

	@Test
	void enabledWithoutEndpointAndExportFileShouldStayOff() {
		usageSharing = enabled().endpoint(UsageSharing.NO_ENDPOINT).build();

		assertThat(usageSharing.isEnabled()).isFalse();
	}

	private UsageSharing.Builder enabled() {
		return UsageSharing.builder().enabled(true).endpoint(receiver.url()).installationId(INSTALLATION_ID)
				.initialDelay(Duration.ofHours(1)).shutdownHook(false);
	}

	private void increment(UsageCounter counter, int times) {
		for (int i = 0; i < times; i++) {
			usageSharing.counters().increment(counter);
		}
	}

}
