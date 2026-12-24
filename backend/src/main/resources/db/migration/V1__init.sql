-- MySQL 8; also runs on H2 in MySQL mode. All timestamps are UTC.

CREATE TABLE shipments (
    awb                VARCHAR(64)    NOT NULL,
    ndr_id             VARCHAR(64)    NOT NULL,
    brand              VARCHAR(100)   NOT NULL,
    reason_code        VARCHAR(64)    NOT NULL,
    courier_remark     VARCHAR(1000),
    attempt_no         INT            NOT NULL,
    attempted_at       DATETIME(6)    NOT NULL,
    payment_mode       VARCHAR(20)    NOT NULL,
    cod_amount         DECIMAL(10, 2),
    customer_name      VARCHAR(200)   NOT NULL,
    customer_phone     VARCHAR(32)    NOT NULL,
    preferred_language VARCHAR(16),
    address_line1      VARCHAR(500)   NOT NULL,
    address_landmark   VARCHAR(255),
    address_city       VARCHAR(100)   NOT NULL,
    address_pincode    VARCHAR(10)    NOT NULL,
    items_json         JSON,
    tms_status         VARCHAR(64)    NOT NULL,
    opted_out          BOOLEAN        NOT NULL DEFAULT FALSE,
    created_at         DATETIME(6)    NOT NULL,
    updated_at         DATETIME(6)    NOT NULL,
    PRIMARY KEY (awb)
);
CREATE INDEX idx_shipments_brand ON shipments (brand);
CREATE INDEX idx_shipments_reason_code ON shipments (reason_code);

CREATE TABLE conversations (
    id                  VARCHAR(36)    NOT NULL,
    awb                 VARCHAR(64)    NOT NULL,
    tms_api_key         VARCHAR(255)   NOT NULL,
    state               VARCHAR(32)    NOT NULL,
    language            VARCHAR(16),
    pending_action_json JSON,
    reminder_sent       BOOLEAN        NOT NULL DEFAULT FALSE,
    human_takeover      BOOLEAN        NOT NULL DEFAULT FALSE,
    outcome             VARCHAR(64),
    input_tokens        BIGINT         NOT NULL DEFAULT 0,
    output_tokens       BIGINT         NOT NULL DEFAULT 0,
    estimated_cost_inr  DECIMAL(10, 4) NOT NULL DEFAULT 0,
    created_at          DATETIME(6)    NOT NULL,
    updated_at          DATETIME(6)    NOT NULL,
    resolved_at         DATETIME(6),
    PRIMARY KEY (id),
    CONSTRAINT fk_conversations_shipment FOREIGN KEY (awb) REFERENCES shipments (awb)
);
CREATE INDEX idx_conversations_state ON conversations (state);
CREATE INDEX idx_conversations_awb ON conversations (awb);

CREATE TABLE messages (
    id              BIGINT        NOT NULL AUTO_INCREMENT,
    conversation_id VARCHAR(36)   NOT NULL,
    sender          VARCHAR(16)   NOT NULL,
    content         VARCHAR(4000) NOT NULL,
    masked_content  VARCHAR(4000),
    created_at      DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_messages_conversation FOREIGN KEY (conversation_id) REFERENCES conversations (id)
);
CREATE INDEX idx_messages_conversation_created ON messages (conversation_id, created_at);

CREATE TABLE tms_write_jobs (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    conversation_id VARCHAR(36)  NOT NULL,
    awb             VARCHAR(64)  NOT NULL,
    action_type     VARCHAR(32)  NOT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    payload_json    JSON         NOT NULL,
    status          VARCHAR(16)  NOT NULL,
    attempts        INT          NOT NULL DEFAULT 0,
    last_error      VARCHAR(2000),
    response_json   JSON,
    created_at      DATETIME(6)  NOT NULL,
    updated_at      DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_tms_write_jobs_idempotency_key UNIQUE (idempotency_key),
    CONSTRAINT fk_tms_write_jobs_conversation FOREIGN KEY (conversation_id) REFERENCES conversations (id)
);

CREATE TABLE shipment_timeline (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    awb             VARCHAR(64) NOT NULL,
    conversation_id VARCHAR(36),
    event_type      VARCHAR(64) NOT NULL,
    actor           VARCHAR(16) NOT NULL,
    detail_json     JSON,
    created_at      DATETIME(6) NOT NULL,
    PRIMARY KEY (id)
);
CREATE INDEX idx_shipment_timeline_awb_created ON shipment_timeline (awb, created_at);
