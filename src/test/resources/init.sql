CREATE TABLE customers (
    id BIGSERIAL PRIMARY KEY,
    email VARCHAR(255) NOT NULL,
    display_name VARCHAR(120),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX customers_email_uidx ON customers (email);

CREATE TABLE orders (
    id BIGSERIAL PRIMARY KEY,
    customer_id BIGINT NOT NULL REFERENCES customers(id),
    status VARCHAR(32) NOT NULL,
    total NUMERIC(12, 2) NOT NULL,
    notes TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX orders_customer_id_idx ON orders (customer_id);
CREATE INDEX orders_status_created_at_idx ON orders (status, created_at);

INSERT INTO customers (email, display_name)
SELECT 'customer-' || number || '@example.com', 'Customer ' || number
FROM generate_series(1, 50) AS number;

INSERT INTO orders (customer_id, status, total, notes)
SELECT
    ((number - 1) % 50) + 1,
    CASE WHEN number % 3 = 0 THEN 'PAID' ELSE 'PENDING' END,
    number * 1.25,
    CASE WHEN number % 5 = 0 THEN 'priority' END
FROM generate_series(1, 500) AS number;

CREATE SCHEMA reporting;

CREATE TABLE reporting.daily_totals (
    report_date DATE PRIMARY KEY,
    total NUMERIC(12, 2) NOT NULL
);

INSERT INTO reporting.daily_totals(report_date, total)
VALUES (CURRENT_DATE, 123.45);
