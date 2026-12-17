' Roku Terminal - connection task
' Copyright (C) 2026 Roku Terminal contributors
' SPDX-License-Identifier: GPL-3.0-or-later
'
' Transports (docs/NETWORK_PROTOCOL.md):
'   "wss"        secure WebSocket (roWebSocket), when this Roku OS provides it
'   "https-poll" HTTPS long-polling (roUrlTransfer), encrypted fallback for every Roku OS
'   "tcp"        plain TCP lines (roStreamSocket) - unencrypted, only if the user chose it
' TLS trust: the server's private CA certificate is pinned (written to tmp: and used as
' the only trusted CA). First contact on a local network is trust-on-first-use; for
' remote first contact the certificate is verified with the pairing password (HMAC).

sub init()
    m.top.functionName = "taskMain"
end sub

sub taskMain()
    m.port = CreateObject("roMessagePort")
    m.top.observeField("cmd", m.port)
    m.mode = ""
    m.closed = true
    m.out = []
    m.inBatch = []
    m.clock = CreateObject("roTimespan")
    m.lastRecv = 0
    m.lastSend = 0
    m.ack = 0
    m.pollBusy = false
    m.sendBusy = false
    m.sendQueue = []
    m.rx = ""
    m.intentional = false
    while true
        msg = wait(100, m.port)
        if msg <> invalid then handleEvent(msg)
        ' drain any other queued events before publishing a batch
        while true
            msg = m.port.GetMessage()
            if msg = invalid then exit while
            handleEvent(msg)
        end while
        flushIncoming()
        if not m.closed then housekeeping()
    end while
end sub

sub publishStatus(state as string, text as string, extra = invalid as dynamic)
    st = { state: state, msg: text, transport: m.mode }
    if extra <> invalid then
        for each k in extra
            st[k] = extra[k]
        end for
    end if
    m.top.status = st
end sub

sub flushIncoming()
    if m.inBatch.Count() > 0 then
        m.top.incoming = { list: m.inBatch }
        m.inBatch = []
    end if
end sub

' ---------------------------------------------------------------- events

sub handleEvent(msg as object)
    t = type(msg)
    if t = "roSGNodeEvent" then
        if msg.getField() = "cmd" then handleCmd(msg.getData())
    else if t = "roSocketEvent" then
        if m.mode = "tcp" and m.sock <> invalid and msg.getSocketID() = m.sock.GetID() then tcpReadable()
    else if t = "roUrlEvent" then
        pollEvent(msg)
    else if t = "roWebSocketEvent" then
        wsEvent(msg)
    end if
end sub

sub handleCmd(c as object)
    if c = invalid then return
    op = c.op
    if op = "connect" then
        connect(c)
    else if op = "send" then
        for each mm in c.msgs
            sendMsg(mm)
        end for
    else if op = "password" then
        m.password = c.value
        sendAuthPair()
    else if op = "disconnect" then
        m.intentional = true
        if not m.closed then
            publishStatus("closing", "Closing terminals on the computer...")
            sendMsg({ t: "bye" })
            m.byeAt = m.clock.TotalMilliseconds()
        else
            publishStatus("closed", "Disconnected")
        end if
    else if op = "abort" then
        m.intentional = true
        teardown()
        publishStatus("closed", "Disconnected")
    end if
end sub

' ---------------------------------------------------------------- connect

sub connect(c as object)
    teardown()
    m.cfg = c
    m.password = c.password
    m.token = c.token
    m.intentional = false
    m.byeAt = invalid
    m.ready = false
    m.ack = 0
    m.rx = ""
    m.sendQueue = []
    m.mode = ""
    m.lastError = ""
    m.refused = invalid
    host = c.host
    if c.transport = "plain" then
        publishStatus("connecting", "Connecting to " + host + " (unencrypted)...")
        if not openTcp(host, c.tcpPort) then
            publishStatus("failed", "Could not connect to " + host + ":" + intStr(c.tcpPort) + ". Check that the Roku Terminal server is running and the address and port are correct.")
            return
        end if
    else
        publishStatus("connecting", "Connecting to " + host + " (encrypted)...")
        pem = c.pinPem
        if pem = invalid or pem = "" then
            publishStatus("verifying", "Fetching the computer's certificate...")
            r = fetchCa(host, c.tlsPort)
            if r.error <> invalid then
                publishStatus("failed", r.error)
                return
            end if
            pem = r.pem
            m.newPin = { pem: r.pem, fp: r.fp }
        else
            m.newPin = invalid
        end if
        m.pemPath = "tmp:/rt_ca.pem"
        WriteAsciiFile(m.pemPath, pem)
        opened = false
        if c.transport <> "poll" then opened = openWss(host, c.tlsPort)
        if not opened then opened = openPoll(host, c.tlsPort)
        if not opened then
            publishStatus("failed", "Could not open an encrypted connection to " + host + ":" + intStr(c.tlsPort) + ". " + m.lastError)
            return
        end if
    end if
    m.closed = false
    m.lastRecv = m.clock.TotalMilliseconds()
    publishStatus("open", "Connected, identifying...")
    di = CreateObject("roDeviceInfo")
    name = di.GetFriendlyName()
    if name = invalid or name = "" then name = di.GetModelDisplayName()
    sendMsg({ t: "hello", proto: [1, 0], app: c.appVersion, device: { id: c.deviceId, name: name, model: di.GetModel() + " / Roku OS " + osVersionString(di) } })
end sub

function osVersionString(di as object) as string
    v = di.GetOSVersion()
    if isAA(v) then return v.major + "." + v.minor
    return ""
end function

' Fetches the CA certificate over TLS without verification (first contact) and checks it.
function fetchCa(host as string, port as integer) as object
    nonce = randomHex(24)
    x = CreateObject("roUrlTransfer")
    p = CreateObject("roMessagePort")
    x.SetMessagePort(p)
    x.SetCertificatesFile("common:/certs/ca-bundle.crt")
    x.InitClientCertificates()
    x.EnablePeerVerification(false)
    x.EnableHostVerification(false)
    x.RetainBodyOnError(true)
    x.SetUrl("https://" + hostForUrl(host) + ":" + intStr(port) + "/v1/ca?nonce=" + nonce)
    if not x.AsyncGetToString() then return { error: "Could not start the certificate request." }
    ev = wait(8000, p)
    if ev = invalid then
        x.AsyncCancel()
        return { error: "No answer from " + host + ":" + intStr(port) + " (timed out). Is the server running, and is the encrypted port reachable through firewalls?" }
    end if
    if ev.GetResponseCode() <> 200 then return { error: "The computer did not answer the certificate request (" + ev.GetFailureReason() + ", code " + intStr(ev.GetResponseCode()) + ")." }
    j = ParseJson(ev.GetString())
    if j = invalid or j.pem = invalid then return { error: "The computer sent an invalid certificate answer." }
    fp = pemFingerprint(j.pem)
    if fp = "" or fp <> LCase(j.fp) then return { error: "The certificate fingerprint does not match. Connection refused for safety." }
    if m.cfg.expectFp <> invalid and m.cfg.expectFp <> "" and LCase(m.cfg.expectFp) <> fp then
        return { error: "This computer's certificate changed since discovery. Connection refused for safety." }
    end if
    if m.password <> invalid and m.password <> "" then
        if j.mac = invalid then return { error: "The computer does not allow remote pairing (no certificate proof)." }
        expect = hmacHex(normPw(m.password), "ca|" + nonce + "|" + fp)
        if expect <> LCase(j.mac) then return { error: "The pairing password is wrong, or someone is intercepting the connection. Check the password shown on the computer." }
    else if m.cfg.remote = true then
        return { error: "A pairing password is required for the first encrypted connection to a remote computer." }
    end if
    return { pem: j.pem, fp: fp }
end function

function hostForUrl(h as string) as string
    if Instr(1, h, ":") > 0 then return "[" + h + "]"
    return h
end function

' ---------------------------------------------------------------- secure WebSocket

function openWss(host as string, port as integer) as boolean
    ws = CreateObject("roWebSocket")
    if ws = invalid then
        m.lastError = "This Roku OS has no WebSocket support."
        return false
    end if
    ws.SetMessagePort(m.port)
    ws.SetCertificatesFile(m.pemPath)
    ws.InitClientCertificates()
    ws.EnablePeerVerification(true)
    ws.EnableHostVerification(false) ' trust is the pinned private CA, not the host name
    ws.SetUrl("wss://" + hostForUrl(host) + ":" + intStr(port) + "/v1/ws")
    m.ws = ws
    m.wsOpen = false
    ws.Open(0)
    deadline = m.clock.TotalMilliseconds() + 7000
    while m.clock.TotalMilliseconds() < deadline
        ev = wait(200, m.port)
        if ev <> invalid then
            if type(ev) = "roWebSocketEvent" then
                et = ev.GetType()
                if et = 1 then
                    m.wsOpen = true
                    m.mode = "wss"
                    return true
                else if et = 2 then
                    exit while
                end if
            else
                handleEvent(ev)
            end if
        end if
    end while
    m.lastError = "Secure WebSocket failed; "
    m.ws.Close()
    m.ws = invalid
    return false
end function

sub wsEvent(ev as object)
    if m.ws = invalid or m.mode <> "wss" then return
    et = ev.GetType()
    if et = 5 then
        info = ev.GetInfo()
        if info <> invalid and info.Text <> invalid then received(info.Text)
    else if et = 2 then
        connectionLost("The computer closed the connection.")
    end if
end sub

' ---------------------------------------------------------------- HTTPS long-poll

function newXfer() as object
    x = CreateObject("roUrlTransfer")
    x.SetMessagePort(m.port)
    x.SetCertificatesFile(m.pemPath)
    x.InitClientCertificates()
    x.EnablePeerVerification(true)
    x.EnableHostVerification(false)
    x.RetainBodyOnError(true)
    x.AddHeader("Content-Type", "application/json")
    return x
end function

function openPoll(host as string, port as integer) as boolean
    m.base = "https://" + hostForUrl(host) + ":" + intStr(port)
    x = newXfer()
    p = CreateObject("roMessagePort")
    x.SetMessagePort(p)
    x.SetUrl(m.base + "/v1/open")
    if not x.AsyncPostFromString("{}") then
        m.lastError = m.lastError + "HTTPS request could not start."
        return false
    end if
    ev = wait(8000, p)
    if ev = invalid then
        x.AsyncCancel()
        m.lastError = m.lastError + "HTTPS timed out."
        return false
    end if
    if ev.GetResponseCode() <> 200 then
        m.lastError = m.lastError + "HTTPS failed: " + ev.GetFailureReason() + " (certificate not trusted? Use 'Forget certificate' if the computer was reinstalled)."
        return false
    end if
    j = ParseJson(ev.GetString())
    if j = invalid or j.cid = invalid then
        m.lastError = m.lastError + "Unexpected HTTPS answer."
        return false
    end if
    m.cid = j.cid
    m.mode = "https-poll"
    m.pollX = newXfer()
    m.sendX = newXfer()
    startPoll()
    return true
end function

sub startPoll()
    if m.closed and m.mode <> "https-poll" then return
    m.pollX.SetUrl(m.base + "/v1/poll?cid=" + m.cid + "&ack=" + intStr(m.ack))
    m.pollStarted = m.clock.TotalMilliseconds()
    m.pollBusy = m.pollX.AsyncGetToString()
end sub

sub pollEvent(ev as object)
    if m.mode <> "https-poll" or m.pollX = invalid then return
    id = ev.GetSourceIdentity()
    if id = m.pollX.GetIdentity() then
        m.pollBusy = false
        code = ev.GetResponseCode()
        if code = 200 then
            j = ParseJson(ev.GetString())
            if j <> invalid then
                m.lastRecv = m.clock.TotalMilliseconds()
                if j.seq <> invalid then m.ack = j.seq
                for each mm in j.m
                    deliver(mm)
                end for
                if j.closed = true then
                    connectionLost("The computer closed the connection.")
                    return
                end if
            end if
            if not m.closed then startPoll()
        else if code = 410 then
            connectionLost("The computer ended the session.")
        else
            connectionLost("Network error while receiving (" + ev.GetFailureReason() + ").")
        end if
    else if m.sendX <> invalid and id = m.sendX.GetIdentity() then
        m.sendBusy = false
        if ev.GetResponseCode() <> 200 then
            connectionLost("Network error while sending (" + ev.GetFailureReason() + ").")
            return
        end if
        flushPollSend()
    end if
end sub

sub flushPollSend()
    if m.sendBusy or m.sendQueue.Count() = 0 or m.closed then return
    body = FormatJson(m.sendQueue)
    m.sendQueue = []
    m.sendX.SetUrl(m.base + "/v1/send?cid=" + m.cid)
    m.sendBusy = m.sendX.AsyncPostFromString(body)
end sub

' ---------------------------------------------------------------- plain TCP

function openTcp(host as string, port as integer) as boolean
    addr = CreateObject("roSocketAddress")
    addr.SetAddress(host + ":" + intStr(port))
    s = CreateObject("roStreamSocket")
    s.SetSendToAddress(addr)
    s.SetMessagePort(m.port)
    s.NotifyReadable(true)
    s.Connect()
    deadline = m.clock.TotalMilliseconds() + 6000
    while not s.IsConnected()
        if m.clock.TotalMilliseconds() > deadline then
            s.Close()
            return false
        end if
        sleep(50)
    end while
    m.sock = s
    m.mode = "tcp"
    return true
end function

sub tcpReadable()
    if not m.sock.IsReadable() then
        if m.sock.IsException() then connectionLost("Network error.")
        return
    end if
    n = m.sock.GetCountRcvBuf()
    if n <= 0 then n = 65536
    ' The server sends pure ASCII JSON (non-ASCII is \u-escaped), so string reads are safe.
    data = m.sock.ReceiveStr(n)
    if data = "" then
        ' readable with nothing to read = the computer closed the connection
        connectionLost("The computer closed the connection.")
        return
    end if
    m.rx = m.rx + data
    while true
        nl = Instr(1, m.rx, Chr(10))
        if nl = 0 then exit while
        line = Left(m.rx, nl - 1)
        m.rx = Mid(m.rx, nl + 1)
        if Len(line) > 0 then received(line)
    end while
end sub

' ---------------------------------------------------------------- messages

sub received(text as string)
    m.lastRecv = m.clock.TotalMilliseconds()
    j = ParseJson(text)
    if j <> invalid then deliver(j)
end sub

sub deliver(j as object)
    t = j.t
    if t = "welcome" then
        m.nonce = j.nonce
        m.welcome = j
        if j.auth = "token" and m.token <> invalid and m.token <> "" then
            sendMsg({ t: "auth", method: "token", proof: hmacHex(m.token, "auth|" + m.nonce + "|" + m.cfg.deviceId) })
        else if j.auth = "pair" or j.auth = "token" then
            if m.password <> invalid and m.password <> "" then
                sendAuthPair()
            else
                publishStatus("needPassword", "This computer requires the pairing password shown on its screen (roku-terminal-server password).")
            end if
        end if
    else if t = "autherr" then
        m.nonce = j.nonce
        m.password = invalid
        if j.retry = true then
            publishStatus("needPassword", j.msg, { error: true })
        else
            publishStatus("failed", j.msg)
        end if
    else if t = "ready" then
        m.ready = true
        extra = { transport: m.mode, welcome: m.welcome, readyMsg: j }
        if m.newPin <> invalid then extra.pin = m.newPin
        if j.token <> invalid then extra.token = j.token
        publishStatus("ready", "Connected", extra)
    else if t = "refused" then
        m.refused = j
        publishStatus("failed", j.msg, { code: j.code })
    else if t = "byeok" then
        teardown()
        publishStatus("closed", "Disconnected")
        return
    else if t = "ka" or t = "pong" then
        return
    end if
    m.inBatch.Push(j)
end sub

sub sendAuthPair()
    if m.nonce = invalid then return
    sendMsg({ t: "auth", method: "pair", proof: hmacHex(normPw(m.password), "pair|" + m.nonce + "|" + m.cfg.deviceId) })
end sub

sub sendMsg(j as object)
    if m.closed then return
    m.lastSend = m.clock.TotalMilliseconds()
    if m.mode = "tcp" then
        s = FormatJson(j) + Chr(10)
        sent = m.sock.SendStr(s)
        if sent < 0 then connectionLost("Network error while sending.")
    else if m.mode = "wss" then
        m.ws.Send(FormatJson(j), 2000)
    else if m.mode = "https-poll" then
        m.sendQueue.Push(j)
        flushPollSend()
    end if
end sub

sub housekeeping()
    now = m.clock.TotalMilliseconds()
    if now - m.lastSend > 15000 then sendMsg({ t: "ping", n: now })
    if now - m.lastRecv > 50000 then
        connectionLost("No response from the computer for 50 seconds.")
        return
    end if
    if m.mode = "https-poll" and m.pollBusy and now - m.pollStarted > 35000 then
        m.pollX.AsyncCancel()
        connectionLost("The connection stalled.")
        return
    end if
    if m.byeAt <> invalid and now - m.byeAt > 70000 then
        teardown()
        publishStatus("closed", "Disconnected (the computer did not confirm in time)")
    end if
end sub

sub connectionLost(reason as string)
    if m.closed then return
    wasIntentional = m.intentional
    refused = m.refused
    teardown()
    if wasIntentional then
        publishStatus("closed", "Disconnected")
    else if refused <> invalid then
        return ' already reported when the refusal arrived
    else if m.ready then
        publishStatus("lost", reason)
    else
        publishStatus("failed", reason)
    end if
end sub

sub teardown()
    m.closed = true
    if m.ws <> invalid then
        m.ws.Close()
        m.ws = invalid
    end if
    if m.sock <> invalid then
        m.sock.Close()
        m.sock = invalid
    end if
    if m.pollX <> invalid then
        m.pollX.AsyncCancel()
        if m.cid <> invalid then
            closer = newXfer()
            closer.SetUrl(m.base + "/v1/close?cid=" + m.cid)
            closer.AsyncPostFromString("{}")
            m.closer = closer
        end if
        m.pollX = invalid
        m.sendX = invalid
    end if
    m.refused = invalid
    m.pollBusy = false
    m.sendBusy = false
end sub
