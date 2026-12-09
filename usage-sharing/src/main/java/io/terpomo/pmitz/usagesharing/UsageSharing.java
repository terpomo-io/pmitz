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

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Operator-controlled usage sharing: an opt-in feature that reports anonymous usage
 * counts to the Pmitz maintainers.
 *
 * <p>It is off unless it is explicitly enabled, and it then sends nothing but counts
 * of operations, version information, a random installation ID, a random replica ID
 * and the optional labels the operator typed. It never sends subscription, user,
 * group, product, feature, plan or limit identifiers, API keys, URLs or host names.
 *
 * <pre>{@code
 * UsageSharing usageSharing = UsageSharing.builder()
 *         .enabled(true)
 *         .dataSource(dataSource, "dbo")
 *         .build()
 *         .start();
 * }</pre>
 *
 * @author Terpomo Software
 */
public final class UsageSharing implements AutoCloseable {

	/**
	 * The receiver that reports are posted to unless another endpoint is configured.
	 */
	public static final String DEFAULT_ENDPOINT = "https://pmitz-usage.web.app/usage/v1/reports";

	/**
	 * The time between two reports unless another interval is configured.
	 */
	public static final Duration DEFAULT_INTERVAL = Duration.ofHours(1);

	/**
	 * The time between the start and the first report.
	 */
	public static final Duration DEFAULT_INITIAL_DELAY = Duration.ofMinutes(2);

	/**
	 * Value of the endpoint setting that turns the network off, for use with an export
	 * file only.
	 */
	public static final String NO_ENDPOINT = "none";

	private static final Logger LOGGER = LoggerFactory.getLogger(UsageSharing.class);

	private static final Duration MINIMUM_INTERVAL = Duration.ofMinutes(1);

	private static final int MAX_LABEL_LENGTH = 200;

	private final UsageCounters counters;

	private final Map<UsageState, LongSupplier> stateSuppliers = new ConcurrentHashMap<>();

	private final UsageReporter reporter;

	private final String startMessage;

	private final boolean shutdownHookWanted;

	private final AtomicBoolean started = new AtomicBoolean();

	private final AtomicBoolean closed = new AtomicBoolean();

	private volatile Thread shutdownHook;

	private UsageSharing(Builder builder) {
		this.stateSuppliers.putAll(builder.stateSuppliers);
		this.shutdownHookWanted = builder.shutdownHook;
		HttpReportSender sender = builder.enabled ? sender(builder) : null;
		UsageReporter configuredReporter = builder.enabled ? createReporter(builder, sender) : null;
		if (configuredReporter != null) {
			this.counters = builder.counters;
			this.reporter = configuredReporter;
			this.startMessage = "Pmitz usage sharing is ON. It shares anonymous counts of operations and version "
					+ "information only, never customer data (no subscription, user, product, feature, plan or "
					+ "limit identifiers, no API keys, no URLs). Reports go every " + describe(interval(builder)) + " to "
					+ destination(builder, sender) + ". " + builder.howToTurnOff;
		}
		else {
			this.counters = new UsageCounters(false);
			this.reporter = null;
			this.startMessage = "Pmitz usage sharing is off; nothing is sent. " + builder.howToTurnOn;
		}
	}

	/**
	 * Starts building a usage sharing instance.
	 * @return a new builder, with usage sharing disabled
	 */
	public static Builder builder() {
		return new Builder();
	}

	/**
	 * Returns a usage sharing instance that counts nothing and sends nothing.
	 * @return a disabled instance
	 */
	public static UsageSharing disabled() {
		return new Builder().build();
	}

	/**
	 * Tells whether reports are produced.
	 * @return {@code true} when usage sharing was enabled and is able to report
	 */
	public boolean isEnabled() {
		return reporter != null;
	}

	/**
	 * Returns the counters to increment when an operation is performed.
	 * @return the counter registry; it ignores increments when usage sharing is disabled
	 */
	public UsageCounters counters() {
		return counters;
	}

	/**
	 * Registers how a current total is read. The supplier is called once per report,
	 * on the reporting thread, so it must be cheap. When it throws, the total is left
	 * out of the report.
	 * @param state the total
	 * @param supplier reads the current value
	 */
	public void registerState(UsageState state, LongSupplier supplier) {
		if (state != null && supplier != null) {
			stateSuppliers.put(state, supplier);
		}
	}

