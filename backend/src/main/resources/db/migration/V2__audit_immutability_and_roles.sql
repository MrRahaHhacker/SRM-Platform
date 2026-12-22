-- =============================================================================
-- V2__audit_immutability_and_roles.sql
-- Seed standard SRM RBAC roles & enforce database-level append-only audit log
-- =============================================================================

INSERT INTO roles (role_code, role_name, description) VALUES
    ('SUPER_ADMIN',          'Platform Super Admin',          'Full platform, IAM, role escalation, and system security governance'),
    ('SRM_ADMIN',            'SRM Administrator',             'Enterprise SRM administration, user lifecycle, overrides, and SAP monitoring'),
    ('SUPPLIER_USER',        'Supplier Portal User',          'Tenant-isolated external supplier user (own profile, docs, bids, colleagues)'),
    ('SUPPLIER_VERIFIER',    'Supplier Onboarding Verifier',  'Onboarding verification, document review, and supplier qualification decisions'),
    ('PROCUREMENT_BUYER',    'Procurement Buyer',             'SAP vendor mapping, RFQ management, evaluation, negotiation, and PIR sync'),
    ('PROCUREMENT_APPROVER', 'Procurement Approver',          'Independent award approval governance with Segregation of Duties'),
    ('AUDITOR',              'Compliance Auditor',            'Read-only inspection of audit trails, IAM directory, approvals, and exports')
ON CONFLICT (role_code) DO NOTHING;

-- Database-level immutability guard: audit_events is strictly append-only
CREATE OR REPLACE FUNCTION prevent_audit_events_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'audit_events is append-only and cannot be modified or deleted';
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_audit_events_no_update ON audit_events;
CREATE TRIGGER trg_audit_events_no_update
    BEFORE UPDATE OR DELETE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION prevent_audit_events_mutation();

-- Database-level Segregation of Duties guard: recommender cannot decide approval task
CREATE OR REPLACE FUNCTION enforce_approval_sod()
RETURNS TRIGGER AS $$
DECLARE
    v_recommended_by UUID;
BEGIN
    IF NEW.decided_by IS NOT NULL THEN
        SELECT r.recommended_by
          INTO v_recommended_by
          FROM approval_requests ar
          JOIN supplier_recommendations r ON r.recommendation_id = ar.recommendation_id
         WHERE ar.approval_request_id = NEW.approval_request_id;

        IF v_recommended_by IS NOT NULL AND v_recommended_by = NEW.decided_by THEN
            RAISE EXCEPTION 'Segregation of duties violation: recommender cannot decide their own approval task';
        END IF;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_approval_tasks_sod ON approval_tasks;
CREATE TRIGGER trg_approval_tasks_sod
    BEFORE INSERT OR UPDATE ON approval_tasks
    FOR EACH ROW EXECUTE FUNCTION enforce_approval_sod();
