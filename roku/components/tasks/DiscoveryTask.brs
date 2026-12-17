' Roku Terminal - discovery task
' Copyright (C) 2026 Roku Terminal contributors
' SPDX-License-Identifier: GPL-3.0-or-later
'
' Uses BOTH mechanisms required by the project:
'  - active discovery: a UDP broadcast probe "RKTERM1 DISCOVER <nonce>" every 30 s;
'    servers answer with a unicast JSON reply (round-trip time = ping)
'  - passive discovery: servers broadcast announcements every 30 s on all interfaces
' Computers not heard from for 70 s are removed (offline). Saved (manual) profiles
' are pinged every 30 s with an HTTPS /v1/info request or a TCP info request.

sub init()
    m.top.functionName = "taskMain"
end sub

sub taskMain()
    m.port = CreateObject("roMessagePort")
    m.top.observeField("refresh", m.port)
    m.top.observeField("profiles", m.port)
    m.clock = CreateObject("roTimespan")
    m.found = {}
    m.probes = {}
    m.pingJobs = {}
    m.pings = {}
    openSocket()
    nextRound = 0
    while true
        now = m.clock.TotalMilliseconds()
        if now >= nextRound then
            probe()
            pingProfiles()
            nextRound = now + 30000
        end if
        msg = wait(1000, m.port)
        if msg <> invalid then
            t = type(msg)
            if t = "roSocketEvent" then
                readSocket()
            else if t = "roUrlEvent" then
                pingDone(msg)
            else if t = "roSGNodeEvent" then
                if msg.getField() = "refresh" then nextRound = 0
                if msg.getField() = "profiles" then nextRound = 0
            end if
        end if
        expire()
        tcpPings()
    end while
end sub

sub openSocket()
    m.udp = CreateObject("roDatagramSocket")
    if m.udp = invalid then
        m.top.note = "Automatic discovery is not available on this device; add computers manually."
        return
    end if
    a = CreateObject("roSocketAddress")
    a.SetPort(m.top.discoveryPort)
    if not m.udp.SetAddress(a) then
        ' Port busy: we can still receive replies to our own probes on another port.
        m.udp = CreateObject("roDatagramSocket")
        a = CreateObject("roSocketAddress")
        a.SetPort(0)
        m.udp.SetAddress(a)
        m.top.note = "Discovery announcements cannot be received (UDP port in use); probing only."
    end if
    m.udp.SetBroadcast(true)
    m.udp.SetMessagePort(m.port)
    m.udp.NotifyReadable(true)
end sub

sub probe()
    if m.udp = invalid then return
    nonce = randomHex(12)
    m.probes[nonce] = m.clock.TotalMilliseconds()
    dst = CreateObject("roSocketAddress")
    dst.SetAddress("255.255.255.255:" + intStr(m.top.discoveryPort))
    m.udp.SetSendToAddress(dst)
    m.udp.SendStr("RKTERM1 DISCOVER " + nonce)
    ' forget probes older than two periods
    for each k in m.probes.Keys()
        if m.clock.TotalMilliseconds() - m.probes[k] > 2 * 30000 then m.probes.Delete(k)
    end for
end sub

sub readSocket()
    if m.udp = invalid then return
    while m.udp.GetCountRcvBuf() > 0
        s = m.udp.ReceiveStr(8192)
        fromAddr = m.udp.GetReceivedFromAddress()
        ip = ""
        if fromAddr <> invalid then
            ip = fromAddr.GetAddress()
            c = Instr(1, ip, ":")
            if c > 0 then ip = Left(ip, c - 1)
        end if
        j = ParseJson(s)
        if j <> invalid and j.id <> invalid and (j.t = "here" or j.t = "announce" or j.t = "gone") then
            if j.t = "gone" then
                if m.found.DoesExist(j.id) then
                    m.found.Delete(j.id)
                    publish()
                end if
            else
                ping = invalid
                if j.t = "here" and j.n <> invalid and m.probes.DoesExist(j.n) then
                    ping = m.clock.TotalMilliseconds() - m.probes[j.n]
                end if
                prev = m.found[j.id]
                if ping = invalid and prev <> invalid then ping = prev.ping
                m.found[j.id] = {
                    id: j.id, name: j.name, os: j.os, version: j.version, ip: ip, ping: ping,
                    enc: j.enc, tls: j.tls, tcp: j.tcp, fp: j.fp, proto: j.proto, remote: j.remote,
                    seen: m.clock.TotalMilliseconds()
                }
                publish()
            end if
        end if
    end while
