-- Per-document duplicate guard for WhatsApp sends.
-- Before: "was ANYTHING sent for this visit in the last minute?" -> a bill followed by a report was blocked.
-- Now:    "was THIS document sent for this visit in the last minute?"
--
-- document_key identifies the document: 'bill', 'report:<id>', or 'sha256:<hex of the PDF bytes>'.
-- Nullable on purpose: rows written before this migration have no key and are simply ignored by the guard.
-- file_name is the name the patient saw on WhatsApp (also returned by the history endpoint).
ALTER TABLE public.lab_report_whatsapp_log
    ADD COLUMN IF NOT EXISTS document_key CHARACTER VARYING(128);

ALTER TABLE public.lab_report_whatsapp_log
    ADD COLUMN IF NOT EXISTS file_name CHARACTER VARYING(255);

-- Lookup used by the duplicate guard (same lab + visit + document, newest first).
CREATE INDEX IF NOT EXISTS idx_lab_report_wa_document
    ON public.lab_report_whatsapp_log (lab_id, visit_id, document_key, created_at DESC);

-- Race guard: two simultaneous requests for the same document can both pass the "recent attempt?" check,
-- but only one of them can insert its PENDING row. The loser gets a unique-violation and is told the
-- document is already being sent. A PENDING row is short-lived (it becomes SENT or FAILED); rows stranded
-- by a crash are expired to FAILED by the service before the next attempt.
CREATE UNIQUE INDEX IF NOT EXISTS uq_lab_report_wa_pending_document
    ON public.lab_report_whatsapp_log (lab_id, visit_id, document_key)
    WHERE status = 'PENDING' AND document_key IS NOT NULL;
