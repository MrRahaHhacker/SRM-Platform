-- =============================================================================
-- V1__initial_schema.sql
-- SRM ERP PostgreSQL 16 Schema (Normalized, Strict Integrity, ERP-Grade)
-- =============================================================================

CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- Sequences for human-readable ERP document numbers
CREATE SEQUENCE IF NOT EXISTS seq_supplier_number START WITH 100100 INCREMENT BY 1;
CREATE SEQUENCE IF NOT EXISTS seq_rfq_number START WITH 2026001 INCREMENT BY 1;
CREATE SEQUENCE IF NOT EXISTS seq_sap_pir_number START WITH 5300010000 INCREMENT BY 1;

-- =============================================================================
-- 1. IAM, RBAC & SESSION SECURITY
-- =============================================================================

CREATE TABLE roles (
    role_code    VARCHAR(40) PRIMARY KEY,
    role_name    VARCHAR(100) NOT NULL,
    description  VARCHAR(400) NOT NULL
);

CREATE TABLE suppliers (
    supplier_id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    supplier_number    VARCHAR(40)  NOT NULL UNIQUE,
    legal_name         VARCHAR(200) NOT NULL,
    trade_name         VARCHAR(200),
    supplier_category  VARCHAR(120),
    msme_number        VARCHAR(60),
    gstin              VARCHAR(15)  CHECK (gstin IS NULL OR gstin ~ '^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$'),
    pan                VARCHAR(10)  CHECK (pan IS NULL OR pan ~ '^[A-Z]{5}[0-9]{4}[A-Z]$'),
    lifecycle_status   VARCHAR(32)  NOT NULL CHECK (lifecycle_status IN (
        'DRAFT','SUBMITTED','UNDER_REVIEW','CORRECTION_REQUIRED','ON_HOLD',
        'APPROVED','PENDING_SAP_MAPPING','ACTIVE','SUSPENDED','INACTIVE','REJECTED'
    )),
    contact_name       VARCHAR(160) NOT NULL,
    email              VARCHAR(180) NOT NULL,
    phone              VARCHAR(40),
    sap_vendor_code    VARCHAR(40),
    sap_system_code    VARCHAR(40),
    version            BIGINT       NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_suppliers_gstin ON suppliers (gstin) WHERE gstin IS NOT NULL;
CREATE INDEX idx_suppliers_status ON suppliers (lifecycle_status);
CREATE INDEX idx_suppliers_sap_vendor ON suppliers (sap_system_code, sap_vendor_code) WHERE sap_vendor_code IS NOT NULL;

CREATE TABLE supplier_addresses (
    address_id     UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    supplier_id    UUID NOT NULL UNIQUE REFERENCES suppliers(supplier_id) ON DELETE CASCADE,
    address_line1  VARCHAR(240) NOT NULL,
    city           VARCHAR(100) NOT NULL,
    state_region   VARCHAR(100),
    postal_code    VARCHAR(20),
    country_code   CHAR(2) NOT NULL
);

CREATE TABLE supplier_contacts (
    contact_id   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    supplier_id  UUID NOT NULL REFERENCES suppliers(supplier_id) ON DELETE CASCADE,
    full_name    VARCHAR(160) NOT NULL,
    email        VARCHAR(180) NOT NULL,
    phone        VARCHAR(40),
    designation  VARCHAR(120)
);
CREATE INDEX idx_supplier_contacts_sup ON supplier_contacts (supplier_id);

CREATE TABLE users (
    user_id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email                  VARCHAR(180) NOT NULL,
    password_hash          VARCHAR(255) NOT NULL,
    full_name              VARCHAR(160) NOT NULL,
    account_status         VARCHAR(20)  NOT NULL CHECK (account_status IN ('PENDING','ACTIVE','SUSPENDED','DISABLED')),
    supplier_id            UUID REFERENCES suppliers(supplier_id),
    token_version          INTEGER      NOT NULL DEFAULT 0,
    failed_login_attempts  INTEGER      NOT NULL DEFAULT 0,
    locked_until           TIMESTAMPTZ,
    last_login_at          TIMESTAMPTZ,
    version                BIGINT       NOT NULL DEFAULT 0,
    created_at             TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at             TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_users_email_lower ON users (LOWER(email));
CREATE INDEX idx_users_supplier ON users (supplier_id) WHERE supplier_id IS NOT NULL;

CREATE TABLE user_roles (
    user_id    UUID        NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    role_code  VARCHAR(40) NOT NULL REFERENCES roles(role_code),
    PRIMARY KEY (user_id, role_code)
);

CREATE TABLE refresh_tokens (
    token_id     UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      UUID        NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    token_hash   CHAR(64)    NOT NULL UNIQUE,
    family_id    UUID        NOT NULL,
    expires_at   TIMESTAMPTZ NOT NULL,
    revoked      BOOLEAN     NOT NULL DEFAULT FALSE,
    revoked_at   TIMESTAMPTZ,
    created_ip   VARCHAR(64),
    user_agent   VARCHAR(255),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_refresh_tokens_user ON refresh_tokens (user_id) WHERE revoked = FALSE;
CREATE INDEX idx_refresh_tokens_family ON refresh_tokens (family_id);

-- =============================================================================
-- 2. SUPPLIER GOVERNANCE, SAP MAPPING & DOCUMENTS
-- =============================================================================

CREATE TABLE sap_vendor_mappings (
    mapping_id       UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    supplier_id      UUID        NOT NULL REFERENCES suppliers(supplier_id) ON DELETE CASCADE,
    sap_system_code  VARCHAR(40) NOT NULL,
    sap_vendor_code  VARCHAR(40) NOT NULL,
    is_active        BOOLEAN     NOT NULL DEFAULT TRUE,
    mapped_by        UUID        NOT NULL REFERENCES users(user_id),
    mapped_by_name   VARCHAR(160) NOT NULL,
    mapped_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_active_sap_vendor_map
    ON sap_vendor_mappings (sap_system_code, sap_vendor_code)
    WHERE is_active = TRUE;

CREATE TABLE supplier_status_history (
    history_id       UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    supplier_id      UUID        NOT NULL REFERENCES suppliers(supplier_id) ON DELETE CASCADE,
    old_status       VARCHAR(32),
    new_status       VARCHAR(32) NOT NULL,
    changed_by       UUID REFERENCES users(user_id),
    changed_by_name  VARCHAR(160) NOT NULL,
    reason           VARCHAR(1000),
    changed_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_sup_history_sup ON supplier_status_history (supplier_id, changed_at DESC);

CREATE TABLE supplier_reviews (
    review_id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    supplier_id       UUID        NOT NULL REFERENCES suppliers(supplier_id) ON DELETE CASCADE,
    reviewer_user_id  UUID        NOT NULL REFERENCES users(user_id),
    reviewer_name     VARCHAR(160) NOT NULL,
    review_stage      VARCHAR(40) NOT NULL,
    decision          VARCHAR(32) NOT NULL,
    remarks           VARCHAR(2000),
    decided_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_sup_reviews_sup ON supplier_reviews (supplier_id, decided_at DESC);

CREATE TABLE supplier_documents (
    document_id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    supplier_id        UUID         NOT NULL REFERENCES suppliers(supplier_id) ON DELETE CASCADE,
    document_type      VARCHAR(40)  NOT NULL CHECK (document_type IN (
        'GST_CERTIFICATE','PAN_CARD','ISO_CERTIFICATE','BANK_PROOF','MSME_CERTIFICATE','OTHER'
    )),
    original_filename  VARCHAR(255) NOT NULL,
    storage_key        VARCHAR(255) NOT NULL UNIQUE,
    content_type       VARCHAR(120) NOT NULL,
    size_bytes         BIGINT       NOT NULL CHECK (size_bytes > 0 AND size_bytes <= 10485760),
    sha256_checksum    CHAR(64)     NOT NULL,
    version_number     INTEGER      NOT NULL CHECK (version_number > 0),
    review_status      VARCHAR(20)  NOT NULL CHECK (review_status IN ('PENDING','VERIFIED','REJECTED','EXPIRED')),
    expiry_date        DATE,
    review_remarks     VARCHAR(1000),
    uploaded_by        UUID REFERENCES users(user_id),
    uploaded_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    reviewed_by        UUID REFERENCES users(user_id),
    reviewed_at        TIMESTAMPTZ,
    UNIQUE (supplier_id, document_type, version_number)
);
CREATE INDEX idx_sup_docs_sup ON supplier_documents (supplier_id, uploaded_at DESC);

-- =============================================================================
-- 3. RFQs & INVITATIONS
-- =============================================================================

CREATE TABLE rfqs (
    rfq_id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    rfq_number              VARCHAR(40)  NOT NULL UNIQUE,
    title                   VARCHAR(200) NOT NULL,
    description             TEXT,
    buyer_user_id           UUID         NOT NULL REFERENCES users(user_id),
    buyer_name              VARCHAR(160) NOT NULL,
    project_code            VARCHAR(80),
    department              VARCHAR(120),
    plant_code              VARCHAR(40),
    purchasing_group        VARCHAR(40),
    currency_code           CHAR(3)      NOT NULL DEFAULT 'INR',
    submission_deadline     TIMESTAMPTZ  NOT NULL,
    required_delivery_date  DATE,
    payment_terms           VARCHAR(120),
    incoterms               VARCHAR(60),
    status                  VARCHAR(32)  NOT NULL CHECK (status IN (
        'DRAFT','PUBLISHED','INVITATIONS_SENT','QUOTATION_OPEN','EVALUATION',
        'NEGOTIATION','APPROVAL_PENDING','APPROVED','AWARDED','CLOSED','CANCELLED'
    )),
    version                 BIGINT       NOT NULL DEFAULT 0,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_rfqs_status ON rfqs (status);
CREATE INDEX idx_rfqs_deadline ON rfqs (submission_deadline);

CREATE TABLE rfq_lines (
    rfq_line_id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    rfq_id                UUID           NOT NULL REFERENCES rfqs(rfq_id) ON DELETE CASCADE,
    line_number           INTEGER        NOT NULL CHECK (line_number > 0),
    sap_material_code     VARCHAR(80)    NOT NULL,
    material_description  VARCHAR(240)   NOT NULL,
    quantity              NUMERIC(19, 4) NOT NULL CHECK (quantity > 0),
    uom                   VARCHAR(20)    NOT NULL,
    target_price          NUMERIC(19, 4) CHECK (target_price IS NULL OR target_price >= 0),
    plant_code            VARCHAR(40),
    delivery_date         DATE,
    UNIQUE (rfq_id, line_number)
);
CREATE INDEX idx_rfq_lines_rfq ON rfq_lines (rfq_id);

CREATE TABLE rfq_invitations (
    invitation_id      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    rfq_id             UUID         NOT NULL REFERENCES rfqs(rfq_id) ON DELETE CASCADE,
    supplier_id        UUID         NOT NULL REFERENCES suppliers(supplier_id),
    supplier_number    VARCHAR(40)  NOT NULL,
    supplier_name      VARCHAR(200) NOT NULL,
    invitation_status  VARCHAR(20)  NOT NULL CHECK (invitation_status IN ('INVITED','ACKNOWLEDGED','DECLINED','SUBMITTED')),
    decline_reason     VARCHAR(1000),
    invited_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    acknowledged_at    TIMESTAMPTZ,
    UNIQUE (rfq_id, supplier_id)
);
CREATE INDEX idx_rfq_inv_supplier ON rfq_invitations (supplier_id);

-- =============================================================================
-- 4. QUOTATIONS, IMMUTABLE VERSIONS & EVALUATIONS
-- =============================================================================

CREATE TABLE quotations (
    quotation_id      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    rfq_id            UUID         NOT NULL REFERENCES rfqs(rfq_id) ON DELETE CASCADE,
    supplier_id       UUID         NOT NULL REFERENCES suppliers(supplier_id),
    supplier_number   VARCHAR(40)  NOT NULL,
    supplier_name     VARCHAR(200) NOT NULL,
    lifecycle_status  VARCHAR(32)  NOT NULL CHECK (lifecycle_status IN (
        'SUBMITTED','UNDER_EVALUATION','NEGOTIATION_REQUESTED','REVISED','ACCEPTED','NOT_SELECTED'
    )),
    version           BIGINT       NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (rfq_id, supplier_id)
);

CREATE TABLE quotation_versions (
    quotation_version_id    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    quotation_id            UUID           NOT NULL REFERENCES quotations(quotation_id) ON DELETE CASCADE,
    version_number          INTEGER        NOT NULL CHECK (version_number > 0),
    submitted_by            UUID           NOT NULL REFERENCES users(user_id),
    submitted_by_name       VARCHAR(160)   NOT NULL,
    submitted_at            TIMESTAMPTZ    NOT NULL DEFAULT now(),
    currency_code           CHAR(3)        NOT NULL,
    validity_date           DATE,
    payment_terms           VARCHAR(120),
    incoterms               VARCHAR(60),
    lead_time_days          INTEGER        NOT NULL CHECK (lead_time_days >= 0),
    minimum_order_quantity  NUMERIC(19, 4),
    warranty_terms          VARCHAR(240),
    remarks                 TEXT,
    total_landed_cost       NUMERIC(19, 4) NOT NULL CHECK (total_landed_cost >= 0),
    version_status          VARCHAR(20)    NOT NULL CHECK (version_status IN (
        'SUBMITTED','REVISED','ACCEPTED','NOT_SELECTED','WITHDRAWN'
    )),
    UNIQUE (quotation_id, version_number)
);
CREATE INDEX idx_qv_quotation ON quotation_versions (quotation_id, version_number DESC);

CREATE TABLE quotation_lines (
    quotation_line_id     UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    quotation_version_id  UUID           NOT NULL REFERENCES quotation_versions(quotation_version_id) ON DELETE CASCADE,
    rfq_line_id           UUID           NOT NULL REFERENCES rfq_lines(rfq_line_id),
    sap_material_code     VARCHAR(80)    NOT NULL,
    material_description  VARCHAR(240)   NOT NULL,
    quantity              NUMERIC(19, 4) NOT NULL CHECK (quantity > 0),
    uom                   VARCHAR(20)    NOT NULL,
    basic_unit_price      NUMERIC(19, 4) NOT NULL CHECK (basic_unit_price >= 0),
    discount_amount       NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (discount_amount >= 0),
    net_unit_price        NUMERIC(19, 4) NOT NULL CHECK (net_unit_price >= 0),
    tax_amount            NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (tax_amount >= 0),
    freight_amount        NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (freight_amount >= 0),
    packing_amount        NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (packing_amount >= 0),
    tooling_amount        NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (tooling_amount >= 0),
    insurance_amount      NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (insurance_amount >= 0),
    other_charges         NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (other_charges >= 0),
    landed_line_total     NUMERIC(19, 4) NOT NULL CHECK (landed_line_total >= 0)
);

CREATE TABLE technical_evaluations (
    evaluation_id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    quotation_version_id  UUID         NOT NULL UNIQUE REFERENCES quotation_versions(quotation_version_id) ON DELETE CASCADE,
    technical_status      VARCHAR(32)  NOT NULL CHECK (technical_status IN (
        'PENDING','TECH_ACCEPTED','TECH_REJECTED','CLARIFICATION_REQUIRED','CONDITIONALLY_ACCEPTED'
    )),
    evaluator_user_id     UUID         NOT NULL REFERENCES users(user_id),
    evaluator_name        VARCHAR(160) NOT NULL,
    remarks               VARCHAR(2000),
    evaluated_at          TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE commercial_evaluations (
    evaluation_id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    quotation_version_id  UUID           NOT NULL UNIQUE REFERENCES quotation_versions(quotation_version_id) ON DELETE CASCADE,
    comparison_basis      VARCHAR(60)    NOT NULL DEFAULT 'LANDED_COST',
    rank_number           INTEGER        NOT NULL CHECK (rank_number > 0),
    score                 NUMERIC(6, 2)  CHECK (score IS NULL OR (score >= 0 AND score <= 100)),
    evaluator_user_id     UUID           NOT NULL REFERENCES users(user_id),
    evaluator_name        VARCHAR(160)   NOT NULL,
    remarks               VARCHAR(2000),
    evaluated_at          TIMESTAMPTZ    NOT NULL DEFAULT now()
);

-- =============================================================================
-- 5. NEGOTIATIONS
-- =============================================================================

CREATE TABLE negotiation_rounds (
    negotiation_round_id  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    rfq_id                UUID           NOT NULL REFERENCES rfqs(rfq_id) ON DELETE CASCADE,
    supplier_id           UUID           NOT NULL REFERENCES suppliers(supplier_id),
    supplier_name         VARCHAR(200)   NOT NULL,
    round_number          INTEGER        NOT NULL CHECK (round_number > 0),
    status                VARCHAR(16)    NOT NULL CHECK (status IN ('OPEN','CLOSED')),
    baseline_amount       NUMERIC(19, 4) NOT NULL CHECK (baseline_amount >= 0),
    target_amount         NUMERIC(19, 4) CHECK (target_amount IS NULL OR target_amount >= 0),
    settled_amount        NUMERIC(19, 4) CHECK (settled_amount IS NULL OR settled_amount >= 0),
    opened_at             TIMESTAMPTZ    NOT NULL DEFAULT now(),
    closed_at             TIMESTAMPTZ,
    UNIQUE (rfq_id, supplier_id, round_number)
);
CREATE INDEX idx_neg_rounds_rfq_sup ON negotiation_rounds (rfq_id, supplier_id);

CREATE TABLE negotiation_messages (
    message_id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    negotiation_round_id  UUID           NOT NULL REFERENCES negotiation_rounds(negotiation_round_id) ON DELETE CASCADE,
    sender_user_id        UUID           NOT NULL REFERENCES users(user_id),
    sender_name           VARCHAR(160)   NOT NULL,
    sender_role           VARCHAR(40)    NOT NULL,
    message_type          VARCHAR(32)    NOT NULL CHECK (message_type IN (
        'BUYER_REQUEST','SUPPLIER_RESPONSE','COUNTEROFFER','ROUND_CLOSED'
    )),
    proposed_total        NUMERIC(19, 4),
    message_text          TEXT           NOT NULL,
    created_at            TIMESTAMPTZ    NOT NULL DEFAULT now()
);
CREATE INDEX idx_neg_msgs_round ON negotiation_messages (negotiation_round_id, created_at ASC);

-- =============================================================================
-- 6. RECOMMENDATIONS, APPROVALS (SoD ENFORCED), AWARDS & SAP PIR
-- =============================================================================

CREATE TABLE supplier_recommendations (
    recommendation_id     UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    rfq_id                UUID           NOT NULL REFERENCES rfqs(rfq_id),
    rfq_number            VARCHAR(40)    NOT NULL,
    rfq_title             VARCHAR(200)   NOT NULL,
    supplier_id           UUID           NOT NULL REFERENCES suppliers(supplier_id),
    supplier_name         VARCHAR(200)   NOT NULL,
    quotation_version_id  UUID           NOT NULL REFERENCES quotation_versions(quotation_version_id),
    version_number        INTEGER        NOT NULL,
    recommended_by        UUID           NOT NULL REFERENCES users(user_id),
    recommended_by_name   VARCHAR(160)   NOT NULL,
    recommended_amount    NUMERIC(19, 4) NOT NULL,
    l1_amount             NUMERIC(19, 4) NOT NULL,
    savings_amount        NUMERIC(19, 4) NOT NULL,
    currency_code         CHAR(3)        NOT NULL,
    is_non_l1             BOOLEAN        NOT NULL DEFAULT FALSE,
    justification         TEXT,
    created_at            TIMESTAMPTZ    NOT NULL DEFAULT now()
);

CREATE TABLE approval_requests (
    approval_request_id  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_type          VARCHAR(40)  NOT NULL DEFAULT 'RFQ_AWARD',
    entity_id            UUID         NOT NULL,
    workflow_code        VARCHAR(60)  NOT NULL DEFAULT 'RFQ_AWARD_APPROVAL',
    status               VARCHAR(20)  NOT NULL CHECK (status IN ('PENDING','APPROVED','REJECTED','RETURNED')),
    requested_by         UUID         NOT NULL REFERENCES users(user_id),
    requested_by_name    VARCHAR(160) NOT NULL,
    recommendation_id    UUID         NOT NULL UNIQUE REFERENCES supplier_recommendations(recommendation_id),
    version              BIGINT       NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE approval_tasks (
    approval_task_id     UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    approval_request_id  UUID         NOT NULL REFERENCES approval_requests(approval_request_id) ON DELETE CASCADE,
    stage_code           VARCHAR(40)  NOT NULL,
    sequence_number      INTEGER      NOT NULL CHECK (sequence_number > 0),
    assigned_user_id     UUID REFERENCES users(user_id),
    assigned_group       VARCHAR(60),
    task_status          VARCHAR(20)  NOT NULL CHECK (task_status IN ('PENDING','APPROVED','REJECTED','RETURNED')),
    decided_by           UUID REFERENCES users(user_id),
    decided_by_name      VARCHAR(160),
    remarks              VARCHAR(2000),
    decided_at           TIMESTAMPTZ,
    due_at               TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_approval_tasks_req ON approval_tasks (approval_request_id);

CREATE TABLE awards (
    award_id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    rfq_id                UUID           NOT NULL REFERENCES rfqs(rfq_id),
    rfq_number            VARCHAR(40)    NOT NULL,
    rfq_title             VARCHAR(200)   NOT NULL,
    supplier_id           UUID           NOT NULL REFERENCES suppliers(supplier_id),
    supplier_number       VARCHAR(40)    NOT NULL,
    supplier_name         VARCHAR(200)   NOT NULL,
    sap_vendor_code       VARCHAR(40),
    quotation_version_id  UUID           NOT NULL REFERENCES quotation_versions(quotation_version_id),
    approval_request_id   UUID           NOT NULL REFERENCES approval_requests(approval_request_id),
    approved_value        NUMERIC(19, 4) NOT NULL,
    currency_code         CHAR(3)        NOT NULL,
    award_status          VARCHAR(20)    NOT NULL CHECK (award_status IN ('APPROVED','AWARDED','CANCELLED')),
    cancel_reason         VARCHAR(1000),
    awarded_by            UUID           NOT NULL REFERENCES users(user_id),
    awarded_by_name       VARCHAR(160)   NOT NULL,
    awarded_at            TIMESTAMPTZ    NOT NULL DEFAULT now(),
    version               BIGINT         NOT NULL DEFAULT 0
);
-- Only ONE active (non-cancelled) award allowed per RFQ
CREATE UNIQUE INDEX uq_awards_active_rfq ON awards (rfq_id) WHERE award_status <> 'CANCELLED';

CREATE TABLE sap_integration_events (
    integration_event_id  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    supplier_id           UUID           NOT NULL REFERENCES suppliers(supplier_id),
    supplier_number       VARCHAR(40)    NOT NULL,
    supplier_name         VARCHAR(200)   NOT NULL,
    sap_vendor_code       VARCHAR(40),
    award_id              UUID           NOT NULL UNIQUE REFERENCES awards(award_id),
    rfq_number            VARCHAR(40)    NOT NULL,
    approved_value        NUMERIC(19, 4) NOT NULL,
    currency_code         CHAR(3)        NOT NULL,
    operation_type        VARCHAR(40)    NOT NULL DEFAULT 'PIR_CREATE_OR_UPDATE',
    status                VARCHAR(20)    NOT NULL CHECK (status IN ('PENDING','SUCCESS','FAILED')),
    external_reference    VARCHAR(100),
    sanitized_error       VARCHAR(1000),
    idempotency_key       VARCHAR(120)   NOT NULL UNIQUE,
    attempt_count         INTEGER        NOT NULL DEFAULT 0,
    next_retry_at         TIMESTAMPTZ,
    created_at            TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ    NOT NULL DEFAULT now()
);

-- Transactional Outbox Pattern for reliable async dispatch (Email / SAP / Webhooks)
CREATE TABLE outbox_events (
    outbox_id       UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    aggregate_type  VARCHAR(60)  NOT NULL,
    aggregate_id    UUID         NOT NULL,
    event_type      VARCHAR(80)  NOT NULL,
    payload         JSONB        NOT NULL,
    status          VARCHAR(20)  NOT NULL CHECK (status IN ('PENDING','PROCESSING','SENT','DEAD_LETTER')),
    attempts        INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_error      VARCHAR(1000),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    processed_at    TIMESTAMPTZ
);
CREATE INDEX idx_outbox_pending ON outbox_events (next_attempt_at) WHERE status IN ('PENDING','PROCESSING');

-- =============================================================================
-- 7. NOTIFICATIONS & IMMUTABLE APPEND-ONLY AUDIT LOG
-- =============================================================================

CREATE TABLE notifications (
    notification_id    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    recipient_user_id  UUID         NOT NULL REFERENCES users(user_id),
    recipient_email    VARCHAR(180) NOT NULL,
    event_type         VARCHAR(60)  NOT NULL,
    title              VARCHAR(200) NOT NULL,
    message            TEXT         NOT NULL,
    channel            VARCHAR(16)  NOT NULL CHECK (channel IN ('IN_APP','EMAIL')),
    delivery_status    VARCHAR(16)  NOT NULL CHECK (delivery_status IN ('QUEUED','SENT','FAILED')),
    retry_count        INTEGER      NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at            TIMESTAMPTZ
);
CREATE INDEX idx_notifications_user ON notifications (recipient_user_id, created_at DESC);

CREATE TABLE audit_events (
    audit_event_id       UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    occurred_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    actor_user_id        UUID,
    actor_name           VARCHAR(160) NOT NULL,
    actor_type           VARCHAR(60)  NOT NULL,
    effective_roles      JSONB        NOT NULL DEFAULT '[]'::jsonb,
    action_code          VARCHAR(80)  NOT NULL,
    entity_type          VARCHAR(60)  NOT NULL,
    entity_id            UUID,
    supplier_id          UUID,
    rfq_id               UUID,
    quotation_id         UUID,
    approval_request_id  UUID,
    outcome              VARCHAR(16)  NOT NULL CHECK (outcome IN ('SUCCESS','FAILURE','DENIED')),
    reason               VARCHAR(1000),
    changed_fields       JSONB,
    correlation_id       UUID         NOT NULL
);
CREATE INDEX idx_audit_occurred ON audit_events (occurred_at DESC);
CREATE INDEX idx_audit_entity ON audit_events (entity_type, entity_id);
CREATE INDEX idx_audit_outcome ON audit_events (outcome);
CREATE INDEX idx_audit_supplier ON audit_events (supplier_id) WHERE supplier_id IS NOT NULL;
