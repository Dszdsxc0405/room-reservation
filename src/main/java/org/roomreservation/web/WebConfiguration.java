package org.roomreservation.web;

import java.util.Map;
import java.util.NoSuchElementException;
import org.roomreservation.platform.DailyRoomCodeUnavailableException;
import org.roomreservation.platform.UserAccounts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "room-reservation.integration.enabled", havingValue = "true")
class WebConfiguration {
    @Bean
    FilterRegistrationBean<BasicAuthFilter> basicAuthFilter(UserAccounts accounts) {
        var registration = new FilterRegistrationBean<>(new BasicAuthFilter(accounts));
        registration.addUrlPatterns("/api/*");
        return registration;
    }

    /** Stable error codes; internal exception details stay in the log (contract 16, section 1). */
    @RestControllerAdvice
    @ConditionalOnProperty(name = "room-reservation.integration.enabled", havingValue = "true")
    static class ApiErrors {
        private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

        @ExceptionHandler(SecurityException.class)
        ResponseEntity<Map<String, String>> forbidden(SecurityException e) {
            return error(HttpStatus.FORBIDDEN, "PERMISSION_DENIED", e);
        }

        @ExceptionHandler(NoSuchElementException.class)
        ResponseEntity<Map<String, String>> notFound(NoSuchElementException e) {
            return error(HttpStatus.NOT_FOUND, "NOT_FOUND", e);
        }

        @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class,
                MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
        ResponseEntity<Map<String, String>> invalid(Exception e) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", e);
        }

        @ExceptionHandler({IllegalStateException.class, DataIntegrityViolationException.class})
        ResponseEntity<Map<String, String>> conflict(RuntimeException e) {
            return error(HttpStatus.CONFLICT, "CONFLICT", e);
        }

        @ExceptionHandler(DailyRoomCodeUnavailableException.class)
        ResponseEntity<Map<String, String>> unavailableCode() {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "code", "ROOM_CODE_UNAVAILABLE", "message", "教室编码暂不可用，请联系管理员或稍后重试"));
        }

        @ExceptionHandler(CannotAcquireLockException.class)
        ResponseEntity<Map<String, String>> retryable(CannotAcquireLockException e) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "RETRYABLE_FAILURE", e);
        }

        private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code, Exception e) {
            LOG.debug("API {} {}", code, e.toString());
            String message = e instanceof DataIntegrityViolationException ? "Conflicting change" : e.getMessage();
            return ResponseEntity.status(status).body(Map.of("code", code, "message", message == null ? code : message));
        }
    }
}
