package tiameds.com.tiameds.entity;


import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import java.time.LocalDateTime;


@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "visit_test_result")
public class VisitTestResult {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, unique = true)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "visit_id", nullable = false)
    private VisitEntity visit;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "test_id", nullable = false)
    private Test test;

    @Column(name = "is_filled", nullable = false)
    private Boolean isFilled = false;

    @Column(name ="reportStatus")
    private String reportStatus;  // PENDING, COMPLETED

    @Column(name = "created_by")
    private String createdBy;

    @Column(name = "updated_by")
    private String updatedBy;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;


    //new fields
    @Column(name = "test_status")
    private String testStatus;
    // e.g. ACTIVE, CANCELLED, COMPLETED

    @Column(name = "visit_test_result_code", unique = true)
    private String visitTestResultCode;

    // Seconds from sample collected to report completed. Set once, when reportStatus first becomes Completed.
    @Column(name = "actual_tat_seconds")
    private Integer actualTatSeconds;

    // Copy of the test's TAT (seconds) at the moment the report was first completed. Null = test had no TAT.
    @Column(name = "target_tat_seconds")
    private Integer targetTatSeconds;

}