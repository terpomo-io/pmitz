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
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class InstallationIdTests {

	private static final String SCHEMA = "dbo";

	private static final int REPLICAS = 12;

	private JdbcDataSource dataSource;

	@TempDir
	Path exportDirectory;

	@BeforeEach
	void setUp() throws SQLException {
		dataSource = new JdbcDataSource();
		dataSource.setURL("jdbc:h2:mem:installation-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("CREATE SCHEMA IF NOT EXISTS " + SCHEMA);
		}
	}

	@Test
	void databaseShouldGiveTwoReplicasTheSameInstallationId() throws Exception {
		String firstReplica = new JdbcInstallationIdStore(dataSource, SCHEMA, null).load();
		String secondReplica = new JdbcInstallationIdStore(dataSource, SCHEMA, null).load();

		assertThat(UUID.fromString(firstReplica)).isNotNull();
		assertThat(secondReplica).isEqualTo(firstReplica);
		assertThat(storedRows()).containsExactly(firstReplica);
	}

	@Test
	void databaseShouldKeepTheInstallationIdAcrossRestarts() throws Exception {
		UsageSharing beforeRestart = usageSharingWithDatabase();
		String installationId = beforeRestart.installationId().orElseThrow();
		beforeRestart.close();

		UsageSharing afterRestart = usageSharingWithDatabase();
		assertThat(afterRestart.installationId()).contains(installationId);
		afterRestart.close();
	}

	@Test
	void databaseShouldGiveReplicasStartingTogetherTheSameInstallationId() throws Exception {
		Set<String> installationIds = loadConcurrently(() -> new JdbcInstallationIdStore(dataSource, SCHEMA, null));

		assertThat(installationIds).hasSize(1);
		assertThat(storedRows()).containsExactlyElementsOf(installationIds);
	}

	@Test
	void databaseShouldUseAnExistingTable() throws Exception {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE IF NOT EXISTS dbo.usage_sharing_installation ("
					+ "id INT NOT NULL PRIMARY KEY, installation_id VARCHAR(36) NOT NULL)");
		}

		String installationId = new JdbcInstallationIdStore(dataSource, SCHEMA, null).load();

		assertThat(storedRows()).containsExactly(installationId);
	}

	@Test
	void databaseShouldFailWhenTheTableCannotBeCreated() {
		JdbcInstallationIdStore store = new JdbcInstallationIdStore(dataSource, "missing_schema", null);

		assertThatExceptionOfType(SQLException.class).isThrownBy(store::load);
	}

	@Test
	void databaseStoreShouldRejectUnsafeTableNames() {
		assertThatExceptionOfType(IllegalArgumentException.class)
				.isThrownBy(() -> new JdbcInstallationIdStore(dataSource, SCHEMA, "t; DROP TABLE x"));
	}

	@Test
	void fileShouldKeepTheInstallationIdAcrossRestartsAndReplicas(@TempDir Path directory) throws Exception {
		Path file = directory.resolve("nested").resolve("installation-id");

		String firstStart = new FileInstallationIdStore(file).load();
		String secondStart = new FileInstallationIdStore(file).load();

		assertThat(UUID.fromString(firstStart)).isNotNull();
		assertThat(secondStart).isEqualTo(firstStart);
		assertThat(Files.readString(file).trim()).isEqualTo(firstStart);
	}

	@Test
	void fileShouldGiveReplicasStartingTogetherTheSameInstallationId(@TempDir Path directory) throws Exception {
		Path file = directory.resolve("installation-id");

		Set<String> installationIds = loadConcurrently(() -> new FileInstallationIdStore(file));

		assertThat(installationIds).hasSize(1);
		assertThat(Files.readString(file).trim()).isEqualTo(installationIds.iterator().next());
	}

	@Test
	void fileWithoutUuidShouldFail(@TempDir Path directory) throws Exception {
		Path file = directory.resolve("installation-id");
		Files.writeString(file, "my-host.example.com");

		assertThatExceptionOfType(IOException.class).isThrownBy(() -> new FileInstallationIdStore(file).load());
	}

	@Test
	void explicitInstallationIdShouldTakePrecedenceOverFileAndDatabase(@TempDir Path directory) throws Exception {
		String explicitId = "0b0e6a54-6d0c-4b6c-9d3b-1f3d5a7c9e11";
		Path file = directory.resolve("installation-id");
		UsageSharing usageSharing = UsageSharing.builder().enabled(true).shutdownHook(false)
				.endpoint(UsageSharing.NO_ENDPOINT).exportFile(directory.resolve("reports.jsonl"))
				.installationId(explicitId).installationIdFile(file).dataSource(dataSource, SCHEMA).build();

		assertThat(usageSharing.installationId()).contains(explicitId);
		assertThat(file).doesNotExist();
		usageSharing.close();
	}

	@Test
	void fileShouldTakePrecedenceOverDatabase(@TempDir Path directory) throws Exception {
		Path file = directory.resolve("installation-id");
		UsageSharing usageSharing = UsageSharing.builder().enabled(true).shutdownHook(false)
				.endpoint(UsageSharing.NO_ENDPOINT).exportFile(directory.resolve("reports.jsonl"))
				.installationIdFile(file).dataSource(dataSource, SCHEMA).build();

		String installationId = usageSharing.installationId().orElseThrow();

		assertThat(Files.readString(file).trim()).isEqualTo(installationId);
		usageSharing.close();
	}

	@Test
	void usageSharingWithoutAnyInstallationIdSourceShouldStayOff(@TempDir Path directory) {
		UsageSharing usageSharing = UsageSharing.builder().enabled(true).shutdownHook(false)
				.endpoint(UsageSharing.NO_ENDPOINT).exportFile(directory.resolve("reports.jsonl")).build();

		assertThat(usageSharing.isEnabled()).isFalse();
		assertThat(usageSharing.installationId()).isEmpty();
	}

	@Test
	void installationIdThatIsNotUuidShouldKeepUsageSharingOff(@TempDir Path directory) {
		UsageSharing usageSharing = UsageSharing.builder().enabled(true).shutdownHook(false)
				.endpoint(UsageSharing.NO_ENDPOINT).exportFile(directory.resolve("reports.jsonl"))
				.installationId("my-host.example.com").build();

		assertThat(usageSharing.isEnabled()).isFalse();
	}

	private UsageSharing usageSharingWithDatabase() {
		return UsageSharing.builder().enabled(true).shutdownHook(false).endpoint(UsageSharing.NO_ENDPOINT)
				.exportFile(exportDirectory.resolve("reports.jsonl")).dataSource(dataSource, SCHEMA).build();
	}

	private Set<String> loadConcurrently(Callable<InstallationIdSource> replica) throws Exception {
		CyclicBarrier startTogether = new CyclicBarrier(REPLICAS);
		ExecutorService executor = Executors.newFixedThreadPool(REPLICAS);
		try {
			List<Future<String>> results = new ArrayList<>();
			for (int i = 0; i < REPLICAS; i++) {
				results.add(executor.submit(() -> {
					InstallationIdSource source = replica.call();
					startTogether.await(10, TimeUnit.SECONDS);
					return source.load();
				}));
			}
			Set<String> installationIds = new HashSet<>();
			for (Future<String> result : results) {
				installationIds.add(result.get(30, TimeUnit.SECONDS));
			}
			return installationIds;
		}
		finally {
			executor.shutdownNow();
		}
	}

	private List<String> storedRows() throws SQLException {
		List<String> rows = new ArrayList<>();
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet resultSet = statement.executeQuery(
						"SELECT installation_id FROM dbo.usage_sharing_installation")) {
			while (resultSet.next()) {
				rows.add(resultSet.getString(1));
			}
		}
		return rows;
	}

}
