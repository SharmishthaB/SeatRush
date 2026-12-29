-- Compensation: free a hold, but only if it still belongs to this order (never someone else's).
-- KEYS[1] hold:{eventId}:{seatId}  KEYS[2] user:{eventId}:{userId}   ARGV: orderRef, seatId
if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
if redis.call('TTL', KEYS[1]) == -1 then return 0 end -- no expiry = sold, which can't be undone
redis.call('DEL', KEYS[1])
redis.call('ZREM', KEYS[2], ARGV[2])
return 1
