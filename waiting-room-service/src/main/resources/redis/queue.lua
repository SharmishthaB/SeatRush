-- Moves the queue forward, then finds the buyer's place in it. One script, so two requests can't clash (decision 026).
-- KEYS[1] queue:{event}   KEYS[2] ticket:{event}:user
-- ARGV: turns per second, join (1) or only look (0), then in ms: how long a ticket lasts after its turn, queue lifetime
-- Returns {position, ticket expiry in epoch ms}. Position 0 = admitted, -1 = no ticket.
local rate = tonumber(ARGV[1])
local time = redis.call('TIME') -- Redis's clock, so every instance agrees
local now = time[1] * 1000 + math.floor(time[2] / 1000)
local q = redis.call('HMGET', KEYS[1], 'issued', 'serving', 'updatedAt')
local issued, serving = tonumber(q[1]) or 0, tonumber(q[2]) or 0
local updatedAt = tonumber(q[3]) or now

local turns = math.max(0, math.floor((now - updatedAt) * rate / 1000))
if serving + turns >= issued then
    serving, updatedAt = issued, now -- nobody waiting: unused turns are not saved up
else
    serving, updatedAt = serving + turns, updatedAt + turns * 1000 / rate -- keep the unfinished part of a turn
end

local ticket = tonumber(redis.call('GET', KEYS[2]) or '')
if not ticket and ARGV[2] == '1' then
    issued = issued + 1
    ticket = issued
    redis.call('SET', KEYS[2], ticket)
end
redis.call('HSET', KEYS[1], 'issued', issued, 'serving', serving, 'updatedAt', string.format('%.3f', updatedAt))
redis.call('PEXPIRE', KEYS[1], ARGV[4])
if not ticket then return {-1, 0} end

if ticket > serving then
    -- Counted from the turn, not from the last poll, so nobody can save up turns by staying away (bug 026).
    -- Set again on every poll, in case the rate was changed meanwhile.
    local turnAt = updatedAt + (ticket - serving) * 1000 / rate
    redis.call('PEXPIREAT', KEYS[2], string.format('%d', math.ceil(turnAt) + ARGV[3]))
end
return {math.max(0, ticket - serving), redis.call('PEXPIRETIME', KEYS[2])}
