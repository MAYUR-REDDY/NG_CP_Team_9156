# Billoryx — Java 21 / VS Code

B2B subscription billing and revenue operations MVP. A business (for example, a streaming platform) signs into its own workspace. Its end subscribers are synced from the business's app into Billoryx and appear in the Paid/Active and Past Due views.

## Stack
Java 21, Spring Boot 3.4.5, Maven, HTML, CSS, JavaScript, JDBC, H2 file database.

## Run
1. Install JDK 21, Maven 3.9+ and VS Code Extension Pack for Java.
2. Extract the ZIP and open `Billoryx-Java21` in VS Code.
3. Run `mvn spring-boot:run`.
4. Open http://localhost:8080.

Demo login:
- Email: `admin@demo.com`
- Password: `Billoryx@123`

The demo tenant and demo API key are seeded for local evaluation. Change both before sharing or deploying. The demo password is a SHA-256 example, not a production password-storage design. Replace with Spring Security + BCrypt/Argon2, CSRF protection, secure cookie settings, rate limiting, and a proper tenant onboarding/admin workflow before production.

## Main changes
- Login screen and session-based business workspace; API reads/writes use the logged-in business ID rather than a hard-coded ID.
- Top navigation and global table search; no left sidebar and no Conflict section.
- Subscriber records are distinct from the business account. Business app can sync subscriber and subscription events using the webhook below.
- Dunning has separate Past Due and Paid/Active views. Reminder actions require WhatsApp consent.
- Monthly and Yearly billing cycle selection is present on invoices; subscriptions display their billing cycle. `monthlyAmount` in the sync payload is the normalized monthly price used for MRR (yearly total / 12).
- Analytics include database-backed MRR, ARR, churn, subscription counts and month-wise subscriber growth. The charts are compact dashboard visualizations, not a full Power BI replacement.
- WhatsApp Cloud API send endpoint plus a scheduled day 1 / day 3 / day 7 reminder job. It sends approved template messages only when credentials are configured and subscriber consent is true.

## Sync subscribers from the business app
The business's backend should call this endpoint when a subscriber account/subscription is created or its status changes. Do not call it directly from browser JavaScript; keep the API key on the business server.

`POST /api/webhooks/1/subscriber`
Header: `X-Billoryx-Api-Key: demo-business-api-key-change-me`

Example JSON:
```json
{
  "externalCustomerId": "netflix-user-1001",
  "externalSubscriptionId": "netflix-sub-9001",
  "name": "Subscriber Name",
  "email": "subscriber@example.com",
  "phone": "+919876543210",
  "whatsappConsent": true,
  "planName": "Premium",
  "billingCycle": "MONTHLY",
  "monthlyAmount": 649,
  "status": "ACTIVE"
}
```
Use `status: "PAST_DUE"` when a renewal fails and `status: "ACTIVE"` after successful payment. The external customer and subscription IDs make sync calls idempotent for the same business. For a new business, provision its `businesses` and `business_users` records and issue a unique API key; the included demo account is pre-seeded.

## WhatsApp Cloud API setup
Configure environment variables before running the app:

PowerShell:
```powershell
$env:WHATSAPP_TOKEN="YOUR_META_PERMANENT_ACCESS_TOKEN"
$env:WHATSAPP_PHONE_NUMBER_ID="YOUR_PHONE_NUMBER_ID"
$env:WHATSAPP_TEMPLATE="billoryx_payment_reminder"
mvn spring-boot:run
```

Create/approve the named WhatsApp Business template in Meta WhatsApp Manager. The template must have one body text parameter for the subscriber name, and the phone number must be stored in international E.164 format. Set the scheduled job time with `WHATSAPP_REMINDER_CRON` if needed (default 9:00 AM server time). Manual send is available in the Past Due tab. Meta may reject messages if the template, consent, phone number, or account setup is invalid.

## Important limitations
This is still an academic MVP, not a production billing platform. Payment retries/charges are not connected to a payment gateway; a Past Due record must be synced from the business payment system. WhatsApp automation is real only after valid Meta Cloud API credentials, phone number ID, approved template, and opt-in are configured. The scheduled job checks Past Due subscriptions daily for day 1/3/7. Analytics are based on the data synced into this workspace. For production, add verified webhook signatures, event audit/idempotency, robust tenant provisioning, authorization roles, password hashing with BCrypt/Argon2, CSRF and session hardening, retry/backoff/monitoring, tests, and a payment provider.

## Useful endpoints
- `POST /api/auth/login`, `GET /api/auth/me`, `POST /api/auth/logout`
- `GET /api/customers`, `POST /api/customers`
- `GET /api/subscriptions`, `GET /api/invoices`, `POST /api/invoices/validate`, `POST /api/invoices`
- `GET /api/dunning/paid`, `GET /api/dunning/past-due`, `POST /api/dunning/{id}/remind`
- `GET /api/analytics`, `GET /api/dashboard`
- `POST /api/webhooks/{businessId}/subscriber`