	/**
	 * Returns the installation ID, reading it from its store (and creating it there)
	 * when that was not done yet.
	 * @return the installation ID, or empty when usage sharing is disabled or the ID
	 * cannot be read or stored
	 */
	public Optional<String> installationId() {
		return (reporter != null) ? Optional.ofNullable(reporter.installationId()) : Optional.empty();
	}

	/**
	 * Logs whether usage sharing is on or off and, when it is on, starts the schedule
	 * that reports at the configured interval. Calling it again does nothing.
	 * @return this instance
	 */
	public UsageSharing start() {
		if (!started.compareAndSet(false, true)) {
			return this;
		}
		LOGGER.info(startMessage);
		if (reporter != null) {
			reporter.start();
			if (shutdownHookWanted) {
				registerShutdownHook();
			}
		}
		return this;
	}

	/**
	 * Produces a report now instead of waiting for the schedule, and tries to deliver
	 * it together with any report that could not be delivered before. It blocks for at
	 * most the duration of the network timeout and never throws. Does nothing when
	 * usage sharing is disabled.
	 */
	public void reportNow() {
		if (reporter != null && !closed.get()) {
			reporter.reportNow();
		}
	}

	/**
	 * Stops the schedule and makes one last, short attempt to report what was counted
	 * since the previous report. Never throws.
	 */
	@Override
	public void close() {
		if (!closed.compareAndSet(false, true)) {
			return;
		}
		Thread hook = shutdownHook;
		if (hook != null && hook != Thread.currentThread()) {
			try {
				Runtime.getRuntime().removeShutdownHook(hook);
			}
			catch (IllegalStateException ex) {
				// The JVM is already shutting down: the hook runs or has run.
			}
		}
		if (reporter != null) {
			reporter.stop();
		}
	}

	private void registerShutdownHook() {
		Thread hook = new Thread(this::close, "pmitz-usage-sharing-shutdown");
		try {
			Runtime.getRuntime().addShutdownHook(hook);
			shutdownHook = hook;
		}
		catch (IllegalStateException | SecurityException ex) {
			LOGGER.debug("Pmitz usage sharing could not register its shutdown hook", ex);
		}
	}

	private UsageReporter createReporter(Builder builder, HttpReportSender sender) {
		InstallationIdSource installationIdSource = installationIdSource(builder);
		if (installationIdSource == null) {
			LOGGER.warn("Pmitz usage sharing is enabled but has nowhere to keep its installation ID. Configure a "
					+ "database, an installation ID file or an installation ID. Until then it stays off.");
			return null;
		}
		if (sender == null && builder.exportFile == null) {
			LOGGER.warn("Pmitz usage sharing is enabled but has neither an endpoint nor an export file. "
					+ "Until one is configured it stays off.");
			return null;
		}
		ReportIdentity identity = new ReportIdentity(UUID.randomUUID().toString(), builder.productName,
				builder.productVersion, builder.deployment, String.valueOf(Runtime.version().feature()),
				System.getProperty("os.name"), label(builder.link), label(builder.workspace),
				label(builder.account));
		return new UsageReporter(builder.counters, stateSuppliers, installationIdSource,
				new ReportJsonWriter(identity), sender, builder.exportFile, builder.initialDelay, interval(builder));
	}

	private static InstallationIdSource installationIdSource(Builder builder) {
		try {
			if (builder.installationId != null && !builder.installationId.isBlank()) {
				return new FixedInstallationId(UUID.fromString(builder.installationId.trim()).toString());
			}
			if (builder.installationIdFile != null) {
				return new FileInstallationIdStore(builder.installationIdFile);
			}
			if (builder.dataSource != null) {
				return new JdbcInstallationIdStore(builder.dataSource, builder.schemaName,
						builder.installationIdTableName);
			}
		}
		catch (IllegalArgumentException ex) {
			LOGGER.warn("Pmitz usage sharing: the configured installation ID is not usable: {}", ex.getMessage());
		}
		return null;
	}

