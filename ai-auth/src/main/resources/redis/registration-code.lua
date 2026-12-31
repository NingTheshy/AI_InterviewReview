-- 每个分支一次完成校验与变更；应用只负责组织输入，不使用 get-then-set 控制并发。
local op = ARGV[1]
if op == 'reserve' then
    for i = 1, 2 do
        if redis.call('EXISTS', KEYS[i]) == 1 then return math.max(1, redis.call('TTL', KEYS[i])) end
    end
    for i = 3, 5 do
        if tonumber(redis.call('GET', KEYS[i]) or '0') >= tonumber(ARGV[i + 2]) then
            return math.max(1, redis.call('TTL', KEYS[i]))
        end
    end
    -- 所有检查通过才增加全部配额；失败发信仍保留配额和冷却。
    for i = 3, 5 do
        local count = redis.call('INCR', KEYS[i])
        if count == 1 then
            local ttl = ARGV[8]
            if i == 4 then ttl = ARGV[9] end
            redis.call('EXPIRE', KEYS[i], ttl)
        end
    end
    redis.call('SET', KEYS[1], ARGV[2], 'EX', ARGV[3])
    redis.call('SET', KEYS[2], ARGV[2], 'EX', ARGV[4])
    return 0
elseif op == 'activate' then
    if redis.call('GET', KEYS[2]) ~= ARGV[2] then return 0 end
    -- 不覆盖正在用于注册的版本；调用方返回未确认，不能把并发冲突当成发送成功。
    if redis.call('HEXISTS', KEYS[1], 'busy') == 1 then return 0 end
    redis.call('DEL', KEYS[1])
    redis.call('HSET', KEYS[1], 'version', ARGV[2], 'digest', ARGV[3], 'errors', 0)
    redis.call('EXPIRE', KEYS[1], ARGV[4])
    redis.call('SET', KEYS[3], '1', 'EX', 600)
    redis.call('DEL', KEYS[2])
    return 1
elseif op == 'release-send' then
    if redis.call('GET', KEYS[1]) == ARGV[2] then return redis.call('DEL', KEYS[1]) end
    return 0
elseif op == 'begin' then
    if redis.call('HGET', KEYS[1], 'version') ~= ARGV[2] then return -1 end
    if redis.call('HEXISTS', KEYS[1], 'busy') == 1 then return -2 end
    if redis.call('HGET', KEYS[1], 'digest') ~= ARGV[3] then
        local errors = redis.call('HINCRBY', KEYS[1], 'errors', 1)
        if errors >= tonumber(ARGV[5]) then redis.call('DEL', KEYS[1]); return -3 end
        return -1
    end
    -- 占用继承原码 TTL，不自动释放为可用状态；进程崩溃后须重新取码，防止重复消费。
    redis.call('HSET', KEYS[1], 'busy', ARGV[4])
    return 1
elseif op == 'finish' then
    if redis.call('HGET', KEYS[1], 'version') ~= ARGV[2]
        or redis.call('HGET', KEYS[1], 'busy') ~= ARGV[3] then return 0 end
    if ARGV[4] == 'preserve' then return redis.call('HDEL', KEYS[1], 'busy') end
    return redis.call('DEL', KEYS[1])
end
return 0
