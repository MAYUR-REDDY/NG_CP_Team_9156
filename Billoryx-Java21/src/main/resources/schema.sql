-- One row per client company that buys Billoryx (Netflix, Spotify, ...)
CREATE TABLE IF NOT EXISTS businesses (
  id                        BIGINT AUTO_INCREMENT PRIMARY KEY,
  name                      VARCHAR(150) NOT NULL,
  api_key                   VARCHAR(100) NOT NULL UNIQUE,
  whatsapp_token            VARCHAR(600),
  whatsapp_phone_number_id  VARCHAR(50),
  whatsapp_template         VARCHAR(100)
);

-- Staff logins of a business
CREATE TABLE IF NOT EXISTS business_users (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  business_id    BIGINT NOT NULL,
  email          VARCHAR(200) NOT NULL UNIQUE,
  display_name   VARCHAR(150),
  password_hash  VARCHAR(100) NOT NULL,
  FOREIGN KEY (business_id) REFERENCES businesses(id)
);

-- The business's own end users (Netflix viewers)
CREATE TABLE IF NOT EXISTS customers (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  business_id           BIGINT NOT NULL,
  name                  VARCHAR(150) NOT NULL,
  email                 VARCHAR(200),
  phone                 VARCHAR(30),
  external_customer_id  VARCHAR(100),
  whatsapp_consent      BOOLEAN DEFAULT FALSE,
  FOREIGN KEY (business_id) REFERENCES businesses(id),
  UNIQUE (business_id, external_customer_id)
);

-- monthly_amount = price charged per billing cycle
-- (so for a YEARLY plan it is the yearly price; MRR divides it by 12)
CREATE TABLE IF NOT EXISTS subscriptions (
  id                        BIGINT AUTO_INCREMENT PRIMARY KEY,
  business_id               BIGINT NOT NULL,
  customer_id               BIGINT NOT NULL,
  plan_name                 VARCHAR(100),
  monthly_amount            DECIMAL(12,2) NOT NULL DEFAULT 0,
  billing_cycle             VARCHAR(10) NOT NULL DEFAULT 'MONTHLY',
  status                    VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  retry_count               INT DEFAULT 0,
  external_subscription_id  VARCHAR(100),
  past_due_since            DATE,
  last_reminder_day         INT DEFAULT 0,
  created_at                DATE DEFAULT CURRENT_DATE,
  FOREIGN KEY (business_id) REFERENCES businesses(id),
  FOREIGN KEY (customer_id) REFERENCES customers(id),
  UNIQUE (business_id, external_subscription_id)
);

CREATE TABLE IF NOT EXISTS invoices (
  id                BIGINT AUTO_INCREMENT PRIMARY KEY,
  business_id       BIGINT NOT NULL,
  customer_id       BIGINT NOT NULL,
  subscription_id   BIGINT NOT NULL,
  invoice_number    VARCHAR(50) NOT NULL,
  subtotal          DECIMAL(12,2) NOT NULL,
  discount_percent  DECIMAL(5,2) DEFAULT 0,
  total             DECIMAL(12,2) NOT NULL,
  billing_cycle     VARCHAR(10),
  status            VARCHAR(20) DEFAULT 'ISSUED',
  created_at        DATE DEFAULT CURRENT_DATE,
  paid_at           TIMESTAMP,
  FOREIGN KEY (business_id) REFERENCES businesses(id),
  FOREIGN KEY (subscription_id) REFERENCES subscriptions(id),
  UNIQUE (business_id, invoice_number)
);

-- Dunning log: reminders sent, recoveries
CREATE TABLE IF NOT EXISTS payment_attempts (
  id                BIGINT AUTO_INCREMENT PRIMARY KEY,
  business_id       BIGINT NOT NULL,
  subscription_id   BIGINT NOT NULL,
  attempt_number    INT,
  result            VARCHAR(30),
  reminder_channel  VARCHAR(50),
  attempted_at      TIMESTAMP,
  FOREIGN KEY (business_id) REFERENCES businesses(id),
  FOREIGN KEY (subscription_id) REFERENCES subscriptions(id)
);
