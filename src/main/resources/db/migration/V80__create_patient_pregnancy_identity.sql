-- Aadhaar details captured for pregnancy patients. One row per patient per lab.
-- The Aadhaar number is stored only encrypted (AES-GCM, by the application); the last 4 digits are kept
-- separately for masked display. The optional scan lives in S3; only the object key is stored here.
-- Rows are physically deleted on request (no soft delete): identity data is not kept longer than needed.
-- ON DELETE CASCADE: deleting a patient must never be blocked by, or leave behind, this row.
CREATE TABLE IF NOT EXISTS public.patient_pregnancy_identity (
    id                    BIGSERIAL PRIMARY KEY,
    lab_id                BIGINT                      NOT NULL,
    patient_id            BIGINT                      NOT NULL
        REFERENCES public.patients (patient_id) ON DELETE CASCADE,

    aadhaar_encrypted     CHARACTER VARYING(255)      NOT NULL,
    aadhaar_last4         CHARACTER VARYING(4)        NOT NULL,

    document_s3_key       CHARACTER VARYING(512),
    document_file_name    CHARACTER VARYING(255),
    document_content_type CHARACTER VARYING(100),
    document_file_size    BIGINT,

    created_by            CHARACTER VARYING(255)      NOT NULL,
    updated_by            CHARACTER VARYING(255)      NOT NULL,
    created_at            TIMESTAMP WITH TIME ZONE    NOT NULL,
    updated_at            TIMESTAMP WITH TIME ZONE    NOT NULL,
    -- Optimistic locking: two people editing the same patient cannot silently overwrite each other
    version               BIGINT                      NOT NULL DEFAULT 0,

    CONSTRAINT uq_patient_pregnancy_identity UNIQUE (lab_id, patient_id)
);

CREATE INDEX IF NOT EXISTS idx_patient_pregnancy_identity_patient
    ON public.patient_pregnancy_identity (patient_id);
