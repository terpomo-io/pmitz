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


package io.terpomo.pmitz.all.usagesharing;

import java.util.List;
import java.util.Optional;

import io.terpomo.pmitz.core.Feature;
import io.terpomo.pmitz.core.Plan;
import io.terpomo.pmitz.core.Product;
import io.terpomo.pmitz.core.repository.product.ProductRepository;
import io.terpomo.pmitz.usagesharing.UsageCounter;

/**
 * A {@link ProductRepository} that counts products being added and removed, and
 * otherwise behaves exactly like the repository it wraps.
 *
 * @author Terpomo Software
 */
final class CountingProductRepository implements ProductRepository {

	private final ProductRepository delegate;

	private final CountingScope scope;

	CountingProductRepository(ProductRepository delegate, CountingScope scope) {
		this.delegate = delegate;
		this.scope = scope;
	}

	@Override
	public List<String> getProductIds() {
		return delegate.getProductIds();
	}

	@Override
	public Optional<Product> getProductById(String productId) {
		return delegate.getProductById(productId);
	}

	@Override
	public void addProduct(Product product) {
		scope.run(() -> delegate.addProduct(product), UsageCounter.PRODUCT_CREATED_OK,
				ex -> UsageCounter.PRODUCT_CREATED_ERROR);
	}

	@Override
	public void removeProduct(Product product) {
		scope.run(() -> delegate.removeProduct(product), UsageCounter.PRODUCT_REMOVED_OK, ex -> null);
	}

	@Override
	public List<Feature> getFeatures(Product product) {
		return delegate.getFeatures(product);
	}

	@Override
	public void addFeature(Feature feature) {
		delegate.addFeature(feature);
	}

	@Override
	public void updateFeature(Feature feature) {
		delegate.updateFeature(feature);
	}

	@Override
	public void removeFeature(Feature feature) {
		delegate.removeFeature(feature);
	}

	@Override
	public List<Plan> getPlans(Product product) {
		return delegate.getPlans(product);
	}

	@Override
	public void addPlan(Plan plan) {
		delegate.addPlan(plan);
	}

	@Override
	public void updatePlan(Plan plan) {
		delegate.updatePlan(plan);
	}

	@Override
	public void removePlan(Plan plan) {
		delegate.removePlan(plan);
	}

	@Override
	public boolean isFeatureIncluded(Plan plan, Feature feature) {
		return delegate.isFeatureIncluded(plan, feature);
	}

}
