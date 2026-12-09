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
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/**
 * Keeps the installation ID in a small text file, for deployments that have no
 * database. Replicas that share the file (for example on a shared volume) report the
 * same installation ID.
 *
 * @author Terpomo Software
 */
final class FileInstallationIdStore implements InstallationIdSource {

	private static final int READ_ATTEMPTS = 5;

	private static final long READ_RETRY_MILLIS = 50;

	private final Path file;

	FileInstallationIdStore(Path file) {
		this.file = file;
	}

	@Override
	public String load() throws IOException {
		if (!Files.exists(file)) {
			createQuietly();
		}
		return read();
	}

	@Override
	public String describe() {
		return "file " + file;
	}

	private void createQuietly() throws IOException {
		Path parent = file.toAbsolutePath().getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		try {
			Files.writeString(file, UUID.randomUUID() + System.lineSeparator(), StandardCharsets.UTF_8,
					StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
		}
		catch (FileAlreadyExistsException ex) {
			// Another process created the file first: its ID is the one to use.
		}
	}

	private String read() throws IOException {
		// A process that lost the creation race may find the file still empty for a
		// moment, hence the short retries.
		for (int attempt = 1; attempt < READ_ATTEMPTS; attempt++) {
			String content = Files.readString(file, StandardCharsets.UTF_8).trim();
			if (!content.isEmpty()) {
				return parse(content);
			}
			pause();
		}
		return parse(Files.readString(file, StandardCharsets.UTF_8).trim());
	}

	private String parse(String content) throws IOException {
		try {
			return UUID.fromString(content).toString();
		}
		catch (IllegalArgumentException ex) {
			throw new IOException("The installation ID file " + file + " does not contain a UUID", ex);
		}
	}

	private void pause() throws IOException {
		try {
			Thread.sleep(READ_RETRY_MILLIS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while reading the installation ID file", ex);
		}
	}

}
