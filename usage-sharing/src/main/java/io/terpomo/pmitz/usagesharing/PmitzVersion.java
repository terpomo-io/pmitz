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
import java.io.InputStream;
import java.util.Properties;

/**
 * Reads the Pmitz version that the build writes into this module.
 *
 * @author Terpomo Software
 */
final class PmitzVersion {

	private static final String RESOURCE = "/pmitz-usage-sharing.properties";

	private static final String UNKNOWN = "unknown";

	private static final String VERSION = read();

	private PmitzVersion() {
		// utility class
	}

	static String get() {
		return VERSION;
	}

	private static String read() {
		try (InputStream inputStream = PmitzVersion.class.getResourceAsStream(RESOURCE)) {
			if (inputStream == null) {
				return UNKNOWN;
			}
			Properties properties = new Properties();
			properties.load(inputStream);
			String version = properties.getProperty("version", UNKNOWN).trim();
			return version.isEmpty() ? UNKNOWN : version;
		}
		catch (IOException ex) {
			return UNKNOWN;
		}
	}

}
