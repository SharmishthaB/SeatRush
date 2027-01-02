-- Puts a sale or a live hold from MySQL back into Redis, together with the buyer's seat count (decision 032).
-- KEYS[1] hold:{eventId}:{seatId}  KEYS[2] user:{eventId}:{userId}   ARGV: orderRef, seatId, end of the hold in ms or 'sold'
local holder = redis.call('GET', KEYS[1])
if ARGV[3] == 'sold' then
    if holder == ARGV[1] and redis.call('TTL', KEYS[1]) == -1 then return 'OK' end
    redis.call('SET', KEYS[1], ARGV[1]) -- MySQL decides who bought it, so this may replace another order
    redis.call('ZADD', KEYS[2], '+inf', ARGV[2])
    redis.call('PERSIST', KEYS[2])
    return 'RESTORED'
end
if holder == ARGV[1] then return 'OK' end
if holder then return 'CONFLICT' end -- never take a seat from a newer buyer
redis.call('SET', KEYS[1], ARGV[1], 'PXAT', ARGV[3])
redis.call('ZADD', KEYS[2], ARGV[3], ARGV[2])
local latest = redis.call('ZREVRANGE', KEYS[2], 0, 0, 'WITHSCORES')[2]
if latest ~= 'inf' then redis.call('PEXPIREAT', KEYS[2], latest) end -- a list with a sold seat never expires
return 'RESTORED'
