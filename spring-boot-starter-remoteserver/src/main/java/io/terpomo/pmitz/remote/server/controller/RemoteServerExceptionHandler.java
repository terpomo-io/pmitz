/*
 * Copyright 2026 the original author or authors.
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

package io.terpomo.pmitz.remote.server.controller;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import io.terpomo.pmitz.core.exception.FeatureNotAllowedException;

/**
 * Converts the exceptions thrown by the Pmitz controllers to problem details (RFC 9457).
 * Limited to these controllers, so that the error handling of the host application is not affected.
 *
 * @author Terpomo Software
 */
@RestControllerAdvice(assignableTypes = {UserGroupingController.class, SubscriptionController.class, ProductController.class})
public class RemoteServerExceptionHandler extends ResponseEntityExceptionHandler {

	@ExceptionHandler(IllegalArgumentException.class)
	public ProblemDetail handleInvalidRequest(IllegalArgumentException exception) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, exception.getMessage());
	}

	@ExceptionHandler(FeatureNotAllowedException.class)
	public ProblemDetail handleFeatureNotAllowed(FeatureNotAllowedException exception) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, exception.getMessage());
	}

	@ExceptionHandler(Exception.class)
	public ProblemDetail handleUnexpectedError(Exception exception) {
		// The message may contain internal details (SQL, table names...) : log it, but don't return it
		String errorId = UUID.randomUUID().toString();
		logger.error("Unexpected error, errorId " + errorId, exception);

		ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
				"Unexpected error. See server logs for errorId " + errorId);
		problemDetail.setProperty("errorId", errorId);
		return problemDetail;
	}
}
