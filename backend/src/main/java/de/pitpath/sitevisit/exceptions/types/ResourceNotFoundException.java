package de.pitpath.sitevisit.exceptions.types;

import org.springframework.http.HttpStatus;

public class ResourceNotFoundException extends RootException {
    public ResourceNotFoundException(String message) {
        super(HttpStatus.NOT_FOUND, message);
    }
}
