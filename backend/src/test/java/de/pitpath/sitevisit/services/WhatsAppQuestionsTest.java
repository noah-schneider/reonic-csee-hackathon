package de.pitpath.sitevisit.services;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.ConflictException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WhatsAppQuestionsTest {
    private final WhatsAppQuestions service = new WhatsAppQuestions(new ChecklistEngine());

    @Test
    void onlyOpenVisibleSiteWorkCanPromptForAvailability() throws Exception {
        Checklist template = new ObjectMapper().readValue("""
                {"blocks":[{"name":"PV","segments":[{"name":"Building","items":[
                  {"id":"birth","type":"Freetext","title":"Customer's date of birth"},
                  {"id":"birth2","type":"Freetext","title":"Customer's date of birth"},
                  {"id":"cabinet","type":"Image","title":"Photos of the meter cabinet"},
                  {"id":"tile","type":"Radio","title":"Tile type"},
                  {"id":"roof","type":"Freetext","title":"Roof pitch"},
                  {"id":"office","type":"Checkbox","title":"Photo quality check"},
                  {"id":"gate","type":"Radio","title":"Access","parts":[{"id":"yes","text":"Yes"}]},
                  {"id":"scaffold","type":"Image","title":"Scaffolding area",
                    "conditionalAction":{"action":"show","condition":{"type":"partFilled","itemId":"gate","partId":"yes","filled":true}}}
                ]}]}]}
                """, Checklist.class);
        var known = new FilledItem("known", FillStatus.FILLED, null, null, null);
        var na = new FilledItem(null, FillStatus.NOT_APPLICABLE, null, null, null);
        var conflict = new FilledItem(null, FillStatus.CONFLICT, null, null, "Internal inspection notes");
        var check = new FilledItem(null, FillStatus.NEEDS_HUMAN, null, null, null);
        var options = service.available(template, new FilledChecklist(Map.of(
                "birth", known, "tile", na, "cabinet", check, "roof", conflict), List.of()));
        assertThat(options.questions()).isEmpty();
        assertThat(options.siteChecks()).extracting(WhatsAppQuestions.SiteCheck::id)
                .containsExactly("cabinet", "roof");
        assertThat(WhatsAppQuestions.compose("Pia Lang", "en", options.select(List.of(), true)))
                .contains("specialist").doesNotContain("cabinet", "roof", "Internal");
        var resolved = service.available(template, new FilledChecklist(Map.of(
                "birth", known, "tile", na, "cabinet", known, "roof", known), List.of()));
        assertThat(resolved.siteChecks()).isEmpty();
        assertThatThrownBy(() -> resolved.select(List.of(), true)).isInstanceOf(ConflictException.class);
    }

    @Test
    void timingCountsTowardsTheLimitAndNeverAppearsByDefault() {
        var ids = List.of("a", "b", "c", "d", "e");
        var questions = ids.stream().map(id -> new WhatsAppQuestions.Question(id, id, id, id)).toList();
        var options = new WhatsAppQuestions.Options(questions, List.of(new WhatsAppQuestions.SiteCheck("x", "Roof pitch")));
        assertThat(options.select(ids, false)).containsExactlyElementsOf(questions);
        assertThatThrownBy(() -> options.select(ids, true)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> options.select(List.of("a", "a"), false)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> options.select(List.of(), false)).isInstanceOf(BadRequestException.class);
    }
}
