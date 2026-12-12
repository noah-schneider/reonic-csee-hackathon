package de.pitpath.sitevisit.requests;

import jakarta.validation.constraints.Size;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Preserve building suffixes, alphanumeric postal codes and leading zeros. */
public record SiteAddress(@Size(max = 200) String street, @Size(max = 40) String number,
                          @Size(max = 32) String postcode, @Size(max = 140) String city,
                          @Size(max = 80) String country) {
    public SiteAddress {
        street = clean(street);
        number = clean(number);
        postcode = clean(postcode);
        city = clean(city);
        country = clean(country);
    }

    private static String clean(String value) {
        return value == null ? "" : value.strip();
    }

    public String formatted() {
        return Stream.of((street + " " + number).strip(), (postcode + " " + city).strip(), country)
                .filter(s -> !s.isEmpty()).collect(Collectors.joining(", "));
    }
}
