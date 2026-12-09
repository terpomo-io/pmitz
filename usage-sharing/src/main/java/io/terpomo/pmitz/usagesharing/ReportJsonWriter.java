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

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/**
 * Writes a usage report as one line of JSON, in version 1 of the wire format. The
 * document is small and flat, so it is written by hand to keep this module free of a
 * JSON library.
 *
 * @author Terpomo Software
 */
final class ReportJsonWriter {

	static final int SCHEMA_VERSION = 1;

	private final ReportIdentity identity;

	ReportJsonWriter(ReportIdentity identity) {
		this.identity = identity;
	}

	String write(String installationId, long sequence, Instant windowStart, Instant windowEnd,
			Map<UsageState, Long> state, Map<UsageCounter, Long> counts) {
		StringBuilder json = new StringBuilder(512);
		json.append("{\"schema\":").append(SCHEMA_VERSION);
		appendString(json.append(",\"installationId\":"), installationId);
		appendString(json.append(",\"replicaId\":"), identity.replicaId());
		json.append(",\"sequence\":").append(sequence);
		appendString(json.append(",\"windowStart\":"), format(windowStart));
		appendString(json.append(",\"windowEnd\":"), format(windowEnd));
		appendString(json.append(",\"product\":{\"name\":"), identity.productName());
		appendString(json.append(",\"version\":"), identity.productVersion());
		appendString(json.append("},\"deployment\":"), identity.deployment());
		appendString(json.append(",\"runtime\":{\"java\":"), identity.javaVersion());
		appendString(json.append(",\"os\":"), identity.osName());
		appendString(json.append("},\"link\":"), identity.link());
		appendString(json.append(",\"workspace\":"), identity.workspace());
		appendString(json.append(",\"account\":"), identity.account());
		json.append(",\"state\":{");
		boolean first = true;
		for (Map.Entry<UsageState, Long> entry : state.entrySet()) {
			appendNumber(json, entry.getKey().wireName(), entry.getValue(), first);
			first = false;
		}
		json.append("},\"counts\":{");
		first = true;
		for (Map.Entry<UsageCounter, Long> entry : counts.entrySet()) {
			appendNumber(json, entry.getKey().wireName(), entry.getValue(), first);
			first = false;
		}
		return json.append("}}").toString();
	}

	private static String format(Instant instant) {
		return instant.truncatedTo(ChronoUnit.SECONDS).toString();
	}

	private static void appendNumber(StringBuilder json, String name, long value, boolean first) {
		if (!first) {
			json.append(',');
		}
		appendString(json, name);
		json.append(':').append(value);
	}

	static void appendString(StringBuilder json, String value) {
		if (value == null) {
			json.append("null");
			return;
		}
		json.append('"');
		for (int i = 0; i < value.length(); i++) {
			char character = value.charAt(i);
			switch (character) {
				case '"' -> json.append("\\\"");
				case '\\' -> json.append("\\\\");
				case '\n' -> json.append("\\n");
				case '\r' -> json.append("\\r");
				case '\t' -> json.append("\\t");
				default -> appendCharacter(json, character);
			}
		}
		json.append('"');
	}

	private static void appendCharacter(StringBuilder json, char character) {
		// Control characters must be escaped. The two Unicode line separators are escaped
		// too, so that a report always stays on a single line of the export file.
		if (character < 0x20 || character == 0x7f || character == ' ' || character == ' ') {
			json.append(String.format("\\u%04x", (int) character));
		}
		else {
			json.append(character);
		}
	}

}
