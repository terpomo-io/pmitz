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
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

final class LocalReceiver implements AutoCloseable {

	static final String PATH = "/usage/v1/reports";

	private final HttpServer server;

	private final List<String> bodies = new CopyOnWriteArrayList<>();

	private final List<String> contentTypes = new CopyOnWriteArrayList<>();

	private final List<String> userAgents = new CopyOnWriteArrayList<>();

	private final Queue<Integer> nextStatuses = new ConcurrentLinkedQueue<>();

	private volatile int defaultStatus = 200;

	LocalReceiver() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext(PATH, this::handle);
		server.start();
	}

	String url() {
		return "http://127.0.0.1:" + server.getAddress().getPort() + PATH;
	}

	List<String> bodies() {
		return bodies;
	}

	List<String> contentTypes() {
		return contentTypes;
	}

	List<String> userAgents() {
		return userAgents;
	}

	void answerOnce(int status) {
		nextStatuses.add(status);
	}

	void answerAlways(int status) {
		defaultStatus = status;
	}

	boolean awaitBodies(int count, long timeoutMillis) throws InterruptedException {
		long deadline = System.currentTimeMillis() + timeoutMillis;
		while (bodies.size() < count && System.currentTimeMillis() < deadline) {
			Thread.sleep(20);
		}
		return bodies.size() >= count;
	}

	@Override
	public void close() {
		server.stop(0);
	}

	private void handle(HttpExchange exchange) throws IOException {
		try (exchange) {
			contentTypes.add(String.valueOf(exchange.getRequestHeaders().getFirst("Content-Type")));
			userAgents.add(String.valueOf(exchange.getRequestHeaders().getFirst("User-Agent")));
			bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			Integer status = nextStatuses.poll();
			exchange.sendResponseHeaders((status != null) ? status : defaultStatus, -1);
		}
	}

}
