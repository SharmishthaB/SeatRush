-- Atomic seat claim (decisions 013, 016). Redis runs the whole script with no other
-- command in between, so "check free" and "set hold" can't race.
-- KEYS[1] seats:{eventId}  KEYS[2] hold:{eventId}:{seatId}  KEYS[3] user:{eventId}:{userId}
-- ARGV: seatId, orderRef, nowMillis, ttlSeconds, userLimit
local seatId, orderRef = ARGV[1], ARGV[2]
local now, ttl, limit = tonumber(ARGV[3]), tonumber(ARGV[4]), tonumber(ARGV[5])

if redis.call('SISMEMBER', KEYS[1], seatId) == 0 then return 'NOT_FOUND' end

local holder = redis.call('GET', KEYS[2])
if holder == orderRef then return 'ALREADY_YOURS' end
if holder then return 'TAKEN' end

-- Lazy expiry: drop this user's holds whose expiry time has passed, then count the rest.
redis.call('ZREMRANGEBYSCORE', KEYS[3], '-inf', now)
if redis.call('ZCARD', KEYS[3]) >= limit then return 'LIMIT_EXCEEDED' end

redis.call('SET', KEYS[2], orderRef, 'EX', ttl)
redis.call('ZADD', KEYS[3], now + ttl * 1000, seatId)
-- Sold seats have an infinite score and must keep counting, so a list that contains one never expires.
if redis.call('ZCOUNT', KEYS[3], '+inf', '+inf') == 0 then
    redis.call('PEXPIRE', KEYS[3], ttl * 1000)
end
return 'HELD'
