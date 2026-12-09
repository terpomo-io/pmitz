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


package io.terpomo.pmitz.remote.server.config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import io.terpomo.pmitz.usagesharing.UsageSharing;

import static org.assertj.core.api.Assertions.assertThat;

class UsageSharingAutoConfigurationTests {

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(UsageSharingAutoConfiguration.class));

	@Test
	void usageSharingShouldBeOffByDefault() {
		contextRunner.run(context -> {
			UsageSharingProperties properties = context.getBean(UsageSharingProperties.class);
			assertThat(properties.enabled()).isFalse();
			assertThat(properties.endpoint()).isEqualTo("https://pmitz-usage.web.app/usage/v1/reports");
			assertThat(properties.interval()).isEqualTo(Duration.ofHours(1));
			assertThat(properties.exportFile()).isNull();
			assertThat(properties.installationId()).isNull();
			assertThat(properties.installationIdFile()).isNull();
			assertThat(properties.link()).isNull();
			assertThat(properties.workspace()).isNull();
			assertThat(properties.account()).isNull();
			assertThat(context.getBean(UsageSharing.class).isEnabled()).isFalse();
		});
	}

	@Test
	void everySettingShouldBindFromItsEnvironmentVariable() {
		Map<String, Object> environmentVariables = Map.of(
				"PMITZ_USAGE_SHARING_ENABLED", "false",
				"PMITZ_USAGE_SHARING_ENDPOINT", "http://127.0.0.1:9/reports",
				"PMITZ_USAGE_SHARING_INTERVAL", "6h",
				"PMITZ_USAGE_SHARING_EXPORT_FILE", "/data/pmitz-usage.jsonl",
				"PMITZ_USAGE_SHARING_INSTALLATION_ID", "7a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d",
				"PMITZ_USAGE_SHARING_INSTALLATION_ID_FILE", "/data/pmitz-installation-id",
				"PMITZ_USAGE_SHARING_LINK", "abc123def456",
				"PMITZ_USAGE_SHARING_WORKSPACE", "checkout team",
				"PMITZ_USAGE_SHARING_ACCOUNT", "octocat");

		contextRunner.withInitializer(context -> context.getEnvironment().getPropertySources()
				.addFirst(new SystemEnvironmentPropertySource("systemEnvironment", environmentVariables)))
				.run(context -> {
					UsageSharingProperties properties = context.getBean(UsageSharingProperties.class);
					assertThat(properties.enabled()).isFalse();
					assertThat(properties.endpoint()).isEqualTo("http://127.0.0.1:9/reports");
					assertThat(properties.interval()).isEqualTo(Duration.ofHours(6));
					assertThat(properties.exportFile()).isEqualTo("/data/pmitz-usage.jsonl");
					assertThat(properties.installationId()).isEqualTo("7a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d");
					assertThat(properties.installationIdFile()).isEqualTo("/data/pmitz-installation-id");
					assertThat(properties.link()).isEqualTo("abc123def456");
					assertThat(properties.workspace()).isEqualTo("checkout team");
					assertThat(properties.account()).isEqualTo("octocat");
				});
	}

	@Test
	void enabledServerShouldReportAsRemoteServerWithInstallationIdKeptInTheDatabase(@TempDir Path directory) {
		Path exportFile = directory.resolve("reports.jsonl");
		JdbcDataSource dataSource = new JdbcDataSource();
		dataSource.setURL("jdbc:h2:mem:usage-sharing-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");

		contextRunner.withBean(DataSource.class, () -> dataSource)
				.withInitializer(context -> context.getEnvironment().getPropertySources()
						.addFirst(new SystemEnvironmentPropertySource("systemEnvironment",
								Map.of("PMITZ_USAGE_SHARING_ENABLED", "true"))))
				.withPropertyValues("pmitz.usage-sharing.endpoint=none",
						"pmitz.usage-sharing.export-file=" + exportFile)
				.run(context -> {
					UsageSharing usageSharing = context.getBean(UsageSharing.class);
					assertThat(usageSharing.isEnabled()).isTrue();
					String installationId = usageSharing.installationId().orElseThrow();
					usageSharing.reportNow();

					List<String> lines = Files.readAllLines(exportFile);
					assertThat(lines).hasSize(1);
					assertThat(lines.get(0)).contains("\"installationId\":\"" + installationId + "\"")
							.contains("\"product\":{\"name\":\"pmitz-remoteserver\"")
							.contains("\"deployment\":\"server\"");
				});
		assertThat(readLines(exportFile)).as("closing the context writes a final report").hasSize(2);
	}

	private static List<String> readLines(Path file) {
		try {
			return Files.readAllLines(file);
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

}
