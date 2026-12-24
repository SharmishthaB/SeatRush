#!/bin/bash
# Creates inventory-service's own database (database-per-service).
# The MySQL image runs this once, only when its data volume is empty.
# A .sh file, not .sql, because .sql init files can't read environment variables.
mysql -uroot -p"$MYSQL_ROOT_PASSWORD" <<SQL
CREATE DATABASE seatrush_inventory;
GRANT ALL ON seatrush_inventory.* TO '$MYSQL_USER'@'%';
SQL
