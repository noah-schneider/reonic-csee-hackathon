package de.pitpath.sitevisit.exceptions.types;

import org.springframework.http.HttpStatus;

public class BadRequestException extends RootException {
    public BadRequestException(String message) {
        super(HttpStatus.BAD_REQUEST, message);
    }
}
