package com.lifetrenz.darp.web;

import com.lifetrenz.darp.archive.PreviewTimeoutException;
import com.lifetrenz.darp.catalog.SourceTimeoutException;
import com.lifetrenz.darp.catalog.SourceUnavailableException;
import com.lifetrenz.darp.org.ConflictException;
import com.lifetrenz.darp.org.OrgSyncFailedException;
import com.lifetrenz.darp.org.UnprocessableException;
import com.lifetrenz.darp.registry.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** RFC 7807 problem details for every error; unexpected errors never echo exception text. */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(NotFoundException.class)
    ProblemDetail notFound(NotFoundException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
        p.setTitle("Not Found");
        return p;
    }

    @ExceptionHandler(ConflictException.class)
    ProblemDetail conflict(ConflictException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        p.setTitle("Conflict");
        return p;
    }

    @ExceptionHandler(UnprocessableException.class)
    ProblemDetail unprocessable(UnprocessableException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
        p.setTitle("Unprocessable Entity");
        return p;
    }

    @ExceptionHandler(OrgSyncFailedException.class)
    ProblemDetail syncFailed(OrgSyncFailedException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
        p.setTitle("Org sync failed");
        p.setProperty("runId", e.runId());
        return p;
    }

    @ExceptionHandler(SourceUnavailableException.class)
    ProblemDetail sourceUnavailable(SourceUnavailableException e) {
        LOG.warn("Source read failed ({})", e.getCause() == null ? "unknown" : e.getCause().getClass().getName());
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
        p.setTitle("Source unavailable");
        return p;
    }

    @ExceptionHandler(PreviewTimeoutException.class)
    ProblemDetail previewTimeout(PreviewTimeoutException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
        p.setTitle("Preview timed out");
        return p;
    }

    @ExceptionHandler(SourceTimeoutException.class)
    ProblemDetail sourceTimeout(SourceTimeoutException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
        p.setTitle("Source read timed out");
        return p;
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e) {
        // the exception goes to the log with its stack trace; the request body never does
        LOG.error("Unhandled error ({})", e.getClass().getName(), e);
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected server error");
        p.setTitle("Internal Server Error");
        return p;
    }
}
