package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.entities.ChecklistTemplateEntity;
import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.enums.Attendance;
import de.pitpath.sitevisit.enums.RunStatus;
import de.pitpath.sitevisit.exceptions.types.ConflictException;
import de.pitpath.sitevisit.repositories.PipelineRunRepository;
import de.pitpath.sitevisit.repositories.VisitRepository;
import de.pitpath.sitevisit.requests.VisitRequest;
import de.pitpath.sitevisit.requests.VisitUpdateRequest;
import de.pitpath.sitevisit.responses.VisitResponse;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class VisitService {
    private final VisitRepository visits;
    private final PipelineRunRepository runs;
    private final ChecklistTemplateService templates;
    private final VisitFiles files;

    public List<VisitResponse> list(UUID practiceDay) {
        return visits.findByPracticeDayOrderByCreatedAtDesc(practiceDay).stream().map(VisitResponse::from).toList();
    }

    public VisitEntity get(UUID id) {
        return visits.require(id);
    }

    @Transactional
    public VisitResponse create(VisitRequest request) {
        return create(request, null);
    }

    @Transactional
    public VisitResponse create(VisitRequest request, UUID practiceDay) {
        ChecklistTemplateEntity template = request.checklistTemplateId() == null
                ? templates.getDefault() : templates.forSchedule(request.checklistTemplateId(), practiceDay);
        var visit = new VisitEntity();
        visit.setChecklistTemplateId(template.getId());
        visit.setPracticeDay(practiceDay);
        if (request.details() != null) visit.setDetails(request.details());
        updateFields(visit, request.title(), request.visitDate(), request.customerName(), request.address(), request.notes());
        return VisitResponse.from(visits.save(visit));
    }

    @Transactional
    public VisitResponse update(UUID id, VisitUpdateRequest request) {
        VisitEntity visit = visits.lock(id);
        var previous = visit.getDetails();
        var details = request.details() == null ? previous : request.details();
        if (previous != null && previous.siteAddress() != null
                && (request.details() == null || request.details().siteAddress() == null)) {
            // An older client can update times or submit a different single-line address.
            // Keep the components only while they still describe the submitted location.
            details = details.withAddress(Objects.equals(visit.getAddress(), request.address())
                    ? previous.siteAddress() : null);
        }
        visit.setDetails(details);
        updateFields(visit, request.title(), request.visitDate(), request.customerName(), request.address(), request.notes());
        return VisitResponse.from(visits.saveAndFlush(visit));
    }

    @Transactional
    public VisitResponse attendance(UUID id, Attendance previous, Attendance next) {
        VisitEntity visit = visits.lock(id);
        if (visit.getAttendance() == next) return VisitResponse.from(visit);
        if (visit.getAttendance() != previous) {
            throw new ConflictException("The appointment status has changed. Check it before updating.");
        }
        visit.setAttendance(next);
        return VisitResponse.from(visits.saveAndFlush(visit));
    }

    @Transactional
    public void delete(UUID id) {
        VisitEntity visit = visits.lock(id);
        if (runs.existsByVisitIdAndStatusIn(id, List.of(RunStatus.QUEUED, RunStatus.RUNNING))) {
            throw new ConflictException("Wait for the active pipeline run to finish before deleting this visit");
        }
        files.deleteAfterCommit(id);
        visits.delete(visit);
    }

    private static void updateFields(VisitEntity visit, String title, LocalDate date, String customer, String address, String notes) {
        visit.setTitle(title.trim());
        visit.setVisitDate(date);
        visit.setCustomerName(customer);
        var details = visit.getDetails();
        if (details != null && details.siteAddress() != null) {
            address = details.siteAddress().formatted();
        }
        visit.setAddress(address);
        visit.setNotes(notes);
    }
}
