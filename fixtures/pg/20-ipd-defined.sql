-- DB ipd and ipd_restore: ONLY the tables plan 5.3 defines explicitly ("exist as id bigint PK only").
-- NOT created here (their column lists come from 00-research-findings.md section 2, which is not available):
--   activity_audit, activity_audit_change, discount_item_transaction.
-- bigserial gives id DEFAULT nextval('<table>_id_seq') with the sequence owned by the column.
CREATE TABLE IF NOT EXISTS discount_transaction (id bigserial PRIMARY KEY);
CREATE TABLE IF NOT EXISTS sales_order_item     (id bigserial PRIMARY KEY);
CREATE TABLE IF NOT EXISTS return_order_item    (id bigserial PRIMARY KEY);