	private static HttpReportSender sender(Builder builder) {
		String endpoint = builder.endpoint;
		if (endpoint == null || endpoint.isBlank() || NO_ENDPOINT.equalsIgnoreCase(endpoint.trim())) {
			return null;
		}
		try {
			URI uri = URI.create(endpoint.trim());
			String scheme = uri.getScheme();
			if (uri.getHost() == null || !("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))) {
				throw new IllegalArgumentException("not an http or https address");
			}
			return new HttpReportSender(uri, PmitzVersion.get());
		}
		catch (IllegalArgumentException ex) {
			LOGGER.warn("Pmitz usage sharing: the configured endpoint is not usable ({}); nothing is sent over "
					+ "the network.", ex.getMessage());
			return null;
		}
	}

	private static Duration interval(Builder builder) {
		return (builder.interval.compareTo(MINIMUM_INTERVAL) < 0) ? MINIMUM_INTERVAL : builder.interval;
	}

	private static String describe(Duration interval) {
		long minutes = interval.toMinutes();
		if (minutes % 60 == 0) {
			long hours = minutes / 60;
			return (hours == 1) ? "hour" : hours + " hours";
		}
		return (interval.toSecondsPart() == 0) ? minutes + " minutes" : interval.toSeconds() + " seconds";
	}

	private static String destination(Builder builder, HttpReportSender sender) {
		String network = (sender != null) ? sender.endpoint().toString() : null;
		String file = (builder.exportFile != null) ? "the file " + builder.exportFile : null;
		if (network != null && file != null) {
			return network + " and to " + file;
		}
		return (network != null) ? network : file;
	}

	private static String label(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		String trimmed = value.trim();
		return (trimmed.length() > MAX_LABEL_LENGTH) ? trimmed.substring(0, MAX_LABEL_LENGTH) : trimmed;
	}

	/**
	 * Builder for {@link UsageSharing}. Usage sharing stays off unless
	 * {@link #enabled(boolean) enabled(true)} is called.
	 *
	 * @author Terpomo Software
	 */
	public static final class Builder {

		private final UsageCounters counters = new UsageCounters();

		private final Map<UsageState, LongSupplier> stateSuppliers = new ConcurrentHashMap<>();

		private boolean enabled;

		private String endpoint = DEFAULT_ENDPOINT;

		private Duration interval = DEFAULT_INTERVAL;

		private Duration initialDelay = DEFAULT_INITIAL_DELAY;

		private Path exportFile;

		private String installationId;

		private Path installationIdFile;

		private DataSource dataSource;

		private String schemaName;

		private String installationIdTableName;

		private String link;

		private String workspace;

		private String account;

		private String productName = "pmitz-embedded";

		private String productVersion = PmitzVersion.get();

		private String deployment = "embedded";

		private boolean shutdownHook = true;

		private String howToTurnOff = "To turn it off, build UsageSharing with enabled(false).";

		private String howToTurnOn = "To turn it on, build UsageSharing with enabled(true).";

		private Builder() {
		}

		/**
		 * Turns usage sharing on or off. It is off by default.
		 * @param enabled {@code true} to share usage counts
		 * @return this builder
		 */
		public Builder enabled(boolean enabled) {
			this.enabled = enabled;
			return this;
		}

		/**
		 * Sets the address reports are posted to. Blank or {@value #NO_ENDPOINT} turns
		 * the network off, for use with an export file only.
		 * @param endpoint the receiver address; {@code null} keeps the default
		 * @return this builder
		 */
		public Builder endpoint(String endpoint) {
			if (endpoint != null) {
				this.endpoint = endpoint;
			}
			return this;
		}

		/**
		 * Sets the time between two reports. Intervals shorter than one minute are raised
		 * to one minute.
		 * @param interval the interval; {@code null} keeps the default of one hour
		 * @return this builder
		 */
		public Builder interval(Duration interval) {
			if (interval != null) {
				this.interval = interval;
			}
			return this;
		}

		/**
		 * Sets the time between the start and the first report.
		 * @param initialDelay the delay; {@code null} keeps the default of two minutes
		 * @return this builder
		 */
		public Builder initialDelay(Duration initialDelay) {
			if (initialDelay != null && !initialDelay.isNegative()) {
				this.initialDelay = initialDelay;
			}
			return this;
		}

		/**
		 * Sets a file to which every report is appended as one line of JSON, so that an
		 * operator on an isolated network can send the file by hand.
		 * @param exportFile the file, or {@code null} for none
		 * @return this builder
		 */
		public Builder exportFile(Path exportFile) {
			this.exportFile = exportFile;
			return this;
		}

		/**
		 * Sets the installation ID explicitly. It takes precedence over the file and the
		 * database, and must be a UUID.
		 * @param installationId a UUID, or {@code null} or blank for none
		 * @return this builder
		 */
		public Builder installationId(String installationId) {
			this.installationId = installationId;
			return this;
		}

		/**
		 * Sets a file in which the installation ID is kept. The file is created with a
		 * random UUID when it is missing. It takes precedence over the database.
		 * @param installationIdFile the file, or {@code null} for none
		 * @return this builder
		 */
		public Builder installationIdFile(Path installationIdFile) {
			this.installationIdFile = installationIdFile;
			return this;
		}

		/**
		 * Keeps the installation ID in the given database, in a one-row table of the
		 * default schema, so that all replicas using this database share it.
		 * @param dataSource the database the Pmitz tables are in
		 * @return this builder
		 */
		public Builder dataSource(DataSource dataSource) {
			return dataSource(dataSource, null);
		}

		/**
		 * Keeps the installation ID in the given database, in a one-row table of the
		 * given schema, so that all replicas using this database share it. The table is
		 * created when it is missing.
		 * @param dataSource the database the Pmitz tables are in
		 * @param schemaName the schema the Pmitz tables are in, or {@code null} for the
		 * default schema of the connection
		 * @return this builder
		 */
		public Builder dataSource(DataSource dataSource, String schemaName) {
			this.dataSource = dataSource;
			this.schemaName = schemaName;
			return this;
		}

		/**
		 * Sets the name of the table that holds the installation ID.
		 * @param installationIdTableName the table name; {@code null} keeps the default,
		 * {@code usage_sharing_installation}
		 * @return this builder
		 */
		public Builder installationIdTableName(String installationIdTableName) {
			this.installationIdTableName = installationIdTableName;
			return this;
		}

		/**
		 * Links this installation to a Pmitz sandbox.
		 * @param link the sandbox ID, or {@code null} for none
		 * @return this builder
		 */
		public Builder link(String link) {
			this.link = link;
			return this;
		}

		/**
		 * Sets a free-text label for this installation.
		 * @param workspace the label, or {@code null} for none
		 * @return this builder
		 */
		public Builder workspace(String workspace) {
			this.workspace = workspace;
			return this;
		}

		/**
		 * Sets a free-text account name for this installation, for example a GitHub
		 * login.
		 * @param account the account name, or {@code null} for none
		 * @return this builder
		 */
		public Builder account(String account) {
			this.account = account;
			return this;
		}

		/**
		 * Sets what runs Pmitz. Applications that embed the libraries keep the defaults,
		 * {@code pmitz-embedded} and {@code embedded}; the remote server sets its own.
		 * @param productName {@code pmitz-remoteserver} or {@code pmitz-embedded}
		 * @param deployment {@code docker}, {@code server} or {@code embedded}
		 * @return this builder
		 */
		public Builder product(String productName, String deployment) {
			this.productName = productName;
			this.deployment = deployment;
			return this;
		}

		/**
		 * Registers how a current total is read, as
		 * {@link UsageSharing#registerState(UsageState, LongSupplier)} does.
		 * @param state the total
		 * @param supplier reads the current value
		 * @return this builder
		 */
		public Builder state(UsageState state, LongSupplier supplier) {
			if (state != null && supplier != null) {
				this.stateSuppliers.put(state, supplier);
			}
			return this;
		}

		/**
		 * Chooses whether a JVM shutdown hook makes the final report attempt. It is on
		 * by default; turn it off when {@link UsageSharing#close()} is called by a
		 * container.
		 * @param shutdownHook {@code false} to register no shutdown hook
		 * @return this builder
		 */
		public Builder shutdownHook(boolean shutdownHook) {
			this.shutdownHook = shutdownHook;
			return this;
		}

		/**
		 * Sets the sentences that end the start-up log lines and tell the operator how
		 * to turn usage sharing off and on in this kind of deployment.
		 * @param howToTurnOff ends the line logged when usage sharing is on
		 * @param howToTurnOn ends the line logged when usage sharing is off
		 * @return this builder
		 */
		public Builder toggleHints(String howToTurnOff, String howToTurnOn) {
			this.howToTurnOff = howToTurnOff;
			this.howToTurnOn = howToTurnOn;
			return this;
		}

		/**
		 * Builds the instance. Nothing is logged, scheduled or sent before
		 * {@link UsageSharing#start()} is called.
		 * @return the usage sharing instance
		 */
		public UsageSharing build() {
			return new UsageSharing(this);
		}

	}

	private record FixedInstallationId(String value) implements InstallationIdSource {

		@Override
		public String load() {
			return value;
		}

		@Override
		public String describe() {
			return "the configuration";
		}

	}

}
