-- Per-brand agent settings. JSON_ARRAY keeps the seed rows real JSON arrays on both MySQL 8 and H2.

CREATE TABLE brand_configs (
    brand                VARCHAR(100) NOT NULL,
    tone                 VARCHAR(32)  NOT NULL DEFAULT 'friendly',
    allowed_actions_json JSON         NOT NULL,
    languages_json       JSON         NOT NULL,
    updated_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (brand)
);

INSERT INTO brand_configs (brand, tone, allowed_actions_json, languages_json) VALUES
    ('Wakefit', 'formal', JSON_ARRAY('reattempt', 'address_update', 'prepaid', 'rto'), JSON_ARRAY('en', 'hi', 'hinglish', 'ta'));
INSERT INTO brand_configs (brand, tone, allowed_actions_json, languages_json) VALUES
    ('boAt', 'concise', JSON_ARRAY('reattempt', 'address_update', 'prepaid', 'rto'), JSON_ARRAY('en', 'hi', 'hinglish', 'ta'));
INSERT INTO brand_configs (brand, tone, allowed_actions_json, languages_json) VALUES
    ('Mamaearth', 'friendly', JSON_ARRAY('reattempt', 'address_update', 'prepaid', 'rto'), JSON_ARRAY('en', 'hi', 'hinglish', 'ta'));
INSERT INTO brand_configs (brand, tone, allowed_actions_json, languages_json) VALUES
    ('Bewakoof', 'concise', JSON_ARRAY('reattempt', 'address_update', 'prepaid', 'rto'), JSON_ARRAY('en', 'hi', 'hinglish', 'ta'));
INSERT INTO brand_configs (brand, tone, allowed_actions_json, languages_json) VALUES
    ('Plum', 'friendly', JSON_ARRAY('reattempt', 'address_update', 'prepaid', 'rto'), JSON_ARRAY('en', 'hi', 'hinglish', 'ta'));
INSERT INTO brand_configs (brand, tone, allowed_actions_json, languages_json) VALUES
    ('Snitch', 'formal', JSON_ARRAY('reattempt', 'address_update', 'prepaid', 'rto'), JSON_ARRAY('en', 'hi', 'hinglish', 'ta'));
