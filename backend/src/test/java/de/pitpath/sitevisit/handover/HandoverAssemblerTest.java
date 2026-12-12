package de.pitpath.sitevisit.handover;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.handover.HandoverModels.*;
import de.pitpath.sitevisit.pipeline.PipelineModels.OcrReading;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.pipeline.PipelineModels.TranscriptSegment;
import de.pitpath.sitevisit.requests.VisitDetails;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;

class HandoverAssemblerTest {

    static final ObjectMapper MAPPER = new ObjectMapper();
    static final ChecklistEngine ENGINE = new ChecklistEngine();

    // Checklist field ids from datasets/checklist/checklist.example.en.json
    static final String PV_SIZE = "6c27d96c-a094-4a04-a792-66b929c22029";
    static final String PV_SIZE_7_10 = "20008972-5d23-4df1-8f6b-8f0933b4e24c";
    static final String TILE = "d9a11fbf-48f0-41ce-a06a-4ff3ad12a64b";
    static final String ROOF_PITCH = "faf31360-166e-49e0-b2e1-0448c2138fc5";
    static final String OWNERSHIP = "f2e029d6-2700-460b-b79b-1c1789c52e39";
    static final String OWNER_RESIDENT = "bb8e651a-8ac4-492d-8c14-71aaee98c515";
    static final String EXISTING_PV = "0c08e347-ba0f-481b-875a-622e45450818";
    static final String EXISTING_PV_YES = "3ce3e0ff-d955-4e79-ab40-d9734e8a7678";
    static final String DOB_PV = "04111cdb-40ae-4417-a193-33ded8e28e7d";
    static final String METER_PV = "02312763-1094-45f4-89a8-7df62a843f2e";
    static final String METER_PHOTO = "2541a74d-d6fb-4c29-b866-1a159bdac688";
    static final String METER_PHOTO_PART = "99f5a523-c637-4204-a0f9-2b7cf5a1cb3f";
    static final String ROOF_PHOTOS = "1aa2942f-cf3c-4dbc-bd41-354d75390a11";
    static final String ROOF_PART = "842e9534-7f80-452a-b4af-4f8159b44e9a";
    static final String CABINET_PHOTOS = "9b1143a1-f60c-4c6a-8344-c20a9f6817ee";
    static final String CABINET_PART = "fc1b7bf0-dd6a-4ac6-9c5e-d78966699ce5";
    static final String HEATING_NOTES = "f2efc498-c270-4a19-8943-9f390c5c98c6";
    static final String PASSAGE = "4de79312-09c1-4786-af04-56ff91d32a12";

    static Checklist template() throws Exception {
        return MAPPER.readValue(Files.readString(Path.of("../datasets/checklist/checklist.example.en.json")), Checklist.class);
    }

    static HandoverAssembler assembler() {
        return new HandoverAssembler(ENGINE, PaperworkRules.load(MAPPER));
    }

    static FilledItem said(Object value, int segment) {
        return new FilledItem(value, FillStatus.FILLED, 0.9, List.of(Evidence.transcript(segment, "quote")), null);
    }

    static FilledItem seen(Object value, String file) {
        return new FilledItem(value, FillStatus.FILLED, 0.9, List.of(Evidence.photo(file)), null);
    }

    static List<TranscriptSegment> transcript() {
        return List.of(
                new TranscriptSegment(0, "Speaker 1", "Hi, I'm Anna from Sonnenwerk."),
                new TranscriptSegment(5, "Speaker 2", "We'd like about 7-10 kWp. I'm the owner and I live here."),
                new TranscriptSegment(10, "Speaker 1", "We'll send you the offer by Friday, and the battery is included."),
                new TranscriptSegment(15, "Speaker 1", "I'll take a quick photo of the meter."),
                new TranscriptSegment(20, "Speaker 2", "I'll move the bikes out of the cellar before you come."),
                new TranscriptSegment(25, "Speaker 1", "The roof is a beaver tail roof, about 40 degrees."),
                new TranscriptSegment(30, "Speaker 2", "There's an old gas boiler from 2004."));
    }

    static VisitDetails details(String scope) {
        return new VisitDetails(scope, "10:00", "11:30",
                Map.of("Speaker 1", "Anna Becker, consultant from Sonnenwerk", "Speaker 2", "Homeowner Jürgen Müller"));
    }

