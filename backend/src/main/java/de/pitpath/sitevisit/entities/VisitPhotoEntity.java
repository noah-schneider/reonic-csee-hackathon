package de.pitpath.sitevisit.entities;

import de.pitpath.sitevisit.entities.base.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "visit_photos")
public class VisitPhotoEntity extends BaseEntity {

    @Column(name = "visit_id", nullable = false)
    private UUID visitId;

    @Column(name = "filename", nullable = false)
    private String filename;

    @Column(name = "source_filename", length = 240)
    private String sourceFilename;

    @Column(name = "content_type", nullable = false, length = 128)
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "sha256", nullable = false, length = 64)
    private String sha256;

    @Column(name = "storage_key", nullable = false, length = 512)
    private String storageKey;

    @Column(name = "thumbnail_key", length = 512)
    private String thumbnailKey;

    @Column(name = "width")
    private Integer width;

    @Column(name = "height")
    private Integer height;

    @Column(name = "marks_json", columnDefinition = "TEXT")
    private String marksJson;

    @Column(name = "marks_version", nullable = false)
    private long marksVersion;

    @Column(name = "quality_json", columnDefinition = "TEXT")
    private String qualityJson;

    @Column(name = "series_check_json", columnDefinition = "TEXT")
    private String seriesCheckJson;

    @Column(name = "observation_json", columnDefinition = "TEXT")
    private String observationJson;

    @Column(name = "analyzed_at")
    private Instant analyzedAt;

    @Column(name = "quality_accepted_at")
    private Instant qualityAcceptedAt;
}
