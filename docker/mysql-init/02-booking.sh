#!/bin/bash
# Creates booking-service's own database, like 01-inventory.sh. MySQL runs this only when its data volume is empty.
# On an existing volume, run it once by hand:
#   docker compose exec mysql bash /docker-entrypoint-initdb.d/02-booking.sh
mysql -uroot -p"$MYSQL_ROOT_PASSWORD" <<SQL
CREATE DATABASE IF NOT EXISTS seatrush_booking;
GRANT ALL ON seatrush_booking.* TO '$MYSQL_USER'@'%';
SQL
