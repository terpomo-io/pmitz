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
 * The operations that usage sharing counts. The list is closed on purpose: a report
 * can only contain these names, so no identifier chosen by an application (a
 * subscription, user, product, feature, plan or limit name) can end up in it.
 *
 * @author Terpomo Software
 */
public enum UsageCounter {

	ENTITLEMENT_CHECK_ALLOWED("entitlement_check.allowed"),

	ENTITLEMENT_CHECK_DENIED("entitlement_check.denied"),

	ENTITLEMENT_CHECK_ERROR("entitlement_check.error"),

	LIMIT_CHECK_WITHIN("limit_check.within"),

	LIMIT_CHECK_EXCEEDED("limit_check.exceeded"),

	LIMIT_CHECK_NOT_ALLOWED("limit_check.not_allowed"),

	LIMIT_CHECK_ERROR("limit_check.error"),

	USAGE_RECORDED_OK("usage_recorded.ok"),

	USAGE_RECORDED_LIMIT_EXCEEDED("usage_recorded.limit_exceeded"),

	USAGE_RECORDED_ERROR("usage_recorded.error"),

	USAGE_REDUCED_OK("usage_reduced.ok"),

	USAGE_REDUCED_ERROR("usage_reduced.error"),

	USAGE_READ_OK("usage_read.ok"),

	USAGE_READ_ERROR("usage_read.error"),

	PRODUCT_CREATED_OK("product_created.ok"),

	PRODUCT_CREATED_ERROR("product_created.error"),

	PRODUCT_REMOVED_OK("product_removed.ok"),

	SUBSCRIPTION_CREATED_OK("subscription_created.ok"),

	SUBSCRIPTION_CREATED_ERROR("subscription_created.error"),

	SUBSCRIPTION_STATUS_CHANGED_OK("subscription_status_changed.ok");

	private final String wireName;

	UsageCounter(String wireName) {
		this.wireName = wireName;
	}

	/**
	 * Returns the name of this counter in a usage report.
	 * @return the name used in the {@code counts} object of a report
	 */
	public String wireName() {
		return wireName;
	}

}
