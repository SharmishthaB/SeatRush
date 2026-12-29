-- The order that bought this seat; NULL = not sold. Only one order can ever change it from NULL (decision 020).
ALTER TABLE seat ADD COLUMN sold_order_ref VARCHAR(36) NULL;