    static PhotoObservation observation(String file, List<OcrReading> readings, boolean usable) {
        return new PhotoObservation(file, null, usable, true, false, null, List.of(), "meter", List.of(), "summary",
                List.of(), readings, List.of(), false, 0.9, null);
    }

    static HandoverInput input(String scope, Map<String, FilledItem> items, List<ChecklistFlag> flags,
                               List<HandoverInput.Photo> photos) throws Exception {
        return new HandoverInput(UUID.randomUUID(), "PV - Müller", "Jürgen Müller", "Lindenstraße 4, 80331 München",
                LocalDate.of(2026, 12, 11), details(scope), template(), new FilledChecklist(items, flags), photos,
                transcript(), Map.of(), List.of(), List.of(), List.of(), null, Set.of(), Set.of(),
                Instant.parse("2026-12-12T10:00:00Z"));
    }

    static Map<String, FilledItem> baseItems() {
        Map<String, FilledItem> items = new LinkedHashMap<>();
        items.put(PV_SIZE, said(PV_SIZE_7_10, 1));
        items.put(OWNERSHIP, said(OWNER_RESIDENT, 1));
        items.put(ROOF_PITCH, said("40 degrees", 5));
        items.put(PASSAGE, said("80 cm through the side gate", 4));
        items.put(TILE, seen("1b6d6905-c58b-4505-88e7-330c4eeaa753", "roof.jpg"));
        items.put(METER_PV, seen("1EMH0012345678", "meter.jpg"));
        items.put(METER_PHOTO, seen(Map.of(METER_PHOTO_PART, List.of("meter.jpg")), "meter.jpg"));
        items.put(ROOF_PHOTOS, seen(Map.of(ROOF_PART, List.of("roof.jpg")), "roof.jpg"));
        items.put(CABINET_PHOTOS, seen(Map.of(CABINET_PART, List.of("cabinet.jpg")), "cabinet.jpg"));
        items.put(EXISTING_PV, new FilledItem(EXISTING_PV_YES, FillStatus.CONFLICT, 0.5,
                List.of(Evidence.transcript(1, "no PV"), Evidence.photo("balcony.jpg")),
                "Homeowner says no PV, but the photo shows a balcony module."));
        return items;
    }

    static List<HandoverInput.Photo> photos(PhotoObservation meter) {
        return List.of(
                new HandoverInput.Photo(UUID.randomUUID(), "balcony.jpg", null),
                new HandoverInput.Photo(UUID.randomUUID(), "cabinet.jpg", null),
                new HandoverInput.Photo(UUID.randomUUID(), "meter.jpg", meter),
                new HandoverInput.Photo(UUID.randomUUID(), "roof.jpg", null),
                new HandoverInput.Photo(UUID.randomUUID(), "blurry.jpg", observation("blurry.jpg", List.of(), false)));
    }

    static Handover pvHandover() throws Exception {
        return assembler().assemble(input("pv", baseItems(),
                List.of(new ChecklistFlag("high", "Meter cabinet probably needs replacing.")), photos(null)));
    }

    static Fact fact(Handover h, String label) {
        return h.facts().stream().flatMap(g -> g.facts().stream()).filter(f -> f.label().equals(label)).findFirst()
                .orElseThrow(() -> new AssertionError("No fact " + label));
    }

    static PaperworkEntry entry(Handover h, String id) {
        return h.paperwork().blocks().stream().flatMap(b -> b.groups().stream()).flatMap(g -> g.entries().stream())
                .filter(e -> e.id().equals(id)).findFirst().orElseThrow(() -> new AssertionError("No entry " + id));
    }

    @Test
    void headerCarriesCustomerAppointmentConsultantAndScope() throws Exception {
        Header header = pvHandover().header();
        assertThat(header.customerName()).isEqualTo("Jürgen Müller");
        assertThat(header.start()).isEqualTo("10:00");
        assertThat(header.consultant()).isEqualTo("Anna Becker, consultant from Sonnenwerk");
        assertThat(header.pv()).isTrue();
        assertThat(header.heatPump()).isFalse();
        assertThat(header.completionPercent()).isBetween(0, 99);
    }

