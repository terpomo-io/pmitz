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

/**
 * The part of a usage report that is the same for every report of one process.
 *
 * @param replicaId random UUID generated when the process starts
 * @param productName {@code pmitz-remoteserver} or {@code pmitz-embedded}
 * @param productVersion the Pmitz version
 * @param deployment {@code docker}, {@code server} or {@code embedded}
 * @param javaVersion the Java feature version, for example {@code 21}
 * @param osName the operating system name, for example {@code Linux}
 * @param link optional sandbox ID typed by the operator
 * @param workspace optional label typed by the operator
 * @param account optional account name typed by the operator
 * @author Terpomo Software
 */
record ReportIdentity(String replicaId, String productName, String productVersion, String deployment,
		String javaVersion, String osName, String link, String workspace, String account) {
}
