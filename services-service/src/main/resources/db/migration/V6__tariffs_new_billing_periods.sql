ALTER TABLE tariffs
    DROP CONSTRAINT ck_tariffs_billing_period;

ALTER TABLE tariffs
    ADD CONSTRAINT ck_tariffs_billing_period CHECK (billing_period IN ('MONTH', 'MINUTE'))