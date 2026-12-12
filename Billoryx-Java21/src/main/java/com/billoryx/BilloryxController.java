package com.billoryx;

import jakarta.servlet.http.HttpSession;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Every endpoint is scoped by business_id (the logged-in business = "tenant"),
 * so Netflix can never see Spotify's data.
 *
 * Money rule used everywhere: subscriptions.monthly_amount = price per BILLING CYCLE
 * (yearly plan -> yearly price). MRR divides yearly plans by 12.
 */
@RestController
@RequestMapping("/api")
public class BilloryxController {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final Set<String> CYCLES = Set.of("MONTHLY", "YEARLY");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "PAST_DUE", "CANCELLED");

    private final JdbcTemplate db;
    private final DunningService dunning;

    public BilloryxController(JdbcTemplate db, DunningService dunning) {
        this.db = db;
        this.dunning = dunning;
    }

    // ------------------------------------------------------------------ helpers

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "UP", "application", "Billoryx");
    }

    private long tenant(HttpSession s) {
        Object id = s.getAttribute("businessId");
        if (id == null) throw err(HttpStatus.UNAUTHORIZED, "Please log in.");
        return ((Number) id).longValue();
    }

    private ResponseStatusException err(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.queryForList(sql, args)) {
            Map<String, Object> n = new LinkedHashMap<>();
            r.forEach((k, v) -> n.put(k.toLowerCase(Locale.ROOT), v));
            out.add(n);
        }
        return out;
    }

    private String hash(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Trimmed text of a JSON field, "" if missing. */
    private String text(Map<String, Object> b, String key) {
        Object v = b.get(key);
        return v == null ? "" : v.toString().trim();
    }

    /** Same as text() but null when empty (good for optional DB columns). */
    private String opt(Map<String, Object> b, String key) {
        String v = text(b, key);
        return v.isEmpty() ? null : v;
    }

    private long longOf(Object v, String field) {
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (Exception e) {
            throw err(HttpStatus.BAD_REQUEST, field + " is required and must be a number.");
        }
    }

    private BigDecimal dec(Object v, String field) {
        try {
            return new BigDecimal(String.valueOf(v).trim());
        } catch (Exception e) {
            throw err(HttpStatus.BAD_REQUEST, field + " must be a valid number.");
        }
    }

    private String cycleOf(Map<String, Object> b) {
        String c = text(b, "billingCycle").toUpperCase();
        if (c.isEmpty()) c = "MONTHLY";
        if (!CYCLES.contains(c)) throw err(HttpStatus.BAD_REQUEST, "billingCycle must be MONTHLY or YEARLY.");
        return c;
    }

    private String statusOf(Map<String, Object> b) {
        String st = text(b, "status").toUpperCase();
        if (st.isEmpty()) st = "ACTIVE";
        if (!STATUSES.contains(st)) throw err(HttpStatus.BAD_REQUEST, "status must be ACTIVE, PAST_DUE or CANCELLED.");
        return st;
    }

    private long count(String table, long t, String suffix) {
        Long n = db.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE business_id=?" + suffix, Long.class, t);
        return n == null ? 0 : n;
    }

    // ------------------------------------------------------------------ auth

    @PostMapping("/auth/login")
    public Map<String, Object> login(@RequestBody Map<String, String> b, HttpSession s) {
        String email = Objects.toString(b.get("email"), "").trim().toLowerCase();
        String pass = Objects.toString(b.get("password"), "");
        List<Map<String, Object>> u = rows("SELECT business_id,display_name,password_hash FROM business_users WHERE LOWER(email)=?", email);
        if (u.isEmpty() || !MessageDigest.isEqual(hash(pass).getBytes(StandardCharsets.UTF_8),
                String.valueOf(u.get(0).get("password_hash")).getBytes(StandardCharsets.UTF_8)))
            throw err(HttpStatus.UNAUTHORIZED, "Invalid email or password.");
        s.setAttribute("businessId", ((Number) u.get(0).get("business_id")).longValue());
        s.setAttribute("displayName", u.get(0).get("display_name"));
        return Map.of("authenticated", true, "name", String.valueOf(u.get(0).get("display_name")));
    }

    @GetMapping("/auth/me")
    public Map<String, Object> me(HttpSession s) {
        long id = tenant(s);
        List<Map<String, Object>> biz = rows("SELECT name FROM businesses WHERE id=?", id);
        return Map.of("authenticated", true,
                "name", Objects.toString(s.getAttribute("displayName"), "Business Admin"),
                "businessId", id,
                "businessName", biz.isEmpty() ? "" : String.valueOf(biz.get(0).get("name")));
    }

    @PostMapping("/auth/logout")
    public Map<String, Object> logout(HttpSession s) {
        s.invalidate();
        return Map.of("loggedOut", true);
    }

    // ------------------------------------------------------------------ business settings (what Netflix needs to connect)

    /** Webhook URL + API key that the business puts into its own backend. */
    @GetMapping("/business/integration")
    public Map<String, Object> integration(HttpSession s) {
        long t = tenant(s);
        Map<String, Object> b = rows("SELECT name,api_key FROM businesses WHERE id=?", t).get(0);
        return Map.of("businessId", t,
                "businessName", String.valueOf(b.get("name")),
                "webhookPath", "/api/webhooks/" + t + "/subscriber",
                "apiKey", String.valueOf(b.get("api_key")),
                "whatsappConfigured", dunning.isConfigured(t));
    }

    @PostMapping("/business/api-key/rotate")
    public Map<String, Object> rotateKey(HttpSession s) {
        long t = tenant(s);
        String key = "blx_" + UUID.randomUUID().toString().replace("-", "");
        db.update("UPDATE businesses SET api_key=? WHERE id=?", key, t);
        return Map.of("apiKey", key);
    }

    /** Business's own WhatsApp Cloud API details. Empty values = use the platform defaults. */
    @PutMapping("/business/whatsapp")
    public Map<String, Object> saveWhatsapp(@RequestBody Map<String, Object> b, HttpSession s) {
        long t = tenant(s);
        db.update("UPDATE businesses SET whatsapp_token=?,whatsapp_phone_number_id=?,whatsapp_template=? WHERE id=?",
                opt(b, "token"), opt(b, "phoneNumberId"), opt(b, "template"), t);
        return Map.of("saved", true, "whatsappConfigured", dunning.isConfigured(t));
    }

    // ------------------------------------------------------------------ customers

    @GetMapping("/customers")
    public List<Map<String, Object>> customers(HttpSession s) {
        return rows("SELECT id,name,email,phone,external_customer_id,whatsapp_consent FROM customers WHERE business_id=? ORDER BY id", tenant(s));
    }

    private long insertCustomer(long t, String name, String email, String phone, boolean consent, String external) {
        Map<String, Object> m = new HashMap<>();
        m.put("business_id", t);
        m.put("name", name);
        m.put("email", email);
        m.put("phone", phone);
        m.put("external_customer_id", external);
        m.put("whatsapp_consent", consent);
        return new SimpleJdbcInsert(db).withTableName("customers").usingGeneratedKeyColumns("id").executeAndReturnKey(m).longValue();
    }

    @PostMapping("/customers")
    public Map<String, Object> createCustomer(@RequestBody Map<String, Object> b, HttpSession s) {
        long t = tenant(s);
        String name = text(b, "name");
        if (name.isBlank()) throw err(HttpStatus.BAD_REQUEST, "Customer name is required.");
        long id = insertCustomer(t, name, opt(b, "email"), opt(b, "phone"), Boolean.parseBoolean(text(b, "whatsappConsent")), null);
        return rows("SELECT id,name,email,phone,external_customer_id,whatsapp_consent FROM customers WHERE id=? AND business_id=?", id, t).get(0);
    }

    @DeleteMapping("/customers/{id}")
    public Map<String, Object> deleteCustomer(@PathVariable long id, HttpSession s) {
        long t = tenant(s);
        Integer n = db.queryForObject(
                "SELECT (SELECT COUNT(*) FROM subscriptions WHERE business_id=? AND customer_id=?)"
              + "+(SELECT COUNT(*) FROM invoices WHERE business_id=? AND customer_id=?)", Integer.class, t, id, t, id);
        if (n != null && n > 0)
            throw err(HttpStatus.CONFLICT, "Customer has billing history and cannot be deleted. Cancel the subscription instead.");
        if (db.update("DELETE FROM customers WHERE id=? AND business_id=?", id, t) == 0)
            throw err(HttpStatus.NOT_FOUND, "Customer not found.");
        return Map.of("deleted", true);
    }

    // ------------------------------------------------------------------ subscriptions

    private static final String SUB_SELECT =
            "SELECT s.*,c.name AS customer_name,c.phone,c.whatsapp_consent FROM subscriptions s "
          + "JOIN customers c ON c.id=s.customer_id AND c.business_id=s.business_id ";

    @GetMapping("/subscriptions")
    public List<Map<String, Object>> subscriptions(HttpSession s) {
        return rows(SUB_SELECT + "WHERE s.business_id=? ORDER BY s.id", tenant(s));
    }

    private long insertSubscription(long t, long customer, String plan, BigDecimal amount, String cycle, String status, String externalSub) {
        Map<String, Object> m = new HashMap<>();
        m.put("business_id", t);
        m.put("customer_id", customer);
        m.put("plan_name", plan);
        m.put("monthly_amount", amount);
        m.put("billing_cycle", cycle);
        m.put("status", status);
        m.put("external_subscription_id", externalSub);
        m.put("past_due_since", status.equals("PAST_DUE") ? LocalDate.now() : null);
        m.put("created_at", LocalDate.now());
        return new SimpleJdbcInsert(db).withTableName("subscriptions").usingGeneratedKeyColumns("id").executeAndReturnKey(m).longValue();
    }

    /**
     * The ONLY place that changes a subscription's status, so dunning state is always consistent:
     *  - PAST_DUE  : the dunning clock starts today (and is NOT reset if it was already past due)
     *  - ACTIVE    : dunning stops; PAST_DUE -> ACTIVE counts as "revenue recovered"
     *  - CANCELLED : dunning stops
     */
    private void setStatus(long t, long id, String status) {
        List<String> old = db.queryForList("SELECT status FROM subscriptions WHERE id=? AND business_id=?", String.class, id, t);
        if (old.isEmpty()) throw err(HttpStatus.NOT_FOUND, "Subscription not found.");
        if (status.equals("PAST_DUE")) {
            db.update("UPDATE subscriptions SET status='PAST_DUE',past_due_since=COALESCE(past_due_since,CURRENT_DATE) WHERE id=? AND business_id=?", id, t);
        } else {
            db.update("UPDATE subscriptions SET status=?,past_due_since=NULL,last_reminder_day=0 WHERE id=? AND business_id=?", status, id, t);
            if ("PAST_DUE".equals(old.get(0)) && status.equals("ACTIVE"))
                dunning.logAttempt(t, id, "RECOVERED", "PAYMENT_RECEIVED");
        }
    }

    /** Manually add a subscription for an existing customer. */
    @PostMapping("/subscriptions")
    public Map<String, Object> createSubscription(@RequestBody Map<String, Object> b, HttpSession s) {
        long t = tenant(s);
        long customer = longOf(b.get("customerId"), "customerId");
        Integer n = db.queryForObject("SELECT COUNT(*) FROM customers WHERE id=? AND business_id=?", Integer.class, customer, t);
        if (n == null || n == 0) throw err(HttpStatus.NOT_FOUND, "Customer not found.");
        String plan = text(b, "planName");
        if (plan.isEmpty()) throw err(HttpStatus.BAD_REQUEST, "planName is required.");
        BigDecimal amount = dec(b.get("amount") != null ? b.get("amount") : b.get("monthlyAmount"), "amount");
        if (amount.signum() < 0) throw err(HttpStatus.BAD_REQUEST, "amount cannot be negative.");
        long id = insertSubscription(t, customer, plan, amount, cycleOf(b), statusOf(b), null);
        return rows(SUB_SELECT + "WHERE s.id=? AND s.business_id=?", id, t).get(0);
    }

    /** Change status: {"status":"PAST_DUE"} starts dunning, {"status":"ACTIVE"} stops it. */
    @PostMapping("/subscriptions/{id}/status")
    @Transactional
    public Map<String, Object> changeStatus(@PathVariable long id, @RequestBody Map<String, Object> b, HttpSession s) {
        long t = tenant(s);
        setStatus(t, id, statusOf(b));
        return rows(SUB_SELECT + "WHERE s.id=? AND s.business_id=?", id, t).get(0);
    }

    // ------------------------------------------------------------------ analytics

    @GetMapping("/dashboard")
    public Map<String, Object> dashboard(HttpSession s) {
        return analytics(s);
    }

    @GetMapping("/analytics")
    public Map<String, Object> analytics(HttpSession s) {
        long t = tenant(s);
        BigDecimal mrr = db.queryForObject(
                "SELECT COALESCE(SUM(CASE WHEN billing_cycle='YEARLY' THEN monthly_amount/12 ELSE monthly_amount END),0) "
              + "FROM subscriptions WHERE business_id=? AND status='ACTIVE'", BigDecimal.class, t).setScale(2, RoundingMode.HALF_UP);
        BigDecimal recovered = db.queryForObject(
                "SELECT COALESCE(SUM(s.monthly_amount),0) FROM payment_attempts a "
              + "JOIN subscriptions s ON s.id=a.subscription_id AND s.business_id=a.business_id "
              + "WHERE a.business_id=? AND a.result='RECOVERED'", BigDecimal.class, t);
        BigDecimal atRisk = db.queryForObject(
                "SELECT COALESCE(SUM(monthly_amount),0) FROM subscriptions WHERE business_id=? AND status='PAST_DUE'", BigDecimal.class, t);

        long total = count("subscriptions", t, "");
        long active = count("subscriptions", t, " AND status='ACTIVE'");
        long due = count("subscriptions", t, " AND status='PAST_DUE'");
        long cancel = count("subscriptions", t, " AND status='CANCELLED'");
        double churn = total == 0 ? 0 : Math.round(cancel * 1000.0 / total) / 10.0;

        List<Map<String, Object>> growth = rows(
                "SELECT FORMATDATETIME(created_at,'yyyy-MM') AS month,COUNT(DISTINCT customer_id) AS customers "
              + "FROM subscriptions WHERE business_id=? GROUP BY FORMATDATETIME(created_at,'yyyy-MM') ORDER BY month", t);
        List<Map<String, Object>> revenue = rows(
                "SELECT FORMATDATETIME(created_at,'yyyy-MM') AS month,SUM(total) AS revenue "
              + "FROM invoices WHERE business_id=? GROUP BY FORMATDATETIME(created_at,'yyyy-MM') ORDER BY month", t);

        return Map.ofEntries(
                Map.entry("mrr", mrr),
                Map.entry("arr", mrr.multiply(BigDecimal.valueOf(12))),
                Map.entry("churn", churn),
                Map.entry("activeSubscriptions", active),
                Map.entry("pastDueSubscriptions", due),
                Map.entry("cancelledSubscriptions", cancel),
                Map.entry("subscriptionCount", total),
                Map.entry("customerCount", count("customers", t, "")),
                Map.entry("invoiceCount", count("invoices", t, "")),
                Map.entry("customerGrowth", growth),
                Map.entry("monthlyRevenue", revenue),
                Map.entry("revenueRecovered", recovered),
                Map.entry("revenueAtRisk", atRisk));
    }

    // ------------------------------------------------------------------ invoices

    /**
     * Invoice rules (same logic for /validate and for saving, so what you preview is what you save):
     *  - the subscription must belong to this business; customer + billing cycle come FROM the subscription
     *  - subtotal defaults to the subscription's price; invoiceNumber is auto-generated if blank
     *  - total is always calculated by the server (subtotal - discount)
     */
    private record Draft(long customerId, long subscriptionId, String number, BigDecimal subtotal, BigDecimal discount,
                         BigDecimal total, String cycle, List<Map<String, Object>> checks, String problem) {
        boolean passed() { return problem == null; }
    }

    private Map<String, Object> check(String name, boolean passed, String message, boolean blocking) {
        return Map.of("name", name, "passed", passed, "message", message, "blocking", blocking);
    }

    private String nextInvoiceNumber(long t) {
        long n = count("invoices", t, "") + 1;
        String no;
        do {
            no = String.format("INV-%d-%04d", LocalDate.now().getYear(), n++);
        } while (invoiceExists(t, no));
        return no;
    }

    private boolean invoiceExists(long t, String no) {
        Integer d = db.queryForObject("SELECT COUNT(*) FROM invoices WHERE business_id=? AND invoice_number=?", Integer.class, t, no);
        return d != null && d > 0;
    }

    private Draft prepare(long t, Map<String, Object> b) {
        long subId = longOf(b.get("subscriptionId"), "subscriptionId");
        List<Map<String, Object>> l = rows("SELECT customer_id,monthly_amount,billing_cycle,status FROM subscriptions WHERE id=? AND business_id=?", subId, t);
        if (l.isEmpty()) throw err(HttpStatus.NOT_FOUND, "Subscription not found.");
        Map<String, Object> sub = l.get(0);

        long customerId = ((Number) sub.get("customer_id")).longValue();
        BigDecimal plan = new BigDecimal(sub.get("monthly_amount").toString());
        String cycle = sub.get("billing_cycle").toString();
        boolean cancelled = "CANCELLED".equals(sub.get("status"));

        BigDecimal subtotal = text(b, "subtotal").isEmpty() ? plan : dec(b.get("subtotal"), "subtotal");
        BigDecimal discount = text(b, "discountPercent").isEmpty() ? BigDecimal.ZERO : dec(b.get("discountPercent"), "discountPercent");
        String number = text(b, "invoiceNumber");
        if (number.isEmpty()) number = nextInvoiceNumber(t);

        boolean discountOk = discount.signum() >= 0 && discount.compareTo(HUNDRED) <= 0 && subtotal.signum() > 0;
        BigDecimal total = discountOk
                ? subtotal.subtract(subtotal.multiply(discount).divide(HUNDRED, 2, RoundingMode.HALF_UP)).setScale(2, RoundingMode.HALF_UP)
                : subtotal;
        boolean totalOk = text(b, "total").isEmpty() || dec(b.get("total"), "total").compareTo(total) == 0;
        boolean customerOk = text(b, "customerId").isEmpty() || longOf(b.get("customerId"), "customerId") == customerId;

        BigDecimal change = plan.signum() > 0
                ? subtotal.subtract(plan).abs().multiply(HUNDRED).divide(plan, 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        boolean spike = change.compareTo(BigDecimal.valueOf(20)) > 0;

        List<Map<String, Object>> checks = List.of(
                check("Subscription belongs to customer", customerOk && !cancelled,
                        cancelled ? "Subscription is cancelled." : customerOk ? "Customer matches the subscription." : "Customer does not match this subscription.", true),
                check("Duplicate Detection", !invoiceExists(t, number), "Invoice number " + number + " is unique.", true),
                check("Plan & Discount Math", discountOk && totalOk, "Expected total: ₹" + total, true),
                check(">20% Price Spike Alert", !spike,
                        spike ? "Subtotal differs " + change + "% from the plan price (₹" + plan + ")." : "Subtotal is close to the plan price (₹" + plan + ").", false));

        String problem = checks.stream()
                .filter(c -> Boolean.TRUE.equals(c.get("blocking")) && Boolean.FALSE.equals(c.get("passed")))
                .map(c -> c.get("name") + ": " + c.get("message")).findFirst().orElse(null);
        return new Draft(customerId, subId, number, subtotal, discount, total, cycle, checks, problem);
    }

    @GetMapping("/invoices")
    public List<Map<String, Object>> invoices(HttpSession s) {
        return rows("SELECT i.*,c.name AS customer_name,s.plan_name FROM invoices i "
                  + "JOIN customers c ON c.id=i.customer_id AND c.business_id=i.business_id "
                  + "LEFT JOIN subscriptions s ON s.id=i.subscription_id AND s.business_id=i.business_id "
                  + "WHERE i.business_id=? ORDER BY i.id DESC", tenant(s));
    }

    @PostMapping("/invoices/validate")
    public Map<String, Object> validate(@RequestBody Map<String, Object> b, HttpSession s) {
        Draft d = prepare(tenant(s), b);
        return Map.of("passed", d.passed(), "checks", d.checks(), "expectedTotal", d.total(),
                "invoiceNumber", d.number(), "subtotal", d.subtotal());
    }

    @PostMapping("/invoices")
    public Map<String, Object> invoice(@RequestBody Map<String, Object> b, HttpSession s) {
        long t = tenant(s);
        Draft d = prepare(t, b);
        if (!d.passed()) throw err(HttpStatus.BAD_REQUEST, "Invoice not saved. " + d.problem());
        try {
            db.update("INSERT INTO invoices(business_id,customer_id,subscription_id,invoice_number,subtotal,discount_percent,total,billing_cycle,status,created_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    t, d.customerId(), d.subscriptionId(), d.number(), d.subtotal(), d.discount(), d.total(), d.cycle(), "ISSUED", LocalDate.now());
        } catch (DuplicateKeyException e) {
            throw err(HttpStatus.CONFLICT, "Invoice number already exists.");
        }
        return Map.of("saved", true, "invoiceNumber", d.number(), "total", d.total(), "billingCycle", d.cycle());
    }

    /** Mark an invoice paid. If its subscription was PAST_DUE, dunning stops and the amount counts as recovered. */
    @PostMapping("/invoices/{id}/pay")
    @Transactional
    public Map<String, Object> pay(@PathVariable long id, HttpSession s) {
        long t = tenant(s);
        List<Map<String, Object>> l = rows(
                "SELECT i.subscription_id,i.status,s.status AS sub_status FROM invoices i "
              + "JOIN subscriptions s ON s.id=i.subscription_id AND s.business_id=i.business_id WHERE i.id=? AND i.business_id=?", id, t);
        if (l.isEmpty()) throw err(HttpStatus.NOT_FOUND, "Invoice not found.");
        if ("PAID".equals(l.get(0).get("status"))) throw err(HttpStatus.CONFLICT, "Invoice is already paid.");
        db.update("UPDATE invoices SET status='PAID',paid_at=? WHERE id=? AND business_id=?", LocalDateTime.now(), id, t);
        if ("PAST_DUE".equals(l.get(0).get("sub_status")))
            setStatus(t, ((Number) l.get(0).get("subscription_id")).longValue(), "ACTIVE");
        return Map.of("paid", true);
    }

    // ------------------------------------------------------------------ dunning

    @GetMapping("/dunning/attempts")
    public List<Map<String, Object>> attempts(HttpSession s) {
        return rows("SELECT a.*,c.name AS customer_name FROM payment_attempts a "
                  + "JOIN subscriptions s ON s.id=a.subscription_id AND s.business_id=a.business_id "
                  + "JOIN customers c ON c.id=s.customer_id AND c.business_id=s.business_id "
                  + "WHERE a.business_id=? ORDER BY a.attempted_at DESC", tenant(s));
    }

    @GetMapping("/dunning/paid")
    public List<Map<String, Object>> paid(HttpSession s) {
        return rows("SELECT s.id,s.plan_name,s.billing_cycle,s.monthly_amount,c.name AS customer_name,c.phone FROM subscriptions s "
                  + "JOIN customers c ON c.id=s.customer_id AND c.business_id=s.business_id "
                  + "WHERE s.business_id=? AND s.status='ACTIVE' ORDER BY c.name", tenant(s));
    }

    @GetMapping("/dunning/past-due")
    public List<Map<String, Object>> pastDue(HttpSession s) {
        return rows("SELECT s.id,s.plan_name,s.billing_cycle,s.monthly_amount,s.retry_count,s.past_due_since,s.last_reminder_day,"
                  + "DATEDIFF('DAY',s.past_due_since,CURRENT_DATE) AS overdue_days,c.name AS customer_name,c.phone,c.whatsapp_consent "
                  + "FROM subscriptions s JOIN customers c ON c.id=s.customer_id AND c.business_id=s.business_id "
                  + "WHERE s.business_id=? AND s.status='PAST_DUE' ORDER BY s.past_due_since", tenant(s));
    }

    /** Manual "Send reminder" button. Same sending code as the daily scheduler. */
    @PostMapping("/dunning/{id}/remind")
    public Map<String, Object> remind(@PathVariable long id, HttpSession s) {
        long t = tenant(s);
        List<Map<String, Object>> l = rows(
                "SELECT DATEDIFF('DAY',s.past_due_since,CURRENT_DATE) AS overdue_days,c.name,c.phone,c.whatsapp_consent "
              + "FROM subscriptions s JOIN customers c ON c.id=s.customer_id AND c.business_id=s.business_id "
              + "WHERE s.id=? AND s.business_id=? AND s.status='PAST_DUE'", id, t);
        if (l.isEmpty()) throw err(HttpStatus.NOT_FOUND, "Past Due subscription not found.");
        Map<String, Object> r = l.get(0);

        if (!Boolean.TRUE.equals(r.get("whatsapp_consent")))
            throw err(HttpStatus.BAD_REQUEST, "Customer has not consented to WhatsApp reminders.");
        if (!dunning.isConfigured(t))
            throw err(HttpStatus.SERVICE_UNAVAILABLE, "WhatsApp is not configured. Save your Cloud API token and phone-number ID in Settings (PUT /api/business/whatsapp).");
        if (dunning.normalizePhone(Objects.toString(r.get("phone"), "")).isBlank())
            throw err(HttpStatus.BAD_REQUEST, "Subscriber phone number is missing.");

        long overdue = r.get("overdue_days") == null ? 0 : ((Number) r.get("overdue_days")).longValue();
        try {
            dunning.sendReminder(t, id, Objects.toString(r.get("phone"), ""), Objects.toString(r.get("name"), ""), overdue, "WHATSAPP");
        } catch (Exception e) {
            throw err(HttpStatus.BAD_GATEWAY, "WhatsApp send failed: " + e.getMessage());
        }
        return Map.of("sent", true, "message", "WhatsApp reminder accepted by Meta.");
    }

    // ------------------------------------------------------------------ webhook: Netflix's backend calls this

    /**
     * Netflix's backend calls this whenever something changes:
     *   new purchase  -> status ACTIVE
     *   payment failed / not renewed -> status PAST_DUE   (dunning starts)
     *   renewed / paid -> status ACTIVE                   (dunning stops, counted as recovered)
     *   cancelled -> status CANCELLED
     * Safe to call many times with the same data (idempotent).
     */
    @PostMapping("/webhooks/{businessId}/subscriber")
    @Transactional
    public Map<String, Object> subscriber(@PathVariable long businessId,
                                          @RequestHeader(value = "X-Billoryx-Api-Key", required = false) String key,
                                          @RequestBody Map<String, Object> b) {
        List<String> keys = db.queryForList("SELECT api_key FROM businesses WHERE id=?", String.class, businessId);
        if (keys.isEmpty() || !MessageDigest.isEqual(keys.get(0).getBytes(StandardCharsets.UTF_8),
                Objects.toString(key, "").getBytes(StandardCharsets.UTF_8)))
            throw err(HttpStatus.UNAUTHORIZED, "Invalid business API key.");

        String external = text(b, "externalCustomerId");
        if (external.isBlank()) throw err(HttpStatus.BAD_REQUEST, "externalCustomerId is required.");
        String externalSub = text(b, "externalSubscriptionId");
        if (externalSub.isBlank()) throw err(HttpStatus.BAD_REQUEST, "externalSubscriptionId is required.");

        String status = statusOf(b);
        String cycle = cycleOf(b);
        BigDecimal amount = dec(b.get("monthlyAmount") != null ? b.get("monthlyAmount") : b.getOrDefault("amount", "0"), "monthlyAmount");
        if (amount.signum() < 0) throw err(HttpStatus.BAD_REQUEST, "monthlyAmount cannot be negative.");
        String plan = text(b, "planName").isEmpty() ? "Subscription" : text(b, "planName");
        String name = text(b, "name").isEmpty() ? "Subscriber" : text(b, "name");
        boolean consent = Boolean.parseBoolean(text(b, "whatsappConsent"));

        // customer: update if we already know this externalCustomerId, else create
        List<Long> cust = db.queryForList("SELECT id FROM customers WHERE business_id=? AND external_customer_id=?", Long.class, businessId, external);
        long customer;
        if (cust.isEmpty()) {
            customer = insertCustomer(businessId, name, opt(b, "email"), opt(b, "phone"), consent, external);
        } else {
            customer = cust.get(0);
            db.update("UPDATE customers SET name=?,email=?,phone=?,whatsapp_consent=? WHERE id=? AND business_id=?",
                    name, opt(b, "email"), opt(b, "phone"), consent, customer, businessId);
        }

        // subscription: update if known (created_at and the dunning clock are kept), else create
        List<Long> subs = db.queryForList("SELECT id FROM subscriptions WHERE business_id=? AND external_subscription_id=?", Long.class, businessId, externalSub);
        long subId;
        if (subs.isEmpty()) {
            subId = insertSubscription(businessId, customer, plan, amount, cycle, status, externalSub);
        } else {
            subId = subs.get(0);
            db.update("UPDATE subscriptions SET customer_id=?,plan_name=?,monthly_amount=?,billing_cycle=? WHERE id=? AND business_id=?",
                    customer, plan, amount, cycle, subId, businessId);
            setStatus(businessId, subId, status);
        }
        return Map.of("synced", true, "customerId", customer, "subscriptionId", subId, "status", status,
                "message", "Subscriber and subscription synced to Billoryx.");
    }
}
