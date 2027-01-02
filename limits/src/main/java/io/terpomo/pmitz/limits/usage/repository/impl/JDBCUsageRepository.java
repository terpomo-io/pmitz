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

package io.terpomo.pmitz.limits.usage.repository.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.sql.DataSource;

import io.terpomo.pmitz.limits.UsageRecord;
import io.terpomo.pmitz.limits.usage.repository.LimitTrackingContext;
import io.terpomo.pmitz.limits.usage.repository.RecordSearchCriteria;
import io.terpomo.pmitz.limits.usage.repository.UsageConflictException;
import io.terpomo.pmitz.limits.usage.repository.UsageRepository;

public class JDBCUsageRepository implements UsageRepository {

	private static final Logger LOGGER = Logger.getLogger(JDBCUsageRepository.class.getName());

	private static final long NO_WINDOW_KEY = -1;

	private final DataSource dataSource;
	private final String schemaName;
	private final String tableName;

	public JDBCUsageRepository(DataSource dataSource, String schemaName, String tableName) {
		this.dataSource = dataSource;
		this.schemaName = schemaName;
		this.tableName = tableName;
	}

	public DataSource getDataSource() {
		return dataSource;
	}

	public String getFullTableName() {
		return schemaName + "." + tableName;
	}

	@Override
	public void loadUsageData(LimitTrackingContext context) {
		try (Connection connection = dataSource.getConnection()) {
			List<UsageRecord> records = loadUsageRecords(connection, context);
			context.addCurrentUsageRecords(records);
		}
		catch (SQLException ex) {
			throw new UsageRepositoryException("Failed to load usage data", ex);
		}
	}

	@Override
	public void updateUsageRecords(LimitTrackingContext context) {
		try (Connection connection = dataSource.getConnection()) {
			performUpdatesInTransaction(connection, context);
		}
		catch (SQLException ex) {
			throw new UsageRepositoryException("Error updating usage records", ex);
		}
	}

	private List<UsageRecord> loadUsageRecords(Connection connection, LimitTrackingContext context)
			throws SQLException {
		StringBuilder query = new StringBuilder("SELECT usage_id, limit_id, window_start, window_end, expiration_date, units ")
				.append("FROM ").append(getFullTableName())
				.append(" WHERE feature_id = ? AND product_id = ? AND user_grouping = ?");

		List<Object> parameters = buildLoadParameters(context);
		List<String> criteriaConditions = buildCriteriaConditions(context, parameters);

		if (!criteriaConditions.isEmpty()) {
			query.append(" AND (").append(String.join(" OR ", criteriaConditions)).append(")");
		}
		else {
			return new ArrayList<>();
		}

		try (PreparedStatement statement = connection.prepareStatement(query.toString())) {
			setParameters(statement, parameters);
			try (ResultSet resultSet = statement.executeQuery()) {
				return extractUsageRecords(resultSet);
			}
		}
	}

	private List<UsageRecord> extractUsageRecords(ResultSet resultSet) throws SQLException {
		List<UsageRecord> records = new ArrayList<>();
		while (resultSet.next()) {
			Timestamp windowStartTs = resultSet.getTimestamp("window_start");
			Timestamp windowEndTs = resultSet.getTimestamp("window_end");
			Timestamp expirationDateTs = resultSet.getTimestamp("expiration_date");

			ZonedDateTime windowStart = (windowStartTs != null)
					? windowStartTs.toInstant().atZone(ZoneOffset.UTC)
					: null;
			ZonedDateTime windowEnd = (windowEndTs != null)
					? windowEndTs.toInstant().atZone(ZoneOffset.UTC)
					: null;
			ZonedDateTime expirationDate = (expirationDateTs != null)
					? expirationDateTs.toInstant().atZone(ZoneOffset.UTC)
					: null;

			JDBCUsageRecordRepoMetadata metadata = new JDBCUsageRecordRepoMetadata(
					resultSet.getLong("usage_id"), resultSet.getLong("units")
			);

			UsageRecord usageRecord = new UsageRecord(
					metadata,
					resultSet.getString("limit_id"),
					windowStart,
					windowEnd,
					resultSet.getLong("units"),
					expirationDate
			);

			records.add(usageRecord);
		}
		return records;
	}

	private List<Object> buildLoadParameters(LimitTrackingContext context) {
		List<Object> parameters = new ArrayList<>();
		parameters.add(context.getFeatureRef().featureId());
		parameters.add(context.getFeatureRef().productId());
		parameters.add(context.getUserGrouping().getId());
		return parameters;
	}

