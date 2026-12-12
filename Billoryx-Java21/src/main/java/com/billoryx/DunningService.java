package com.billoryx;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class DunningService {

    private final JdbcTemplate db;
    private final String globalToken;
    private final String globalPhoneNumberId;
    private final String globalTemplate;
    private final String language;
    private final String defaultCountryCode;
    private final HttpClient httpClient;

    public DunningService(
            JdbcTemplate db,
            @Value("${billoryx.whatsapp.token:}") String globalToken,
            @Value("${billoryx.whatsapp.phone-number-id:}") String globalPhoneNumberId,
            @Value("${billoryx.whatsapp.template:billoryx_payment_reminder}") String globalTemplate,
            @Value("${billoryx.whatsapp.language:en_US}") String language,
            @Value("${billoryx.whatsapp.default-country-code:91}") String defaultCountryCode) {
        this.db = db;
        this.globalToken = globalToken;
        this.globalPhoneNumberId = globalPhoneNumberId;
        this.globalTemplate = globalTemplate;
        this.language = language;
        this.defaultCountryCode = defaultCountryCode;
        this.httpClient = HttpClient.newHttpClient();
    }

    public boolean isConfigured(long businessId) {
        Credentials credentials = credentials(businessId);
        return !credentials.token().isBlank() && !credentials.phoneNumberId().isBlank();
    }

    public String normalizePhone(String phone) {
        if (phone == null) return "";
        String value = phone.trim();
        if (value.isEmpty()) return "";

        String digits = value.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return "";
        if (value.startsWith("+") || value.startsWith("00")) {
            if (value.startsWith("00")) digits = digits.substring(Math.min(2, digits.length()));
            return "+" + digits;
        }
        if (digits.length() == 10) {
            String country = defaultCountryCode.replaceAll("[^0-9]", "");
            return country.isEmpty() ? "+" + digits : "+" + country + digits;
        }
        return "+" + digits;
    }

    public int milestone(long overdueDays) {
        if (overdueDays >= 7) return 7;
        if (overdueDays >= 3) return 3;
        if (overdueDays >= 1) return 1;
        return 0;
    }

    public void sendReminder(long businessId, long subscriptionId, String phone, String name,
                             long overdueDays, String channel) throws Exception {
        Credentials credentials = credentials(businessId);
        if (credentials.token().isBlank() || credentials.phoneNumberId().isBlank()) {
            throw new IllegalStateException("WhatsApp is not configured.");
        }

        String normalizedPhone = normalizePhone(phone);
        if (normalizedPhone.isBlank()) throw new IllegalArgumentException("Subscriber phone number is missing.");

        String json = """
                {
                  "messaging_product": "whatsapp",
                  "to": "%s",
                  "type": "template",
                  "template": {
                    "name": "%s",
                    "language": {"code": "%s"},
                    "components": [{
                      "type": "body",
                      "parameters": [{"type": "text", "text": "%s"}]
                    }]
                  }
                }
                """.formatted(normalizedPhone.substring(1), escape(credentials.template()),
                escape(language), escape(name));

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://graph.facebook.com/v21.0/" + credentials.phoneNumberId() + "/messages"))
                .header("Authorization", "Bearer " + credentials.token())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("WhatsApp API returned HTTP " + response.statusCode() + ": " + response.body());
        }

        int retryCount = db.queryForObject(
                "SELECT COALESCE(retry_count,0) FROM subscriptions WHERE id=? AND business_id=?",
                Integer.class, subscriptionId, businessId);
        int nextRetry = retryCount + 1;
        db.update("UPDATE subscriptions SET retry_count=?, last_reminder_day=? WHERE id=? AND business_id=?",
                nextRetry, milestone(overdueDays), subscriptionId, businessId);
        logAttempt(businessId, subscriptionId, "SENT", channel);
    }

    public void logAttempt(long businessId, long subscriptionId, String result, String channel) {
        Integer retryCount = db.queryForObject(
                "SELECT COALESCE(retry_count,0) FROM subscriptions WHERE id=? AND business_id=?",
                Integer.class, subscriptionId, businessId);
        db.update("INSERT INTO payment_attempts(business_id,subscription_id,attempt_number,result,reminder_channel,attempted_at) "
                        + "VALUES(?,?,?,?,?,?)",
                businessId, subscriptionId, retryCount == null ? 0 : retryCount,
                result, channel, LocalDateTime.now());
    }

    private Credentials credentials(long businessId) {
        List<Credentials> rows = db.query(
                "SELECT whatsapp_token,whatsapp_phone_number_id,whatsapp_template FROM businesses WHERE id=?",
                (rs, rowNum) -> new Credentials(
                        blankToNull(rs.getString("whatsapp_token")) == null ? globalToken : rs.getString("whatsapp_token"),
                        blankToNull(rs.getString("whatsapp_phone_number_id")) == null
                                ? globalPhoneNumberId : rs.getString("whatsapp_phone_number_id"),
                        blankToNull(rs.getString("whatsapp_template")) == null
                                ? globalTemplate : rs.getString("whatsapp_template")),
                businessId);
        return rows.isEmpty()
                ? new Credentials(globalToken, globalPhoneNumberId, globalTemplate)
                : rows.get(0);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String escape(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }

    private record Credentials(String token, String phoneNumberId, String template) {}
}
