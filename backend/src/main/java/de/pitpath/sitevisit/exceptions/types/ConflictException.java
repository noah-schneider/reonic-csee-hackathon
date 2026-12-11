package de.pitpath.sitevisit.exceptions.types;

import org.springframework.http.HttpStatus;

public class ConflictException extends RootException {
    public ConflictException(String message) {
        super(HttpStatus.CONFLICT, message);
    }
}