    @Test
    void marksValuesOnlySaidByTheCustomer() throws Exception {
        Handover h = pvHandover();
        assertThat(fact(h, "PV size wish").value()).isEqualTo("7-10 kWp");
        // A wish is the customer's to state, never a "reported by customer" check. Same for personal details.
        assertThat(fact(h, "PV size wish").reportedByCustomer()).isFalse();
        assertThat(fact(h, "PV size wish").origin()).isEqualTo(Origin.CONVERSATION);
        assertThat(fact(h, "Ownership").reportedByCustomer()).isFalse();
        // A measurable fact the customer only said is marked, like in the app.
        assertThat(h.access()).filteredOn(f -> f.label().equals("Narrowest passage")).singleElement()
                .satisfies(f -> assertThat(f.reportedByCustomer()).isTrue());
        // A photo beats the conversation.
        assertThat(fact(h, "Tile type").origin()).isEqualTo(Origin.PHOTO);
        assertThat(fact(h, "Tile type").value()).isEqualTo("Beaver tail");
        // Said by the consultant, so not "reported by customer".
        assertThat(fact(h, "Roof pitch").origin()).isEqualTo(Origin.CONSULTANT);
    }

    @Test
    void listsFlagsAndConflictsHighestFirst() throws Exception {
        List<Risk> risks = pvHandover().risks();
        assertThat(risks.getFirst().level()).isEqualTo("high");
        assertThat(risks).anySatisfy(r -> {
            assertThat(r.kind()).isEqualTo("conflict");
            assertThat(r.detail()).contains("balcony module");
            assertThat(r.photo()).isEqualTo("balcony.jpg");
        });
    }

    @Test
    void quotesPromisesFromBothSidesAndSkipsSmallTalk() throws Exception {
        List<Promise> promises = pvHandover().promises();
        assertThat(promises).extracting(Promise::text).containsExactly(
                "We'll send you the offer by Friday, and the battery is included.",
                "I'll move the bikes out of the cellar before you come.");
        assertThat(promises).extracting(Promise::by).containsExactly(Owner.CONSULTANT, Owner.CUSTOMER);
    }

    @Test
    void openPointsSayWhoDelivers() throws Exception {
        List<OpenPoint> points = pvHandover().openPoints();
        assertThat(points).anySatisfy(p -> {
            assertThat(p.title()).isEqualTo("Date of birth");
            assertThat(p.owner()).isEqualTo(Owner.CUSTOMER);
        });
        assertThat(points).anySatisfy(p -> assertThat(p.owner()).isEqualTo(Owner.CONSULTANT));
        // Heat pump fields are out of scope for a PV visit.
        assertThat(points).noneSatisfy(p -> assertThat(p.itemId()).isEqualTo(HEATING_NOTES));
    }

    @Test
    void picksRiskEvidenceFirstThenOnePhotoPerSubjectAndSkipsUnusablePhotos() throws Exception {
        List<KeyPhoto> photos = pvHandover().photos();
        assertThat(photos).extracting(KeyPhoto::filename).startsWith("balcony.jpg");
        assertThat(photos).extracting(KeyPhoto::filename).contains("roof.jpg", "cabinet.jpg", "meter.jpg")
                .doesNotContain("blurry.jpg").doesNotHaveDuplicates();
        assertThat(photos.size()).isBetween(4, HandoverAssembler.MAX_PHOTOS);
    }

    @Test
    void optionalSectionsStayEmptyWithoutProviders() throws Exception {
        Handover h = pvHandover();
        assertThat(h.floorPlans()).isEmpty();
        assertThat(h.offers()).isEmpty();
        assertThat(h.funding()).isNull();
        String html = HandoverHtmlTest.web(h);
        assertThat(html).doesNotContain("Floor plan").doesNotContain("Offers the customer").doesNotContain("Funding</h2>");
    }

    @Test
    void gridRegistrationPrefillsKnownFieldsAndNeverGuessesMissingOnes() throws Exception {
        Handover h = pvHandover();
        assertThat(entry(h, "grid-name").status()).isEqualTo(EntryStatus.DONE);
        assertThat(entry(h, "grid-meter").value()).isEqualTo("1EMH0012345678");
        assertThat(entry(h, "grid-meter").status()).isEqualTo(EntryStatus.DONE);
        // Not said, not photographed: missing, with no value.
        PaperworkEntry dob = entry(h, "grid-dob");
        assertThat(dob.status()).isEqualTo(EntryStatus.MISSING);
        assertThat(dob.value()).isNull();
        PaperworkEntry fuse = entry(h, "grid-fuse");
        assertThat(fuse.status()).isEqualTo(EntryStatus.MISSING);
        assertThat(fuse.value()).isNull();
        // Meter photo without a legible reading: point to the photo, do not invent a number.
        PaperworkEntry reading = entry(h, "grid-180");
        assertThat(reading.status()).isEqualTo(EntryStatus.CHECK);
        assertThat(reading.value()).isNull();
        assertThat(reading.detail()).contains("meter.jpg");
        // The size wish is not final, but it is a wish, not a customer-reported measurement.
        assertThat(entry(h, "grid-pv").status()).isEqualTo(EntryStatus.CHECK);
        assertThat(entry(h, "grid-pv").reportedByCustomer()).isFalse();
        // An open conflict is never shown as done.
        assertThat(entry(h, "mastr-existing").status()).isEqualTo(EntryStatus.CHECK);
    }

