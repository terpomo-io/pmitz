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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.terpomo.pmitz.usagesharing.HttpReportSender.Delivery;

/**
 * Builds a usage report at a fixed interval and delivers it: appended to the export
 * file, posted to the receiver, or both.
 *
 * <p>Everything here runs on one daemon thread (and on the thread that closes usage
 * sharing, for the final report), never on a thread that serves a request. Nothing is
 * allowed to escape as an exception.
 *
 * @author Terpomo Software
 */
final class UsageReporter {

	static final int MAX_UNSENT_REPORTS = 168;

	private static final Logger LOGGER = LoggerFactory.getLogger(UsageReporter.class);

	private static final Duration SEND_TIMEOUT = Duration.ofSeconds(10);

	private static final Duration FINAL_SEND_TIMEOUT = Duration.ofSeconds(2);

	private final UsageCounters counters;

	private final Map<UsageState, LongSupplier> stateSuppliers;

	private final InstallationIdSource installationIdSource;

	private final ReportJsonWriter jsonWriter;

	private final HttpReportSender sender;

	private final Path exportFile;

	private final Duration initialDelay;

	private final Duration interval;

	private final Deque<String> unsentReports = new ArrayDeque<>();

	private ScheduledExecutorService scheduler;

	private String installationId;

	private long sequence;

	private Instant windowStart = Instant.now();

	private boolean installationIdFailureLogged;

	private boolean sendFailureLogged;

	private boolean refusalLogged;

	private boolean overflowLogged;

	private boolean exportFailureLogged;

	UsageReporter(UsageCounters counters, Map<UsageState, LongSupplier> stateSuppliers,
			InstallationIdSource installationIdSource, ReportJsonWriter jsonWriter, HttpReportSender sender,
			Path exportFile, Duration initialDelay, Duration interval) {
		this.counters = counters;
		this.stateSuppliers = stateSuppliers;
		this.installationIdSource = installationIdSource;
		this.jsonWriter = jsonWriter;
		this.sender = sender;
		this.exportFile = exportFile;
		this.initialDelay = initialDelay;
		this.interval = interval;
	}

	synchronized void start() {
		if (scheduler != null) {
			return;
		}
		scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
			Thread thread = new Thread(runnable, "pmitz-usage-sharing");
			thread.setDaemon(true);
			return thread;
		});
		scheduler.scheduleWithFixedDelay(() -> report(SEND_TIMEOUT), initialDelay.toMillis(), interval.toMillis(),
				TimeUnit.MILLISECONDS);
	}

	/**
	 * Stops the schedule and makes one last attempt to deliver what was counted since
	 * the previous report, with a short timeout so that shutdown is not held up.
	 */
	void stop() {
		ScheduledExecutorService running;
		synchronized (this) {
			running = scheduler;
			scheduler = null;
		}
		if (running != null) {
			running.shutdown();
		}
		report(FINAL_SEND_TIMEOUT);
	}

	void reportNow() {
		report(SEND_TIMEOUT);
	}

	synchronized String installationId() {
		if (installationId == null) {
			try {
				installationId = installationIdSource.load();
				installationIdFailureLogged = false;
				LOGGER.info("Pmitz usage sharing installation ID: {} (kept in {})", installationId,
						installationIdSource.describe());
			}
			catch (Exception ex) {
				if (!installationIdFailureLogged) {
					installationIdFailureLogged = true;
					LOGGER.warn("Pmitz usage sharing cannot read or store its installation ID in {}; nothing is "
							+ "reported until it can. Cause: {}", installationIdSource.describe(), ex.toString());
				}
				else {
					LOGGER.debug("Pmitz usage sharing still has no installation ID", ex);
				}
			}
		}
		return installationId;
	}

	private synchronized void report(Duration sendTimeout) {
		try {
			String id = installationId();
			if (id == null) {
				// The counters are left untouched: they are reported once the ID is known.
				return;
			}
			Instant windowEnd = Instant.now();
			Map<UsageCounter, Long> counts = counters.snapshotAndReset();
			sequence++;
			String report = jsonWriter.write(id, sequence, windowStart, windowEnd, readState(), counts);
			windowStart = windowEnd;
			export(report);
			if (sender != null) {
				keepForSending(report);
				sendUnsentReports(sendTimeout);
			}
		}
		catch (RuntimeException ex) {
			LOGGER.debug("Pmitz usage sharing could not produce a report", ex);
		}
	}

	private Map<UsageState, Long> readState() {
		Map<UsageState, Long> state = new EnumMap<>(UsageState.class);
		for (Map.Entry<UsageState, LongSupplier> entry : stateSuppliers.entrySet()) {
			try {
				long value = entry.getValue().getAsLong();
				if (value >= 0) {
					state.put(entry.getKey(), value);
				}
			}
			catch (RuntimeException ex) {
				// A total that cannot be read is left out of the report.
				LOGGER.debug("Pmitz usage sharing could not read the number of {}", entry.getKey().wireName(), ex);
			}
		}
		return state;
	}

	private void export(String report) {
		if (exportFile == null) {
			return;
		}
		try {
			Path parent = exportFile.toAbsolutePath().getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			Files.writeString(exportFile, report + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE,
					StandardOpenOption.APPEND);
			exportFailureLogged = false;
		}
		catch (IOException | RuntimeException ex) {
			if (!exportFailureLogged) {
				exportFailureLogged = true;
				LOGGER.warn("Pmitz usage sharing cannot write to the export file {}: {}", exportFile, ex.toString());
			}
		}
	}

	private void keepForSending(String report) {
		unsentReports.addLast(report);
		while (unsentReports.size() > MAX_UNSENT_REPORTS) {
			unsentReports.removeFirst();
			if (!overflowLogged) {
				overflowLogged = true;
				LOGGER.warn("Pmitz usage sharing holds more than {} unsent reports; the oldest ones are dropped",
						MAX_UNSENT_REPORTS);
			}
		}
	}

	private void sendUnsentReports(Duration sendTimeout) {
		while (!unsentReports.isEmpty()) {
			Delivery delivery = sender.send(unsentReports.peekFirst(), sendTimeout);
			if (delivery == Delivery.RETRY_LATER) {
				logSendFailure();
				return;
			}
			unsentReports.removeFirst();
			if (delivery == Delivery.REFUSED) {
				logRefusal();
			}
			else {
				sendFailureLogged = false;
			}
		}
	}

	private void logSendFailure() {
		if (!sendFailureLogged) {
			sendFailureLogged = true;
			LOGGER.warn("Pmitz usage sharing could not deliver a report to {} ({}). The report is kept and sent again later; "
					+ "further failures are logged at debug level only.", sender.endpoint(), sender.lastFailure());
		}
		else {
			LOGGER.debug("Pmitz usage sharing could not deliver a report to {} ({}); {} report(s) waiting", sender.endpoint(),
					sender.lastFailure(), unsentReports.size());
		}
	}

	private void logRefusal() {
		if (!refusalLogged) {
			refusalLogged = true;
			LOGGER.warn("Pmitz usage sharing: {} refused a report ({}). Refused reports are dropped; further "
					+ "refusals are logged at debug level only.", sender.endpoint(), sender.lastFailure());
		}
		else {
			LOGGER.debug("Pmitz usage sharing: {} refused a report ({})", sender.endpoint(), sender.lastFailure());
		}
	}

}
