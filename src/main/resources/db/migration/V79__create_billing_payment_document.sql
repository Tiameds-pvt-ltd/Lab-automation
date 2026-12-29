-- Payment proof (UPI screenshot, card slip, receipt) uploaded against a bill. The file lives in S3; only the
-- object key is stored here.
-- Rows are never physically deleted: delete / replace set deleted_at, so the history of a financial record stays.
-- No foreign keys on billing_id / transaction_id on purpose: patients and visits can be deleted, and these rows
-- must not block that (or be cascaded away).
CREATE TABLE IF NOT EXISTS public.billing_payment_document (
    id                   BIGSERIAL PRIMARY KEY,
    lab_id               BIGINT                      NOT NULL,
    billing_id           BIGINT                      NOT NULL,
    transaction_id       BIGINT,
    replaces_document_id BIGINT,

    s3_key               CHARACTER VARYING(512)      NOT NULL,
    file_name            CHARACTER VARYING(255)      NOT NULL,
    content_type         CHARACTER VARYING(100)      NOT NULL,
    file_size            BIGINT                      NOT NULL,
    -- SHA-256 of the content, to reject the same file uploaded twice on one bill (double click / retry)
    sha256               CHARACTER VARYING(64)       NOT NULL,

    uploaded_by          CHARACTER VARYING(255)      NOT NULL,
    created_at           TIMESTAMP WITH TIME ZONE    NOT NULL,
    deleted_at           TIMESTAMP WITH TIME ZONE,
    deleted_by           CHARACTER VARYING(255)
);

CREATE INDEX IF NOT EXISTS idx_billing_payment_document_billing
    ON public.billing_payment_document (lab_id, billing_id)
    WHERE deleted_at IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_billing_payment_document_content
    ON public.billing_payment_document (billing_id, sha256)
    WHERE deleted_at IS NULL;