    @Test
    void usesLegibleMeterReadingsAndQuotedFuseRatings() throws Exception {
        PhotoObservation meter = observation("meter.jpg",
                List.of(new OcrReading("Meter reading 1.8.0", "012345.6 kWh", true, 0.95),
                        new OcrReading("Main fuse", "35 A", false, 0.4)), true);
        Handover h = assembler().assemble(input("pv", baseItems(), List.of(), photos(meter)));
        assertThat(entry(h, "grid-180").value()).isEqualTo("012345.6 kWh");
        assertThat(entry(h, "grid-180").status()).isEqualTo(EntryStatus.DONE);
        // An illegible reading is ignored.
        assertThat(entry(h, "grid-fuse").status()).isEqualTo(EntryStatus.MISSING);

        List<TranscriptSegment> withFuse = new ArrayList<>(transcript());
        withFuse.add(new TranscriptSegment(40, "Speaker 2", "The main fuse is 50 A, I checked."));
        HandoverInput in = input("pv", baseItems(), List.of(), photos(null));
        Handover said = assembler().assemble(new HandoverInput(in.visitId(), in.title(), in.customerName(), in.address(),
                in.visitDate(), in.details(), in.checklist(), in.filled(), in.photos(), withFuse, Map.of(), List.of(),
                List.of(), List.of(), null, Set.of(), Set.of(), in.now()));
        PaperworkEntry fuse = entry(said, "grid-fuse");
        assertThat(fuse.value()).isEqualTo("50 A");
        assertThat(fuse.status()).isEqualTo(EntryStatus.CHECK);
        assertThat(fuse.reportedByCustomer()).isTrue();
    }

    @Test
    void scopeDecidesWhichPaperworkApplies() throws Exception {
        Handover pv = pvHandover();
        assertThat(pv.paperwork().blocks()).extracting(PaperworkBlock::id).containsExactly("grid", "mastr");

        Handover hp = assembler().assemble(input("hp", baseItems(), List.of(), photos(null)));
        assertThat(hp.paperwork().blocks()).extracting(PaperworkBlock::id).containsExactly("kfw458", "grid");
        assertThat(entry(hp, "kfw-owner").status()).isEqualTo(EntryStatus.DONE);
        assertThat(entry(hp, "kfw-bza").status()).isEqualTo(EntryStatus.MISSING);
        assertThat(hp.paperwork().customerMessage()).contains("Meine KfW", "Grundbuchauszug", "Ihr Geburtsdatum")
                .startsWith("Guten Tag, vielen Dank für den Termin.").doesNotContain("Jürgen");

        Handover both = assembler().assemble(input("both", baseItems(), List.of(), photos(null)));
        assertThat(both.paperwork().blocks()).extracting(PaperworkBlock::id).containsExactly("kfw458", "grid", "mastr");
    }

    @Test
    void customerMessageOnlyAsksForWhatIsMissing() throws Exception {
        Map<String, FilledItem> items = baseItems();
        items.put(DOB_PV, said("01.02.1970", 1));
        Handover h = assembler().assemble(input("pv", items, List.of(), photos(null)));
        assertThat(h.paperwork().customerMessage()).doesNotContain("Geburtsdatum").doesNotContain("KfW")
                .contains("Vollmacht");
    }

    @Test
    void rulesCarryDateSourcesAndFinalCheckNotice() {
        PaperworkRules rules = PaperworkRules.load(MAPPER);
        assertThat(rules.asOf()).isNotBlank();
        assertThat(rules.needsFinalCheck()).isTrue();
        assertThat(rules.blocks()).allSatisfy(b -> assertThat(b.sources()).isNotEmpty()
                .allSatisfy(s -> assertThat(s.url()).startsWith("https://")));
    }

