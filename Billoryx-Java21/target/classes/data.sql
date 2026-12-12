-- Demo logins:  admin@netflix.com / netflix123   |   admin@spotify.com / spotify123
INSERT INTO businesses(id,name,api_key) VALUES (1,'Netflix','netflix-demo-key-change-me');
INSERT INTO businesses(id,name,api_key) VALUES (2,'Spotify','spotify-demo-key-change-me');

INSERT INTO business_users(business_id,email,display_name,password_hash) VALUES
 (1,'admin@netflix.com','Netflix Admin','91535699e34a48507c40a0a037a37a9a4c44226096658e22e779cf8cdac93e95'),
 (2,'admin@spotify.com','Spotify Admin','5a8600c45f5e7096cf770e5a8b45aa6e0c3f262771fae2bfaec1a41ca276cb4c');

INSERT INTO customers(id,business_id,name,email,phone,external_customer_id,whatsapp_consent) VALUES
 (1,1,'Asha Rao','asha@example.com','9876543210','nf-1001',TRUE),
 (2,1,'Ravi Kumar','ravi@example.com','9123456780','nf-1002',TRUE),
 (3,1,'Meera Shah','meera@example.com','9988776655','nf-1003',FALSE),
 (4,2,'Karan Singh','karan@example.com','9000011111','sp-2001',TRUE);

INSERT INTO subscriptions(id,business_id,customer_id,plan_name,monthly_amount,billing_cycle,status,external_subscription_id,past_due_since,created_at) VALUES
 (1,1,1,'Premium',649.00,'MONTHLY','ACTIVE','nf-sub-1001',NULL,DATEADD('MONTH',-3,CURRENT_DATE)),
 (2,1,2,'Standard',499.00,'MONTHLY','PAST_DUE','nf-sub-1002',DATEADD('DAY',-3,CURRENT_DATE),DATEADD('MONTH',-2,CURRENT_DATE)),
 (3,1,3,'Premium Yearly',6490.00,'YEARLY','ACTIVE','nf-sub-1003',NULL,DATEADD('MONTH',-1,CURRENT_DATE)),
 (4,2,4,'Duo',149.00,'MONTHLY','ACTIVE','sp-sub-2001',NULL,CURRENT_DATE);

ALTER TABLE businesses ALTER COLUMN id RESTART WITH 100;
ALTER TABLE customers ALTER COLUMN id RESTART WITH 100;
ALTER TABLE subscriptions ALTER COLUMN id RESTART WITH 100;
