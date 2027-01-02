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

package io.terpomo.pmitz.limits.impl;

import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import io.terpomo.pmitz.core.Feature;
import io.terpomo.pmitz.core.Product;
import io.terpomo.pmitz.core.limits.LimitRule;
import io.terpomo.pmitz.core.limits.types.CountLimit;
import io.terpomo.pmitz.core.repository.product.ProductRepository;
import io.terpomo.pmitz.core.subjects.IndividualUser;
import io.terpomo.pmitz.core.subjects.UserGrouping;
import io.terpomo.pmitz.core.subscriptions.FeatureRef;
import io.terpomo.pmitz.limits.LimitRuleResolver;
import io.terpomo.pmitz.limits.LimitVerificationStrategy;
import io.terpomo.pmitz.limits.LimitVerificationStrategyResolver;
import io.terpomo.pmitz.limits.usage.repository.LimitTrackingContext;
import io.terpomo.pmitz.limits.usage.repository.UsageConflictException;
import io.terpomo.pmitz.limits.usage.repository.UsageRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatExceptionOfType;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LimitVerifierImplTests {

	@Mock
	LimitRuleResolver limitRuleResolver;

	@Mock
	UsageRepository usageRepo;

	@Mock
	LimitVerificationStrategy limitVerificationStrategy;

	@Mock
	LimitVerificationStrategyResolver limitVerificationStrategyResolver;

	@Mock
	ProductRepository productRepository;

	@Captor
	ArgumentCaptor<LimitTrackingContext> contextArgCaptor;

	@Captor
	ArgumentCaptor<LimitRule> limitRuleArgCaptor;

	Feature feature;
	FeatureRef featureRef;
	Product product;

	UserGrouping userGrouping = new IndividualUser("user001");

	LimitRule limitRule = new CountLimit("MAX_FILES", 10L);

	ZonedDateTime zonedDateTime;

	LimitVerifierImpl limitVerifier;

	@BeforeEach
	void init() {
		product = new Product("FILE_SHARING");
		feature = new Feature(product, "ADD_FILE", List.of(limitRule));
		product.setFeatures(List.of(feature));
		featureRef = new FeatureRef("FILE_SHARING", "ADD_FILE");

		lenient().when(productRepository.getProductById("FILE_SHARING")).thenReturn(Optional.of(product));

		limitVerifier = new LimitVerifierImpl(limitRuleResolver, limitVerificationStrategyResolver, usageRepo, productRepository);
	}

	@Test
	void recordUsageShouldCallLimitVerificationStrategyAndRepoUpdate() {
		initMocks();

		try (MockedStatic<ZonedDateTime> mockedLocalDateTime = mockStatic(ZonedDateTime.class)) {
			mockedLocalDateTime.when(ZonedDateTime::now).thenReturn(zonedDateTime);

			limitVerifier.recordFeatureUsage(featureRef, userGrouping, Collections.singletonMap("MAX_FILES", 2L));
		}

		verify(limitVerificationStrategy).recordFeatureUsage(contextArgCaptor.capture(), limitRuleArgCaptor.capture(), eq(2L));

		var capturedLimitRule = limitRuleArgCaptor.getValue();
		assertThat(capturedLimitRule).isEqualTo(limitRule);

		var capturedContext = contextArgCaptor.getValue();

		var searchCriteriaList = capturedContext.getSearchCriteria();
		assertThat(searchCriteriaList).hasSize(1);
		var searchCriteria = searchCriteriaList.get(0);
		assertThat(searchCriteria.limitId()).isEqualTo("MAX_FILES");
		assertThat(searchCriteria.windowStart()).isNull();
		assertThat(searchCriteria.windowEnd()).isNull();

		assertThat(capturedContext.getFeatureRef()).isEqualTo(featureRef);
		assertThat(capturedContext.getUserGrouping()).isEqualTo(userGrouping);

		verify(usageRepo).updateUsageRecords(capturedContext);
	}

	@Test
	void reduceFeatureUsageShouldCallLimitVerificationStrategyAndRepo() {
		initMocks();

		try (MockedStatic<ZonedDateTime> mockedLocalDateTime = mockStatic(ZonedDateTime.class)) {
			mockedLocalDateTime.when(ZonedDateTime::now).thenReturn(zonedDateTime);

			limitVerifier.reduceFeatureUsage(featureRef, userGrouping, Collections.singletonMap("MAX_FILES", 2L));
		}
		verify(limitVerificationStrategy).reduceFeatureUsage(contextArgCaptor.capture(), limitRuleArgCaptor.capture(), eq(2L));

		var capturedLimitRule = limitRuleArgCaptor.getValue();
		assertThat(capturedLimitRule).isEqualTo(limitRule);

		var capturedContext = contextArgCaptor.getValue();

		var searchCriteriaList = capturedContext.getSearchCriteria();
		assertThat(searchCriteriaList).hasSize(1);
		var searchCriteria = searchCriteriaList.get(0);
		assertThat(searchCriteria.limitId()).isEqualTo("MAX_FILES");
		assertThat(searchCriteria.windowStart()).isNull();
		assertThat(searchCriteria.windowEnd()).isNull();

		assertThat(capturedContext.getFeatureRef()).isEqualTo(featureRef);
		assertThat(capturedContext.getUserGrouping()).isEqualTo(userGrouping);

		verify(usageRepo).updateUsageRecords(capturedContext);
	}

	@Test
	void getLimitsRemainingUnitsShouldCallStrategyAndRepositoryLoadUsageData() {
		initMocks();
		when(limitVerificationStrategy.getRemainingUnits(any(), eq(limitRule))).thenReturn(2L);

		try (MockedStatic<ZonedDateTime> mockedLocalDateTime = mockStatic(ZonedDateTime.class)) {
			mockedLocalDateTime.when(ZonedDateTime::now).thenReturn(zonedDateTime);

			var remainingUnitsMap = limitVerifier.getLimitsRemainingUnits(featureRef, userGrouping);
			assertThat(remainingUnitsMap).hasSize(1);
			assertThat(remainingUnitsMap).containsEntry(limitRule.getId(), 2L);
		}
		verify(usageRepo).loadUsageData(contextArgCaptor.capture());

		var capturedContext = contextArgCaptor.getValue();

		verify(limitVerificationStrategy).getRemainingUnits(capturedContext, limitRule);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void isWithinLimitsShouldCallStrategyAndRepositoryLoadUsageData(boolean expectedResult) {
		initMocks();
		long requiredAdditionalUnits = 3L;
		when(limitVerificationStrategy.isWithinLimits(any(), eq(limitRule), eq(requiredAdditionalUnits))).thenReturn(expectedResult);

		try (MockedStatic<ZonedDateTime> mockedLocalDateTime = mockStatic(ZonedDateTime.class)) {
			mockedLocalDateTime.when(ZonedDateTime::now).thenReturn(zonedDateTime);

			var isWithinLimits = limitVerifier.isWithinLimits(featureRef, userGrouping, Collections.singletonMap(limitRule.getId(), requiredAdditionalUnits));
			assertThat(isWithinLimits).isEqualTo(expectedResult);
		}
		verify(usageRepo).loadUsageData(contextArgCaptor.capture());

		var capturedContext = contextArgCaptor.getValue();

		verify(limitVerificationStrategy).isWithinLimits(capturedContext, limitRule, requiredAdditionalUnits);
	}

	@ParameterizedTest
	@NullAndEmptySource
	void recordUsageWhenAdditionalUnitsEmptyShouldThrowException(Map<String, Long> additionalUnits) {

		assertThatExceptionOfType(IllegalArgumentException.class).isThrownBy(() -> limitVerifier.recordFeatureUsage(featureRef, userGrouping, additionalUnits));

	}

	@Test
	void recordUsageWhenAdditionalUnitsNegativeShouldThrowException() {

		var additionalUnits = Collections.singletonMap("MAX_FILES", -1L);
		assertThatExceptionOfType(IllegalArgumentException.class).isThrownBy(() -> limitVerifier.recordFeatureUsage(featureRef, userGrouping, additionalUnits));

	}

	@ParameterizedTest
	@NullAndEmptySource
	void reduceUsageWhenReducedUnitsEmptyShouldThrowException(Map<String, Long> additionalUnits) {

		assertThatExceptionOfType(IllegalArgumentException.class).isThrownBy(() -> limitVerifier.reduceFeatureUsage(featureRef, userGrouping, additionalUnits));

	}

	@Test
	void reduceUsageWhenReducedlUnitsNegativeShouldThrowException() {

		var additionalUnits = Collections.singletonMap("MAX_FILES", -1L);
		assertThatExceptionOfType(IllegalArgumentException.class).isThrownBy(() -> limitVerifier.reduceFeatureUsage(featureRef, userGrouping, additionalUnits));

	}

	@Test
	void recordUsageShouldReloadUsageAndRetryWhenConflict() {
		initRetryMocks();
		doThrow(new UsageConflictException("conflict")).doNothing().when(usageRepo).updateUsageRecords(any());

		limitVerifier.recordFeatureUsage(featureRef, userGrouping, Collections.singletonMap("MAX_FILES", 2L));

		verify(usageRepo, times(2)).loadUsageData(contextArgCaptor.capture());
		assertThat(contextArgCaptor.getAllValues().get(0)).isNotSameAs(contextArgCaptor.getAllValues().get(1));
		verify(limitVerificationStrategy, times(2)).recordFeatureUsage(any(), eq(limitRule), eq(2L));
		verify(usageRepo, times(2)).updateUsageRecords(any());
	}

	@Test
	void recordUsageShouldThrowConflictWhenAllAttemptsFail() {
		initRetryMocks();
		doThrow(new UsageConflictException("conflict")).when(usageRepo).updateUsageRecords(any());
		var units = Collections.singletonMap("MAX_FILES", 2L);

		assertThatExceptionOfType(UsageConflictException.class)
				.isThrownBy(() -> limitVerifier.recordFeatureUsage(featureRef, userGrouping, units));
	}

	private void initRetryMocks() {
		when(limitRuleResolver.resolveLimitRule(product, featureRef, "MAX_FILES", userGrouping)).thenReturn(Optional.of(limitRule));
		when(limitVerificationStrategyResolver.resolveLimitVerificationStrategy(limitRule)).thenReturn(limitVerificationStrategy);
	}

	private void initMocks() {
		when(limitRuleResolver.resolveLimitRule(product, featureRef, "MAX_FILES", userGrouping))
				.thenReturn(Optional.of(limitRule));

		when(limitVerificationStrategyResolver.resolveLimitVerificationStrategy(limitRule))
				.thenReturn(limitVerificationStrategy);

		String instantExpected = "2022-03-14T09:33:52Z";
		zonedDateTime = ZonedDateTime.parse(instantExpected);

		when(limitVerificationStrategy.getWindowStart(limitRule, zonedDateTime)).thenReturn(Optional.empty());
	}

}
