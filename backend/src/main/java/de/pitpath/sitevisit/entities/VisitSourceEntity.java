package de.pitpath.sitevisit.entities;

import de.pitpath.sitevisit.entities.base.BaseEntity;
import de.pitpath.sitevisit.enums.SourceType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "visit_sources")
public class VisitSourceEntity extends BaseEntity {

    @Column(name = "visit_id", nullable = false)
    private UUID visitId;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 32)
    private SourceType sourceType;

    @Column(name = "photo_context")
    private String photoContext;

    @Column(name = "photo_filename")
    private String photoFilename;

    @Column(name = "filename", nullable = false)
    private String filename;

    @Column(name = "content_type", length = 128)
    private String contentType;

    @Column(name = "storage_key", length = 512)
    private String storageKey;

    @Column(name = "sha256", nullable = false, length = 64)
    private String sha256;

    @Column(name = "raw_content_json", columnDefinition = "TEXT")
    private String rawContentJson;

    @Column(name = "extracted_text", columnDefinition = "TEXT")
    private String extractedText;
}
