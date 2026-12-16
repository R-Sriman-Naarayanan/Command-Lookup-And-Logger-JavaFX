local alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

local function base64(s)
    local out = {}
    local i = 1
    while i <= #s do
        local a = string.byte(s, i)
        local b = i + 1 <= #s and string.byte(s, i + 1) or nil
        local c = i + 2 <= #s and string.byte(s, i + 2) or nil
        local n = a * 65536 + (b or 0) * 256 + (c or 0)
        table.insert(out, string.sub(alphabet, math.floor(n / 262144) + 1, math.floor(n / 262144) + 1))
        table.insert(out, string.sub(alphabet, math.floor((n % 262144) / 4096) + 1, math.floor((n % 262144) / 4096) + 1))
        table.insert(out, b and string.sub(alphabet, math.floor((n % 4096) / 64) + 1, math.floor((n % 4096) / 64) + 1) or "=")
        table.insert(out, c and string.sub(alphabet, n % 64 + 1, n % 64 + 1) or "=")
        i = i + 3
    end
    return table.concat(out)
end

local function append(line)
    if type(line) ~= "string" or line:match("^%s*$") then return end
    local userprofile = os.getenv("USERPROFILE") or ""
    local dir = os.getenv("CMDLOGGER_DIR")
    if not dir or dir == "" then dir = userprofile .. "\\.local\\share\\cmdlogger" end
    local log = os.getenv("CMDLOGGER_LOG_FILE")
    if not log or log == "" then log = dir .. "\\commands.log" end
    os.mkdir(dir)
    local timestamp = os.date("%Y-%m-%dT%H:%M:%S")
    local entry = timestamp .. "\t" .. tostring(os.geterrorlevel()) .. "\t" .. base64(os.getcwd()) .. "\t" .. base64(line) .. "\n"
    local file = io.open(log, "ab")
    if file then
        file:write(entry)
        file:close()
    end
end

clink.onhistory(append)
