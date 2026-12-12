package com.billoryx;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class WhatsAppReminderScheduler {

    private static final Logger log = LoggerFactory.getLogger(WhatsAppReminderScheduler.class);

    private final JdbcTemplate db;
    private final DunningService dunning;

    public WhatsAppReminderScheduler(JdbcTemplate db, DunningService dunning) {
        this.db = db;
        this.dunning = dunning;
    }

    @Scheduled(cron = "${billoryx.whatsapp.cron:0 0 9 * * *}", zone = "${billoryx.whatsapp.zone:Asia/Kolkata}")
    public void sendDueReminders() {
        List<Map<String, Object>> list = db.queryForList(
                "SELECT s.id, s.business_id, COALESCE(s.last_reminder_day,0) AS last_day, "
              + "DATEDIFF('DAY', s.past_due_since, CURRENT_DATE) AS overdue_day, c.name, c.phone "
              + "FROM subscriptions s JOIN customers c ON c.id=s.customer_id AND c.business_id=s.business_id "
              + "WHERE s.status='PAST_DUE' AND s.past_due_since IS NOT NULL "
              + "AND c.whatsapp_consent=TRUE AND c.phone IS NOT NULL");

        for (Map<String, Object> r : list) {
            long businessId = ((Number) r.get("BUSINESS_ID")).longValue();
            long subId = ((Number) r.get("ID")).longValue();
            long overdue = ((Number) r.get("OVERDUE_DAY")).longValue();
            int last = ((Number) r.get("LAST_DAY")).intValue();

            int milestone = dunning.milestone(overdue);
            // nothing new to send yet, or already sent for this day, or this business has no WhatsApp set up
            if (milestone == 0 || milestone <= last || !dunning.isConfigured(businessId)) continue;

            try {
                dunning.sendReminder(businessId, subId, String.valueOf(r.get("PHONE")),
                        String.valueOf(r.get("NAME")), overdue, "WHATSAPP_AUTO_DAY_" + milestone);
            } catch (Exception ex) {
                log.error("WhatsApp reminder failed for subscription {}: {}", subId, ex.getMessage());
            }
        }
    }
}