end sub

sub expire()
    changed = false
    now = m.clock.TotalMilliseconds()
    for each k in m.found.Keys()
        if now - m.found[k].seen > 70000 then
            m.found.Delete(k)
            changed = true
        end if
    end for
    if changed then publish()
end sub

sub publish()
    arr = []
    for each k in m.found
        arr.Push(m.found[k])
    end for
    m.top.computers = arr
end sub

' ---------------------------------------------------------------- saved profile pings

sub pingProfiles()
    profs = m.top.profiles
    if profs = invalid then return
    m.tcpJobs = []
    for each p in profs
        if p.transport = "plain" then
            m.tcpJobs.Push(p)
        else
            x = CreateObject("roUrlTransfer")
            x.SetMessagePort(m.port)
            x.SetCertificatesFile("common:/certs/ca-bundle.crt")
            x.InitClientCertificates()
            x.EnablePeerVerification(false) ' public information only; no secrets are exchanged
            x.EnableHostVerification(false)
            h = p.host
            if Instr(1, h, ":") > 0 then h = "[" + h + "]"
            x.SetUrl("https://" + h + ":" + intStr(p.tlsPort) + "/v1/info")
            if x.AsyncGetToString() then
                m.pingJobs[intStr(x.GetIdentity())] = { x: x, key: p.key, t0: m.clock.TotalMilliseconds() }
            end if
        end if
    end for
end sub

sub pingDone(ev as object)
    id = intStr(ev.GetSourceIdentity())
    job = m.pingJobs[id]
    if job = invalid then return
    m.pingJobs.Delete(id)
    r = { online: false, ping: invalid, info: invalid }
    if ev.GetResponseCode() = 200 then
        j = ParseJson(ev.GetString())
        if j <> invalid then
            r.online = true
            r.ping = m.clock.TotalMilliseconds() - job.t0
            r.info = j
        end if
    end if
    m.pings[job.key] = r
    m.top.pings = m.pings
end sub

' Plain-TCP profiles: connect, request info, measure the round trip.
sub tcpPings()
    if m.tcpJobs = invalid or m.tcpJobs.Count() = 0 then return
    p = m.tcpJobs.Shift()
    r = { online: false, ping: invalid, info: invalid }
    addr = CreateObject("roSocketAddress")
    addr.SetAddress(p.host + ":" + intStr(p.tcpPort))
    s = CreateObject("roStreamSocket")
    s.SetSendToAddress(addr)
    t0 = m.clock.TotalMilliseconds()
    s.Connect()
    while not s.IsConnected() and m.clock.TotalMilliseconds() - t0 < 3000
        sleep(20)
    end while
    if s.IsConnected() then
        s.SendStr("{" + Chr(34) + "t" + Chr(34) + ":" + Chr(34) + "info" + Chr(34) + "}" + Chr(10))
        buf = ""
        while Instr(1, buf, Chr(10)) = 0 and m.clock.TotalMilliseconds() - t0 < 3000
            chunk = s.ReceiveStr(8192)
            if chunk <> "" then
                buf = buf + chunk
            else
                sleep(10)
            end if
        end while
        nl = Instr(1, buf, Chr(10))
        if nl > 0 then
            j = ParseJson(Left(buf, nl - 1))
            if j <> invalid then
                r.online = true
                r.ping = m.clock.TotalMilliseconds() - t0
                r.info = j
            end if
        end if
    end if
    s.Close()
    m.pings[p.key] = r
    m.top.pings = m.pings
end sub
