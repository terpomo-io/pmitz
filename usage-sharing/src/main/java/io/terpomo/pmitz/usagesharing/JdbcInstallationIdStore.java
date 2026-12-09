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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.sql.DataSource;

/**
 * Keeps the installation ID in a table that holds a single row, next to the other
 * Pmitz tables, so that every replica connected to the same database reports the same
 * installation ID.
 *
 * <p>The row has a fixed primary key. When several replicas start together each one
 * tries to insert its own random ID; the database accepts exactly one insert, and all
 * replicas then read that row back. The table is created when it is missing, with a
 * statement that H2, PostgreSQL, MySQL and SQL Server all accept.
 *
 * @author Terpomo Software
 */
final class JdbcInstallationIdStore implements InstallationIdSource {

	static final String DEFAULT_TABLE_NAME = "usage_sharing_installation";

	private static final Pattern SQL_NAME = Pattern.compile("[A-Za-z0-9_$.\"`\\[\\]]+");

	private static final int ROW_ID = 1;

	private final DataSource dataSource;

	private final String fullTableName;

	JdbcInstallationIdStore(DataSource dataSource, String schemaName, String tableName) {
		this.dataSource = dataSource;
		String table = (tableName != null && !tableName.isBlank()) ? tableName.trim() : DEFAULT_TABLE_NAME;
		this.fullTableName = (schemaName != null && !schemaName.isBlank()) ? schemaName.trim() + "." + table : table;
		if (!SQL_NAME.matcher(this.fullTableName).matches()) {
			throw new IllegalArgumentException("Invalid schema or table name for the usage sharing installation ID");
		}
	}

	@Override
	public String load() throws SQLException {
		try (Connection connection = dataSource.getConnection()) {
			boolean autoCommit = connection.getAutoCommit();
			if (!autoCommit) {
				connection.setAutoCommit(true);
			}
			try {
				return loadOrCreate(connection);
			}
			finally {
				if (!autoCommit) {
					connection.setAutoCommit(false);
				}
			}
		}
	}

	@Override
	public String describe() {
		return "database table " + fullTableName;
	}

	private String loadOrCreate(Connection connection) throws SQLException {
		String installationId = null;
		try {
			installationId = select(connection);
		}
		catch (SQLException ex) {
			// The table is most likely missing. Another replica may be creating it at this
			// very moment, so a failure to create it is not an error by itself.
			createTableQuietly(connection);
		}
		if (installationId == null) {
			insertQuietly(connection, UUID.randomUUID().toString());
			installationId = select(connection);
		}
		if (installationId == null) {
			throw new SQLException("No installation ID could be stored in " + fullTableName);
		}
		return UUID.fromString(installationId.trim()).toString();
	}

	private String select(Connection connection) throws SQLException {
		String query = "SELECT installation_id FROM " + fullTableName + " WHERE id = ?";
		try (PreparedStatement statement = connection.prepareStatement(query)) {
			statement.setInt(1, ROW_ID);
			try (ResultSet resultSet = statement.executeQuery()) {
				return resultSet.next() ? resultSet.getString(1) : null;
			}
		}
	}

	private void createTableQuietly(Connection connection) {
		String ddl = "CREATE TABLE " + fullTableName
				+ " (id INT NOT NULL PRIMARY KEY, installation_id VARCHAR(36) NOT NULL)";
		try (Statement statement = connection.createStatement()) {
			statement.execute(ddl);
		}
		catch (SQLException ex) {
			// Created by another replica in the meantime, or not allowed: the read that
			// follows tells which.
		}
	}

	private void insertQuietly(Connection connection, String candidate) {
		String insert = "INSERT INTO " + fullTableName + " (id, installation_id) VALUES (?, ?)";
		try (PreparedStatement statement = connection.prepareStatement(insert)) {
			statement.setInt(1, ROW_ID);
			statement.setString(2, candidate);
			statement.executeUpdate();
		}
		catch (SQLException ex) {
			// Another replica inserted the row first: its ID is the one to use.
		}
	}

}
