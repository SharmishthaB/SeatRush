-- Turns a hold into a sale, but only if this order still holds the seat.
-- KEYS[1] hold:{eventId}:{seatId}  KEYS[2] user:{eventId}:{userId}   ARGV: orderRef, seatId
if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
redis.call('PERSIST', KEYS[1]) -- a sold seat never becomes free again
redis.call('ZADD', KEYS[2], '+inf', ARGV[2]) -- counts towards the user's limit forever
redis.call('PERSIST', KEYS[2])
return 1
