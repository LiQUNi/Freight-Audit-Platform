-- Atomic shared model quota core.
-- KEYS[1] = single hash with hash tag: freight:{modelquota}
-- ARGV[1] expected UTC day number, ARGV[2] day epoch, ARGV[3] initialize (1|0),
-- ARGV[4] session digest, ARGV[5] ip digest, ARGV[6] global limit, ARGV[7] session limit,
-- ARGV[8] ip limit, ARGV[9] cooldown ms, ARGV[10] ttl cleanup buffer seconds.
local function quota_acquire(nowSec, nowMicro, KEYS, ARGV)
  local key = KEYS[1]
  local nowMs = nowSec * 1000 + math.floor(nowMicro / 1000)
  local dayNo = math.floor(nowSec / 86400)
  local expectedDay = tonumber(ARGV[1])
  if expectedDay == nil or dayNo ~= expectedDay then
    return 'RETRY_DAY'
  end
  local epoch = ARGV[2]
  local initialize = ARGV[3] == '1'
  local sessionField = 's:' .. ARGV[4]
  local ipField = 'ip:' .. ARGV[5]
  local lastField = 'last:' .. ARGV[4]
  local globalLimit = tonumber(ARGV[6])
  local sessionLimit = tonumber(ARGV[7])
  local ipLimit = tonumber(ARGV[8])
  local cooldownMs = tonumber(ARGV[9])
  local ttlBuffer = tonumber(ARGV[10])

  local currentDay = redis.call('HGET', key, 'day')
  local currentEpoch = redis.call('HGET', key, 'epoch')
  if currentDay and tonumber(currentDay) == dayNo then
    if currentEpoch ~= epoch then
      return 'DATA_LOST'
    end
  elseif currentDay == false or currentDay == nil then
    if not initialize then
      return 'DATA_LOST'
    end
    redis.call('DEL', key)
    redis.call('HSET', key, 'day', dayNo, 'epoch', epoch, 'total', 0)
  else
    -- Existing hash belongs to a previous UTC day. Only the caller that created today's control marker may rotate it.
    if not initialize then
      return 'DATA_LOST'
    end
    redis.call('DEL', key)
    redis.call('HSET', key, 'day', dayNo, 'epoch', epoch, 'total', 0)
  end

  local total = tonumber(redis.call('HGET', key, 'total') or '0')
  local sessionCount = tonumber(redis.call('HGET', key, sessionField) or '0')
  local ipCount = tonumber(redis.call('HGET', key, ipField) or '0')
  local last = redis.call('HGET', key, lastField)

  if total >= globalLimit then
    return 'GLOBAL_LIMIT'
  end
  if sessionCount >= sessionLimit then
    return 'SESSION_LIMIT'
  end
  if ipCount >= ipLimit then
    return 'IP_LIMIT'
  end
  if last and (nowMs - tonumber(last)) < cooldownMs then
    return 'COOLDOWN'
  end

  redis.call('HINCRBY', key, 'total', 1)
  redis.call('HINCRBY', key, sessionField, 1)
  redis.call('HINCRBY', key, ipField, 1)
  redis.call('HSET', key, lastField, nowMs)
  local ttl = (86400 - (nowSec % 86400)) + ttlBuffer
  redis.call('EXPIRE', key, ttl)
  return 'ALLOWED'
end
