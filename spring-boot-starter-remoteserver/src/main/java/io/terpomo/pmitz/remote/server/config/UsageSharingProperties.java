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

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import io.terpomo.pmitz.usagesharing.UsageSharing;

/**
 * Settings of usage sharing, the opt-in feature that reports anonymous usage counts to
 * the Pmitz maintainers. It is off unless {@code pmitz.usage-sharing.enabled} is
 * {@code true}.
 *
 * @param enabled whether usage counts are shared; {@code false} by default
 * @param endpoint the address reports are posted to; {@code none} for no network
 * @param interval the time between two reports
 * @param exportFile a file to which every report is appended as one line of JSON
 * @param installationId an explicit installation ID (a UUID)
 * @param installationIdFile a file that keeps the installation ID, instead of the
 * database
 * @param link the ID of a Pmitz sandbox to link this installation to
 * @param workspace a free-text label for this installation
 * @param account a free-text account name, for example a GitHub login
 * @author Terpomo Software
 */
@ConfigurationProperties(prefix = "pmitz.usage-sharing")
public record UsageSharingProperties(
		@DefaultValue("false") boolean enabled,
		@DefaultValue(UsageSharing.DEFAULT_ENDPOINT) String endpoint,
		@DefaultValue("1h") Duration interval,
		String exportFile,
		String installationId,
		String installationIdFile,
		String link,
		String workspace,
		String account) {
}
