-- MySQL compares text ignoring case by default, so "Alice" and "alice" counted as one user (bug 014).
-- A binary collation compares exactly, like Java and Redis do.
ALTER TABLE seat CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
ALTER TABLE purchase CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
ALTER TABLE user_event_quota CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
