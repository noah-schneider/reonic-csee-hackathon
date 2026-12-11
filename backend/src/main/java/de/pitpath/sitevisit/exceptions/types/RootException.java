package de.pitpath.sitevisit.exceptions.types;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public class RootException extends RuntimeException {
    private final HttpStatus status;

    public RootException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public RootException(HttpStatus status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }
}
