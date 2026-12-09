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

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import javax.sql.DataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import io.terpomo.pmitz.all.usagesharing.UsageCounting;
import io.terpomo.pmitz.usagesharing.UsageSharing;
import io.terpomo.pmitz.usagesharing.UsageState;

/**
 * Sets up usage sharing for the remote server. It is off unless
 * {@code pmitz.usage-sharing.enabled} is {@code true}; when it is off nothing is
 * counted, stored or sent, and the server beans are not wrapped.
 *
 * @author Terpomo Software
 */
@AutoConfiguration
@EnableConfigurationProperties({UsageSharingProperties.class, RelationalDBConfigProperties.class})
public class UsageSharingAutoConfiguration {

	static final String PRODUCT_NAME = "pmitz-remoteserver";

	static final String DEPLOYMENT_VARIABLE = "PMITZ_DEPLOYMENT";

	private static final String HOW_TO_TURN_OFF = "To turn it off, set pmitz.usage-sharing.enabled=false "
			+ "(environment variable PMITZ_USAGE_SHARING_ENABLED=false).";

	private static final String HOW_TO_TURN_ON = "To share anonymous usage counts with the Pmitz maintainers, set "
			+ "pmitz.usage-sharing.enabled=true (environment variable PMITZ_USAGE_SHARING_ENABLED=true).";

	@Bean(initMethod = "start", destroyMethod = "close")
	@ConditionalOnMissingBean
	UsageSharing usageSharing(UsageSharingProperties properties, RelationalDBConfigProperties dbConfig,
			ObjectProvider<DataSource> dataSourceProvider, Environment environment) {
		boolean docker = "docker".equalsIgnoreCase(environment.getProperty(DEPLOYMENT_VARIABLE));
		UsageSharing.Builder builder = UsageSharing.builder()
				.enabled(properties.enabled())
				.endpoint(properties.endpoint())
				.interval(properties.interval())
				.exportFile(toPath(properties.exportFile()))
				.installationId(properties.installationId())
				.installationIdFile(toPath(properties.installationIdFile()))
				.link(properties.link())
				.workspace(properties.workspace())
				.account(properties.account())
				.product(PRODUCT_NAME, docker ? "docker" : "server")
				.shutdownHook(false)
				.toggleHints(HOW_TO_TURN_OFF, HOW_TO_TURN_ON);
		DataSource dataSource = dataSourceProvider.getIfAvailable();
		if (properties.enabled() && dataSource != null) {
			builder.dataSource(dataSource, dbConfig.schemaName());
			if (dbConfig.subscriptionTableName() != null) {
				String subscriptionTable = qualifiedName(dbConfig.schemaName(), dbConfig.subscriptionTableName());
				builder.state(UsageState.SUBSCRIPTIONS, () -> countRows(dataSource, subscriptionTable));
			}
		}
		return builder.build();
	}

	@Bean
	@ConditionalOnMissingBean
	UsageCounting usageCounting(UsageSharing usageSharing) {
		return UsageCounting.of(usageSharing);
	}

	private static Path toPath(String value) {
		return (value != null && !value.isBlank()) ? Path.of(value.trim()) : null;
	}

	private static String qualifiedName(String schemaName, String tableName) {
		return (schemaName != null && !schemaName.isBlank()) ? schemaName + "." + tableName : tableName;
	}

	private static long countRows(DataSource dataSource, String tableName) {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM " + tableName)) {
			resultSet.next();
			return resultSet.getLong(1);
		}
		catch (SQLException ex) {
			throw new IllegalStateException("Cannot count the rows of " + tableName, ex);
		}
	}

}