	private List<String> buildCriteriaConditions(LimitTrackingContext context, List<Object> parameters) {
		List<String> conditionsList = new ArrayList<>();
		for (RecordSearchCriteria criteria : context.getSearchCriteria()) {
			List<String> conditions = new ArrayList<>();
			if (criteria.limitId() != null) {
				conditions.add("limit_id = ?");
				parameters.add(criteria.limitId());
			}
			if (criteria.windowStart() != null) {
				conditions.add("(window_end >= ? OR window_end IS NULL)");
				parameters.add(Timestamp.from(criteria.windowStart().toInstant()));
			}
			if (criteria.windowEnd() != null) {
				conditions.add("(window_start <= ? OR window_start IS NULL)");
				parameters.add(Timestamp.from(criteria.windowEnd().toInstant()));
			}
			if (!conditions.isEmpty()) {
				conditionsList.add("(" + String.join(" AND ", conditions) + ")");
			}
		}
		return conditionsList;
	}

	private void setParameters(PreparedStatement statement, List<Object> parameters) throws SQLException {
		for (int i = 0; i < parameters.size(); i++) {
			statement.setObject(i + 1, parameters.get(i));
		}
	}

	private void updateUsageRecord(PreparedStatement updateStatement, UsageRecord usageRecord,
			LimitTrackingContext context, JDBCUsageRecordRepoMetadata metadata) throws SQLException {
		int index = setRecordParameters(updateStatement, usageRecord, context);
		updateStatement.setLong(index++, metadata.usageId());
		updateStatement.setLong(index, metadata.loadedUnits());

		if (updateStatement.executeUpdate() == 0) {
			throw new UsageConflictException("Usage of limit " + usageRecord.limitId() + " was modified by another request");
		}
	}

	private void insertUsageRecord(PreparedStatement insertStatement, UsageRecord usageRecord,
			LimitTrackingContext context) throws SQLException {
		setRecordParameters(insertStatement, usageRecord, context);
		insertStatement.executeUpdate();
	}

	private int setRecordParameters(PreparedStatement statement, UsageRecord usageRecord,
			LimitTrackingContext context) throws SQLException {
		int index = 1;
		statement.setString(index++, context.getFeatureRef().featureId());
		statement.setString(index++, context.getFeatureRef().productId());
		statement.setString(index++, context.getUserGrouping().getId());
		statement.setString(index++, usageRecord.limitId());
		statement.setTimestamp(index++, toTimestamp(usageRecord.startTime()));
		statement.setLong(index++, toWindowKey(usageRecord.startTime()));
		statement.setTimestamp(index++, toTimestamp(usageRecord.endTime()));
		statement.setLong(index++, usageRecord.units());
		statement.setTimestamp(index++, toTimestamp(usageRecord.expirationDate()));
		return index;
	}

	private static Timestamp toTimestamp(ZonedDateTime dateTime) {
		return (dateTime != null) ? Timestamp.from(dateTime.toInstant()) : null;
	}

	// Identifies the window in the unique constraint, which doesn't work with the null window_start of limits without window
	private static long toWindowKey(ZonedDateTime windowStart) {
		return (windowStart != null) ? windowStart.toEpochSecond() : NO_WINDOW_KEY;
	}

	// A record without metadata may replace one that was loaded, but that did not match the current window :
	// for instance, when the periodicity of the limit has changed
	private Optional<JDBCUsageRecordRepoMetadata> findLoadedMetadata(UsageRecord usageRecord, LimitTrackingContext context) {
		if (usageRecord.repoMetadata() instanceof JDBCUsageRecordRepoMetadata metadata) {
			return Optional.of(metadata);
		}
		return context.getCurrentUsageRecords().stream()
				.filter(loaded -> usageRecord.limitId().equals(loaded.limitId())
						&& toWindowKey(usageRecord.startTime()) == toWindowKey(loaded.startTime()))
				.map(UsageRecord::repoMetadata)
				.filter(JDBCUsageRecordRepoMetadata.class::isInstance)
				.map(JDBCUsageRecordRepoMetadata.class::cast)
				.findFirst();
	}

