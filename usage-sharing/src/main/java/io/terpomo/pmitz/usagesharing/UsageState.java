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
 * The current totals a usage report can carry in its {@code state} object. A total is
 * only reported when a supplier was registered for it and that supplier succeeds;
 * otherwise it is left out of the report.
 *
 * @author Terpomo Software
 */
public enum UsageState {

	PRODUCTS("products"),

	FEATURES("features"),

	PLANS("plans"),

	SUBSCRIPTIONS("subscriptions");

	private final String wireName;

	UsageState(String wireName) {
		this.wireName = wireName;
	}

	/**
	 * Returns the name of this total in a usage report.
	 * @return the name used in the {@code state} object of a report
	 */
	public String wireName() {
		return wireName;
	}

}
