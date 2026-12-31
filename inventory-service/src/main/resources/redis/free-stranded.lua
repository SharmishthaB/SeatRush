-- Frees a hold that was never saved in MySQL, but only if it still belongs to this order and isn't sold.
-- The buyer's own list (user:...) still counts the seat until its expiry time, because the hold doesn't say who the buyer is.
-- KEYS[1] hold:{eventId}:{seatId}   ARGV: orderRef
if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
if redis.call('TTL', KEYS[1]) == -1 then return 0 end -- no expiry = sold
return redis.call('DEL', KEYS[1])