	private void processUsageRecordUpdates(Connection connection, List<UsageRecord> usageRecords,
			LimitTrackingContext context) throws SQLException {
		// The condition on units detects the updates made by other requests since the record was loaded
		String updateQuery = "UPDATE " + getFullTableName()
				+ " SET feature_id = ?, product_id = ?, user_grouping = ?, limit_id = ?, "
				+ "window_start = ?, window_key = ?, window_end = ?, units = ?, expiration_date = ? "
				+ "WHERE usage_id = ? AND units = ?";

		String insertQuery = "INSERT INTO " + getFullTableName()
				+ " (feature_id, product_id, user_grouping, limit_id, window_start, window_key, window_end, units, expiration_date) "
				+ "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

		try (PreparedStatement updateStatement = connection.prepareStatement(updateQuery); //NOSONAR
				PreparedStatement insertStatement = connection.prepareStatement(insertQuery)) { //NOSONAR

			for (UsageRecord usageRecord : usageRecords) {
				if (usageRecord.limitId() == null) {
					LOGGER.warning("UsageRecord with null limitId encountered. Skipping.");
					continue;
				}
				validateDates(usageRecord);

				Optional<JDBCUsageRecordRepoMetadata> metadata = findLoadedMetadata(usageRecord, context);
				if (metadata.isPresent()) {
					updateUsageRecord(updateStatement, usageRecord, context, metadata.get());
				}
				else {
					insertUsageRecord(insertStatement, usageRecord, context);
				}
			}
		}
	}

	private void validateDates(UsageRecord usageRecord) {
		if (usageRecord.startTime() != null && usageRecord.endTime() != null
				&& usageRecord.endTime().isBefore(usageRecord.startTime())) {
			throw new IllegalArgumentException("endTime cannot be before startTime in UsageRecord");
		}
		if (usageRecord.expirationDate() != null) {
			if (usageRecord.startTime() != null
					&& usageRecord.expirationDate().isBefore(usageRecord.startTime())) {
				throw new IllegalArgumentException("expirationDate cannot be before startTime in UsageRecord");
			}
			if (usageRecord.endTime() != null
					&& usageRecord.expirationDate().isBefore(usageRecord.endTime())) {
				throw new IllegalArgumentException("expirationDate cannot be before endTime in UsageRecord");
			}
		}
	}

	private static boolean isConflict(SQLException exception) {
		String sqlState = exception.getSQLState();
		if (sqlState == null) {
			return false;
		}
		int errorCode = exception.getErrorCode();
		// Unique constraint violation : 23505 for PostgreSQL and H2, 23000 with a specific code for MySQL and SQL Server
		boolean duplicateRecord = "23505".equals(sqlState)
				|| ("23000".equals(sqlState) && (errorCode == 1062 || errorCode == 2627 || errorCode == 2601));
		// Class 40 : transaction rolled back by the database (deadlock, serialization failure)
		return duplicateRecord || sqlState.startsWith("40");
	}

	private void performUpdatesInTransaction(Connection connection, LimitTrackingContext context)
			throws SQLException {
		connection.setAutoCommit(false);
		try {
			processUsageRecordUpdates(connection, context.getUpdatedUsageRecords(), context);
			connection.commit();
		}
		catch (SQLException ex) {
			connection.rollback();
			if (isConflict(ex)) {
				throw new UsageConflictException("Usage was modified by another request", ex);
			}
			throw new UsageRepositoryException("Failed to update/insert usage records", ex);
		}
		catch (RuntimeException ex) {
			connection.rollback();
			throw ex;
		}
		finally {
			try {
				connection.setAutoCommit(true);
			}
			catch (SQLException ex) {
				LOGGER.log(Level.SEVERE, "Failed to restore auto-commit after transaction: ", ex);
			}
		}
	}

	private void deleteRecords(Connection connection, ZonedDateTime expirationDate) throws SQLException {
		String deleteQuery = "DELETE FROM " + getFullTableName() + " WHERE expiration_date <= ?";
		try (PreparedStatement statement = connection.prepareStatement(deleteQuery)) { //NOSONAR
			statement.setTimestamp(1, Timestamp.from(expirationDate.toInstant()));
			statement.executeUpdate();
		}
	}

	public void deleteOldRecords(ZonedDateTime expirationDate) {
		try (Connection connection = dataSource.getConnection()) {
			deleteRecordsInTransaction(connection, expirationDate);
		}
		catch (SQLException ex) {
			throw new UsageRepositoryException("Failed to connect to the database for deleting records", ex);
		}
	}

	private void deleteRecordsInTransaction(Connection connection, ZonedDateTime expirationDate)
			throws SQLException {
		connection.setAutoCommit(false);
		try {
			deleteRecords(connection, expirationDate);
			connection.commit();
		}
		catch (SQLException ex) {
			connection.rollback();
			throw new UsageRepositoryException("Failed to delete old records", ex);
		}
		finally {
			try {
				connection.setAutoCommit(true);
			}
			catch (SQLException ex) {
				LOGGER.log(Level.SEVERE, "Failed to reset auto-commit after deleting records: ", ex);
			}
		}
	}
}
