-- Counts one request. A script, so a crash can't leave a counter without an expiry, which would block its owner forever.
-- KEYS[1] rate:{name}:{who}   ARGV: window in milliseconds
local count = redis.call('INCR', KEYS[1])
if count == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end -- only the first request starts the window
return count
