package de.pitpath.sitevisit.services;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CustomerGreetingTest {

    @Test
    void addressesTheCustomerFormallyAndNeverByFirstName() {
        assertThat(CustomerGreeting.of("Frau Anna Schneider", true)).isEqualTo("Guten Tag Frau Schneider");
        assertThat(CustomerGreeting.of("Herr Dr. Jörg Weiß", true)).isEqualTo("Guten Tag Herr Dr. Weiß");
        assertThat(CustomerGreeting.of("herr müller", true)).isEqualTo("Guten Tag Herr müller");
        assertThat(CustomerGreeting.of("Familie Müller", true)).isEqualTo("Guten Tag Familie Müller");
        assertThat(CustomerGreeting.of("Mrs. Lang", true)).isEqualTo("Guten Tag Frau Lang");
        // Without Frau or Herr, a name says nothing about how to address the customer.
        assertThat(CustomerGreeting.of("Anna Schneider", true)).isEqualTo("Guten Tag");
        assertThat(CustomerGreeting.of("Schneider", true)).isEqualTo("Guten Tag");
        assertThat(CustomerGreeting.of("Frau", true)).isEqualTo("Guten Tag");
        assertThat(CustomerGreeting.of(null, true)).isEqualTo("Guten Tag");
        assertThat(CustomerGreeting.of("Herr Anna Schneider", false)).isEqualTo("Hello Mr Schneider");
        assertThat(CustomerGreeting.of("Frau Schneider", false)).isEqualTo("Hello Ms Schneider");
        assertThat(CustomerGreeting.of("Familie Müller", false)).isEqualTo("Hello");
        assertThat(CustomerGreeting.of("Pia Lang", false)).isEqualTo("Hello");
    }
}
