ALTER TABLE subscriptions
    ADD COLUMN category VARCHAR(32);

UPDATE subscriptions s
SET category = t.category
FROM tariffs t
WHERE t.id = s.tariff_id;

ALTER TABLE subscriptions
    ALTER COLUMN category SET NOT NULL,
    ADD CONSTRAINT ck_subscriptions_category CHECK (category IN ('INTERNET', 'TV', 'MOBILE'));

Drop INDEX uk_subscriptions_user_active_tariff;

CREATE UNIQUE INDEX uk_subscriptions_user_active_category
    ON subscriptions(user_id, category)
    WHERE status IN ('ACTIVE', 'SUSPENDED');