    @Test
    void everyReferencedFieldExistsInTheTemplate() throws Exception {
        Set<String> ids = new HashSet<>();
        for (IndexedItem i : ENGINE.indexAllItems(template())) {
            ids.add(i.item().id());
            i.item().safeParts().forEach(p -> ids.add(p.id()));
        }
        assertThat(ids).containsAll(HandoverAssembler.referencedItemIds());
        String rules = Files.readString(Path.of("src/main/resources/handover/paperwork-rules.json"));
        var matcher = java.util.regex.Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matcher(rules);
        while (matcher.find()) assertThat(ids).contains(matcher.group());
    }

    @Test
    void shareTextsCarryTheLinkAndEncodeForWhatsAppAndEmail() throws Exception {
        Handover h = pvHandover();
        HandoverShareTexts texts = HandoverShareTexts.of(h, "https://api.example.com/handover/abc");
        assertThat(texts.pdfUrl()).isEqualTo("https://api.example.com/handover/abc.pdf");
        assertThat(texts.whatsapp()).contains("Jürgen Müller", "https://api.example.com/handover/abc");
        assertThat(texts.whatsappUrl()).startsWith("https://wa.me/?text=").doesNotContain(" ").doesNotContain("+");
        assertThat(texts.mailto()).startsWith("mailto:?subject=").contains("&body=").doesNotContain(" ");
        assertThat(texts.customerDocuments()).isEqualTo(h.paperwork().customerMessage());
    }

    @Test
    void anOperatorCheckOrAStaffStatementClearsTheMarkerLikeInTheApp() throws Exception {
        HandoverInput in = input("pv", baseItems(), List.of(), photos(null));
        Handover checked = assembler().assemble(new HandoverInput(in.visitId(), in.title(), in.customerName(),
                in.address(), in.visitDate(), in.details(), in.checklist(), in.filled(), in.photos(), in.transcript(),
                Map.of(), List.of(), List.of(), List.of(), null, Set.of(PASSAGE), Set.of(), in.now()));
        assertThat(checked.access()).filteredOn(f -> f.label().equals("Narrowest passage")).singleElement()
                .satisfies(f -> assertThat(f.reportedByCustomer()).isFalse());

        Map<String, FilledItem> items = baseItems();
        items.put(PASSAGE, new FilledItem("80 cm", FillStatus.FILLED, 0.9,
                List.of(Evidence.transcript(4, "80 cm"), Evidence.transcript(5, "about 80")), null));
        Handover mixed = assembler().assemble(input("pv", items, List.of(), photos(null)));
        assertThat(mixed.access()).filteredOn(f -> f.label().equals("Narrowest passage")).singleElement()
                .satisfies(f -> assertThat(f.reportedByCustomer()).isFalse());
    }

    @Test
    void onlyListedTechnicalFactsCanCarryTheMarker() throws Exception {
        CustomerReported rules = CustomerReported.standard();
        Map<String, String> titles = new HashMap<>();
        for (IndexedItem i : ENGINE.indexById(template()).values()) titles.put(i.item().id(), i.item().title());
        for (CustomerReported.TechnicalItem item : rules.rules().technicalItems()) {
            assertThat(titles).containsKey(item.id());
            assertThat(titles.get(item.id())).doesNotContain("wish").doesNotContain("want");
        }
        // Every fact of a fully said visit: only listed technical items are marked.
        Map<String, FilledItem> items = new LinkedHashMap<>();
        for (IndexedItem i : ENGINE.indexById(template()).values()) {
            if (List.of("Freetext").contains(i.item().type())) items.put(i.item().id(), said("something", 4));
        }
        Handover h = assembler().assemble(input("both", items, List.of(), photos(null)));
        List<Fact> all = new ArrayList<>(h.access());
        h.facts().forEach(g -> all.addAll(g.facts()));
        assertThat(all).isNotEmpty();
        for (Fact f : all) {
            assertThat(f.reportedByCustomer()).as(f.label()).isEqualTo(rules.technical(f.itemId(), titles.get(f.itemId())));
        }
        for (String wish : List.of("PV size wish", "Timing", "Other wishes", "Ownership", "Competing offer")) {
            all.stream().filter(f -> f.label().equals(wish)).forEach(f -> assertThat(f.reportedByCustomer()).as(wish).isFalse());
        }
    }
}
