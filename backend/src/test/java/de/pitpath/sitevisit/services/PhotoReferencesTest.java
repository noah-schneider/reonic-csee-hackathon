package de.pitpath.sitevisit.services;

import static org.assertj.core.api.Assertions.assertThat;

import de.pitpath.sitevisit.services.PhotoReferences.Candidate;
import java.util.List;
import org.junit.jupiter.api.Test;

class PhotoReferencesTest {
    private final Candidate meter = new Candidate("meter.jpg", "electricity_meter");
    private final Candidate roof = new Candidate("roof.jpg", "roof_overview");

    @Test
    void contextAloneNeverAttachesARecording() {
        var photos = List.of(meter, roof);
        assertThat(PhotoReferences.match("The installers arrive at noon.", "meter.jpg", photos)).isNull();
        assertThat(PhotoReferences.match("The roof needs a closer look.", "meter.jpg", photos)).isNull();
        assertThat(PhotoReferences.match("In this picture, look on the left.", "meter.jpg", photos)).isEqualTo("meter.jpg");
        assertThat(PhotoReferences.match("Auf diesem Foto sieht man das Display.", "meter.jpg", photos)).isEqualTo("meter.jpg");
        assertThat(PhotoReferences.match("This photo shows a label.", null, photos)).isNull();
        assertThat(PhotoReferences.match("Use roof.jpg for planning.", "meter.jpg", photos)).isEqualTo("roof.jpg");
    }

    @Test
    void onlyUnambiguousSubjectsCanBeLinkedWithoutContext() {
        var photos = List.of(meter, roof);
        assertThat(PhotoReferences.match("Look at the meter photo.", null, photos)).isEqualTo("meter.jpg");
        assertThat(PhotoReferences.match("Das Foto vom Dach.", null, photos)).isEqualTo("roof.jpg");
        assertThat(PhotoReferences.match("Use the meter photo.", null,
                List.of(meter, new Candidate("second.jpg","electricity_meter")))).isNull();
        assertThat(PhotoReferences.match("Compare meter.jpg and roof.jpg.", "meter.jpg", photos)).isNull();
    }
}
